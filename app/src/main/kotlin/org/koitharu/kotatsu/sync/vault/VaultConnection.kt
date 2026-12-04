package org.koitharu.kotatsu.sync.vault

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.scrobbling.v2.KeystoreTrackerCredentialVault
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
internal data class VaultConnection(
    val url: String, val email: String, val user: String, val token: String,
    val key: String, val wrappedKey: String, val generation: String = UUID.randomUUID().toString(),
)

@Singleton
class VaultConnectionStore @Inject constructor(@ApplicationContext context: Context) {
    private val vault = KeystoreTrackerCredentialVault(context)
    private val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val revision = AtomicLong()
    var enabled: Boolean
        get() = preferences.getBoolean("enabled", false)
        set(value) { revision.incrementAndGet(); check(preferences.edit().putBoolean("enabled", value).commit()) }
    var automatic: Boolean
        get() = preferences.getBoolean("automatic", false)
        set(value) { revision.incrementAndGet(); check(preferences.edit().putBoolean("automatic", value).commit()) }
    var wifiOnly: Boolean
        get() = preferences.getBoolean("wifi_only", true)
        set(value) { revision.incrementAndGet(); check(preferences.edit().putBoolean("wifi_only", value).commit()) }
    var contentSections: Set<org.koitharu.kotatsu.sync.drive.DriveContentSection>
        get() = preferences.getStringSet("sections", null)?.mapNotNullTo(hashSetOf()) {
            runCatching { org.koitharu.kotatsu.sync.drive.DriveContentSection.valueOf(it) }.getOrNull()
        } ?: setOf(org.koitharu.kotatsu.sync.drive.DriveContentSection.LIBRARY,
            org.koitharu.kotatsu.sync.drive.DriveContentSection.HISTORY,
            org.koitharu.kotatsu.sync.drive.DriveContentSection.BOOKMARKS,
            org.koitharu.kotatsu.sync.drive.DriveContentSection.TRACKING)
        set(value) { revision.incrementAndGet(); check(preferences.edit().putStringSet("sections", value.mapTo(hashSetOf()) { it.name }).commit()) }
    val backupSections get() = contentSections.flatMapTo(hashSetOf()) { it.backupSections } + org.koitharu.kotatsu.backups.domain.BackupSection.INDEX
    var lastResult: String?
        get() = preferences.getString("result", null)
        set(value) { preferences.edit().putString("result", value).apply() }
    val device: String get() = preferences.getString("device", null) ?: UUID.randomUUID().toString().also {
        check(preferences.edit().putString("device", it).commit())
    }
    internal suspend fun read(): VaultConnection? = vault.read("ENCRYPTED_VAULT")?.let { json.decodeFromString(VaultConnection.serializer(), it) }
    internal suspend fun save(value: VaultConnection) {
        val previous = read()
        if (previous?.url != value.url || previous?.user != value.user) automatic = false
        revision.incrementAndGet()
        vault.write("ENCRYPTED_VAULT", json.encodeToString(VaultConnection.serializer(), value))
    }
    internal suspend fun disconnect() {
        enabled = false; automatic = false
        vault.clear("ENCRYPTED_VAULT")
        lastResult = null
    }
    internal fun check(value: VaultConnection, expected: Long) {
        check(enabled && revision.get() == expected) { "Encrypted vault connection changed" }
    }
    internal fun acceptedVersion(connection: VaultConnection): Long = preferences.getLong("version/" + scope(connection), 0)
    internal fun acceptVersion(connection: VaultConnection, version: Long) {
        check(version >= acceptedVersion(connection)) { "Encrypted vault version went backwards" }
        check(preferences.edit().putLong("version/" + scope(connection), version).commit())
    }
    private fun scope(value: VaultConnection) = (value.url + "/" + value.user).let {
        java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { byte -> "%02x".format(byte) }
    }
    companion object { const val PREFS = "encrypted_vault_sync" }
}
