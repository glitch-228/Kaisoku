package org.koitharu.kotatsu.sync.vault

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.sync.drive.*
import org.koitharu.kotatsu.sync.extended.ExtendedReplicaPayloads
import org.koitharu.kotatsu.backups.domain.BackupSection
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VaultSyncRepository @Inject constructor(
    private val api: VaultServerApi,
    private val crypto: ZeroKnowledgeCrypto,
    val connection: VaultConnectionStore,
    private val replicaStore: DriveReplicaStore,
    private val backend: SyncBackendSettings,
    private val extended: ExtendedReplicaPayloads,
    private val database: MangaDatabase,
    @ApplicationContext private val context: Context,
) {
    private val mutex = Mutex()
    @Volatile private var activeSync: kotlinx.coroutines.Job? = null
    private val codec = VaultSnapshotCodec(crypto)

    suspend fun connect(url: String, email: String, password: CharArray, createAccount: Boolean) {
        try { mutex.withLock { connectLocked(url, email, password, createAccount) } }
        finally { password.fill('\u0000') }
    }

    private suspend fun connectLocked(url: String, email: String, password: CharArray, createAccount: Boolean) {
        val revision = connection.revision.incrementAndGet()
        val normalized = api.normalizeBaseUrl(url)
        val address = crypto.normalizeEmail(email)
        require(address.length in 3..254 && '@' in address && password.size in (if (createAccount) 12 else 1)..1024) { "Enter an email and a password of at least 12 characters" }
        val salt = if (createAccount) crypto.generateKdfSaltBase64() else null
        var vaultKey: ByteArray? = null
        try {
            require(api.health(normalized).status == "healthy") { "Unsupported encrypted vault server" }
            val params = if (salt != null) AuthParamsResponse(salt, 65536, 3, 1) else api.getAuthParams(normalized, address)
            val keys = crypto.deriveKeys(password, params.kdfSalt, params.kdfMemoryKb, params.kdfIterations, params.kdfParallelism)
            try {
                val result = if (createAccount) {
                    vaultKey = crypto.generateVaultKey()
                    api.register(normalized, RegisterRequest(address, keys.clientAuthKeyBase64, params.kdfSalt,
                        params.kdfMemoryKb, params.kdfIterations, params.kdfParallelism,
                        crypto.wrapVaultKey(keys.wrappingKey, vaultKey!!, address)))
                } else null
                val login = if (result == null) api.login(normalized, LoginRequest(address, keys.clientAuthKeyBase64)) else null
                val token = result?.token ?: checkNotNull(login).token
                val user = api.me(normalized, token)
                require(user.userId == (result?.userId ?: login?.userId) && crypto.normalizeEmail(user.email) == address &&
                    user.kdfSalt == params.kdfSalt && user.kdfMemoryKb == params.kdfMemoryKb &&
                    user.kdfIterations == params.kdfIterations && user.kdfParallelism == params.kdfParallelism) { "Vault account changed during login" }
                vaultKey?.fill(0)
                vaultKey = crypto.unwrapVaultKey(keys.wrappingKey, user.wrappedVaultKey, user.userId, address)
                require(vaultKey!!.size == 32 && user.userId.length in 1..256 && token.length in 1..16_384)
                check(revision == connection.revision.get()) { "Vault login was cancelled" }
                connection.save(VaultConnection(normalized, address, user.userId, token, vaultKey!!.toByteString().base64(), user.wrappedVaultKey))
                connection.enabled = true
                updateJournal()
                connection.lastResult = null
            } finally { keys.clear() }
        } finally { password.fill('\u0000'); vaultKey?.fill(0) }
    }

    suspend fun disconnect() {
        // Invalidate in-flight work immediately, then serialize credential deletion with login/rotation.
        connection.enabled = false
        activeSync?.cancel()
        mutex.withLock {
            connection.disconnect()
            updateJournal()
        }
    }

    private suspend fun updateJournal() = database.withTransaction {
        database.openHelper.writableDatabase.execSQL("UPDATE ${DriveReplicaJournal.STATE} SET enabled=? WHERE id=1",
            arrayOf(if (connection.enabled || backend.backend == SyncBackend.GOOGLE_DRIVE) 1 else 0))
    }

    suspend fun accountLabel(): String? = connection.read()?.let { "${it.email} · ${it.url.toHttpUrl().host}" }

    suspend fun sync(automatic: Boolean = false) = mutex.withLock { withContext(Dispatchers.IO) {
        if (!connection.enabled) return@withContext
        val session = checkNotNull(connection.read()) { "Connect the encrypted vault first" }
        val revision = connection.revision.get()
        val guard = {
            connection.check(session, revision)
            if (automatic) {
                check(connection.automatic && android.content.ContentResolver.getMasterSyncAutomatically()) { "Automatic vault sync was disabled" }
                if (connection.wifiOnly) check(!(context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered) { "Vault sync is waiting for Wi-Fi" }
            }
        }
        val key = session.key.decodeBase64()?.toByteArray() ?: error("Unlock the encrypted vault again")
        require(key.size == 32)
        try {
            activeSync = currentCoroutineContext()[kotlinx.coroutines.Job]
            guard()
            val account = api.me(session.url, session.token)
            require(account.userId == session.user && crypto.normalizeEmail(account.email) == session.email && account.wrappedVaultKey == session.wrappedKey) {
                "Vault credentials changed; sign in again"
            }
            val selected = connection.backupSections.filterNotTo(hashSetOf()) { it.isExtended }
            val scope = "vault/" + session.url + "/" + session.user
            repeat(3) {
                guard(); currentCoroutineContext().ensureActive()
                val download = api.downloadVaultSnapshot(session.url, session.token)
                val version: Long
                val remote = when (download) {
                    VaultDownloadResult.NotFound -> {
                        check(connection.acceptedVersion(session) == 0L) { "The remote vault disappeared; no data was overwritten" }
                        version = 0L; null
                    }
                    is VaultDownloadResult.Snapshot -> {
                        version = download.version
                        check(version >= connection.acceptedVersion(session)) { "The remote vault is older than its acknowledged version" }
                        codec.decode(download.encryptedBlob, key, session.user).also { connection.acceptVersion(session, version) }
                    }
                    VaultDownloadResult.NotModified -> error("Unexpected encrypted vault response")
                }
                guard()
                require(remote?.extended?.keys.orEmpty().all { it in extended.namespaces }) { "A newer client is needed for this vault" }
                for ((namespace, encoded) in remote?.extended.orEmpty()) {
                    val payload = requireNotNull(encoded.decodeBase64()) { "Invalid encrypted vault section" }.toByteArray()
                    try { extended.validate(namespace, payload) } finally { payload.fill(0) }
                    guard(); currentCoroutineContext().ensureActive()
                }
                val merged = replicaStore.merge(scope, connection.device, selected, listOfNotNull(remote?.library), emptyList(), guard)
                val selectedNames = merged.sections
                val library = merged.copy(sections = selectedNames + remote?.library?.sections.orEmpty(),
                    records = merged.records + remote?.library?.records.orEmpty().filter { it.section !in selectedNames })
                val extras = remote?.extended.orEmpty().toMutableMap()
                for (namespace in selectedNamespaces()) {
                    guard(); currentCoroutineContext().ensureActive()
                    val previous = remote?.extended?.get(namespace)?.decodeBase64()?.toByteArray()
                    if (previous != null) try { extended.merge(namespace, previous, guard) } finally { previous.fill(0) }
                    val value = extended.export(namespace, guard)
                    try {
                        remote?.extended?.get(namespace)?.decodeBase64()?.toByteArray()?.let { prior ->
                            try { extended.validateSuccessor(namespace, prior, value) } finally { prior.fill(0) }
                        }
                        extras[namespace] = value.toByteString().base64()
                    } finally { value.fill(0) }
                }
                val bytes = codec.encode(VaultSnapshot(library = library, extended = extras), key, session.user)
                try {
                    guard()
                    val result = api.uploadVaultSnapshot(session.url, session.token, bytes, version)
                    guard()
                    require(result.version > version)
                    connection.acceptVersion(session, result.version)
                    connection.lastResult = null
                    return@withContext
                } catch (error: VaultApiException) {
                    if (error.code != 412 || it == 2) throw error
                } finally { bytes.fill(0) }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            connection.lastResult = "Encrypted vault: " + (if (error is VaultApiException) "HTTP ${error.code}" else error.message.orEmpty()).take(300)
            throw error
        } finally { key.fill(0); activeSync = null }
    } }

    private fun selectedNamespaces(): Set<String> = buildSet {
        if (DriveContentSection.HISTORY in connection.contentSections) { add(ExtendedReplicaPayloads.CHAPTERS); add(ExtendedReplicaPayloads.FOREIGN) }
        if (DriveContentSection.TRACKING in connection.contentSections) add(ExtendedReplicaPayloads.LINKS)
        if (DriveContentSection.LIBRARY in connection.contentSections) add(ExtendedReplicaPayloads.METADATA)
        if (DriveContentSection.SETTINGS in connection.contentSections) add(ExtendedReplicaPayloads.LIBRARIES)
    }

    suspend fun recoveryKit(): Pair<String, String> = mutex.withLock {
        val session = checkNotNull(connection.read()) { "Connect the encrypted vault first" }
        val key = checkNotNull(session.key.decodeBase64()).toByteArray()
        val (code, recovery) = crypto.generateRecoveryCode()
        try { crypto.exportRecoveryKit(session.email, session.user, session.url, key, recovery) to code }
        finally { key.fill(0); recovery.fill(0) }
    }

    suspend fun encryptedSnapshot(): ByteArray = mutex.withLock {
        val session = checkNotNull(connection.read())
        val revision = connection.revision.get()
        connection.check(session, revision)
        val value = api.downloadVaultSnapshot(session.url, session.token) as? VaultDownloadResult.Snapshot
            ?: error("Synchronize once before exporting a vault")
        connection.check(session, revision)
        value.encryptedBlob
    }

    internal class RecoveryPreview(val email: String, val counts: Map<String, Int>,
        val revision: Long, val snapshot: VaultSnapshot, val scope: String)

    internal suspend fun previewRecovery(kit: String, code: CharArray, bytes: ByteArray): RecoveryPreview = withContext(Dispatchers.Default) {
        require(kit.length <= 16_384)
        val recovery = try { crypto.parseRecoveryCode(String(code)) } finally { code.fill('\u0000') }
        val revision = connection.revision.get()
        try {
            val (document, key) = crypto.importRecoveryKit(kit, recovery)
            try {
                val base = api.normalizeBaseUrl(document.syncUrl)
                require(document.userId.length in 1..256 && key.size == 32)
                val decoded = codec.decode(bytes, key, document.userId)
                require(decoded.extended.keys.all { it in extended.namespaces })
                DriveReplicaValidation.validate(decoded.library.records)
                for ((namespace, encoded) in decoded.extended) {
                    val payload = requireNotNull(encoded.decodeBase64()) { "Invalid encrypted vault section" }.toByteArray()
                    try { extended.validate(namespace, payload) } finally { payload.fill(0) }
                }
                RecoveryPreview(document.email, decoded.library.records.groupingBy { it.section }.eachCount(),
                    revision, decoded, "vault-recovery/" + base + document.userId)
            } finally { key.fill(0) }
        } finally { recovery.fill(0); bytes.fill(0) }
    }

    internal suspend fun applyRecovery(preview: RecoveryPreview) = mutex.withLock {
        val guard = { check(connection.revision.get() == preview.revision) { "Vault connection changed; review the recovery again" } }
        guard()
        replicaStore.merge(preview.scope, connection.device, connection.backupSections, listOf(preview.snapshot.library), emptyList(), guard)
        for ((namespace, encoded) in preview.snapshot.extended.filterKeys { it in selectedNamespaces() }) {
            guard()
            val bytes = requireNotNull(encoded.decodeBase64()).toByteArray()
            try { extended.merge(namespace, bytes, guard) } finally { bytes.fill(0) }
        }
    }

    suspend fun rotatePassword(old: CharArray, replacement: CharArray) {
        try { mutex.withLock { rotatePasswordLocked(old, replacement) } }
        finally { old.fill('\u0000'); replacement.fill('\u0000') }
    }

    private suspend fun rotatePasswordLocked(old: CharArray, replacement: CharArray) {
        val session = checkNotNull(connection.read())
        val revision = connection.revision.get()
        require(replacement.size in 12..1024)
        try {
            val params = api.getAuthParams(session.url, session.email)
            val first = crypto.deriveKeys(old, params.kdfSalt, params.kdfMemoryKb, params.kdfIterations, params.kdfParallelism)
            try {
                val salt = crypto.generateKdfSaltBase64()
                val next = crypto.deriveKeys(replacement, salt)
                try {
                    val key = crypto.unwrapVaultKey(first.wrappingKey, session.wrappedKey, session.user, session.email)
                    try {
                        val wrapped = crypto.wrapVaultKey(next.wrappingKey, key, session.user)
                        connection.check(session, revision)
                        api.rotatePassword(session.url, session.token, RotatePasswordRequest(first.clientAuthKeyBase64,
                            next.clientAuthKeyBase64, salt, 65536, 3, 1, wrapped))
                        connection.check(session, revision)
                        connection.save(session.copy(wrappedKey = wrapped))
                    } finally { key.fill(0) }
                } finally { next.clear() }
            } finally { first.clear() }
        } finally { old.fill('\u0000'); replacement.fill('\u0000') }
    }
}
