package org.koitharu.kotatsu.sync.vault

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okio.ByteString.Companion.decodeBase64
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.sync.drive.DriveContentSection
import org.koitharu.kotatsu.sync.drive.DriveReplicaMerge
import org.koitharu.kotatsu.sync.drive.SyncBackendSettings
import org.koitharu.kotatsu.sync.extended.ExtendedReplicaPayloads
import java.util.UUID
import javax.inject.Inject

/** Execute only against an explicitly supplied disposable local server and isolated test installation. */
@HiltAndroidTest
class VaultRepositoryTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @Inject lateinit var repository: VaultSyncRepository
    @Inject lateinit var database: MangaDatabase
    @Inject lateinit var api: VaultServerApi
    @Inject lateinit var crypto: ZeroKnowledgeCrypto
    @Inject lateinit var backend: SyncBackendSettings

    @Test fun roomKeystoreNetworkMergeAndOfflineRecoveryPreserveUnrelatedState() = runBlocking {
        val url = InstrumentationRegistry.getArguments().getString("vault-server")
        assumeTrue("An explicit disposable localhost server is required", url?.startsWith("http://127.0.0.1:") == true)
        hilt.inject()
        val selectedBackend = backend.backend
        val id = -System.nanoTime()
        val email = "fixture-${UUID.randomUUID()}@example.test"
        val password = "local acceptance fixture only"
        val title = MangaBackup(id, "Vault acceptance", url = "/vault/$id", publicUrl = "https://fixture.invalid/vault/$id",
            coverUrl = "", source = "REMANGA")
        val position = HistoryEntity(id, 100, 200, 101, 4, 123f, .25f, 0, 4)
        try {
            database.getMangaDao().upsert(title.toEntity())
            database.getHistoryDao().upsert(position)
            repository.connect(checkNotNull(url), email, password.toCharArray(), true)
            repository.connection.contentSections = setOf(DriveContentSection.HISTORY)
            assertFalse(repository.connection.automatic)
            assertTrue(repository.connection.enabled)
            val saved = checkNotNull(repository.connection.read())
            val key = checkNotNull(saved.key.decodeBase64()).toByteArray()
            try {
                repository.sync()
                assertEquals(position, database.getHistoryDao().find(id))
                assertEquals(selectedBackend, backend.backend)
                val codec = VaultSnapshotCodec(crypto)
                val first = api.downloadVaultSnapshot(saved.url, saved.token) as VaultDownloadResult.Snapshot
                val snapshot = codec.decode(first.encryptedBlob, key, saved.user)
                val section = BackupSection.HISTORY.entryName
                val record = snapshot.library.records.single { it.section == section &&
                    it.value?.jsonObject?.get("manga")?.jsonObject?.get("id")?.jsonPrimitive?.long == id }
                val content = record.value!!.jsonObject
                val changed = JsonObject(content + mapOf("page" to JsonPrimitive(9), "updated_at" to JsonPrimitive(300)))
                val incoming = record.copy(version = record.version + 1, author = "second-client",
                    value = DriveReplicaMerge.recordValue(section, changed))
                val second = snapshot.copy(library = snapshot.library.copy(records = snapshot.library.records.map {
                    if (it.identity == record.identity) incoming else it
                }))
                api.uploadVaultSnapshot(saved.url, saved.token, codec.encode(second, key, saved.user), first.version)
                repository.sync()
                assertEquals(9, database.getHistoryDao().find(id)?.page)
                assertEquals(selectedBackend, backend.backend)

                val (kit, code) = repository.recoveryKit()
                val bytes = repository.encryptedSnapshot()
                val before = database.getHistoryDao().find(id)
                val malformed = second.copy(extended = mapOf(ExtendedReplicaPayloads.CHAPTERS to "invalid-base64"))
                try {
                    repository.previewRecovery(kit, code.toCharArray(), codec.encode(malformed, key, saved.user))
                    fail("An invalid section must fail before any library write")
                } catch (_: IllegalArgumentException) { }
                assertEquals(before, database.getHistoryDao().find(id))
                val preview = repository.previewRecovery(kit, code.toCharArray(), bytes.copyOf())
                repository.applyRecovery(preview)
                assertEquals(before, database.getHistoryDao().find(id))
                val stale = repository.previewRecovery(kit, code.toCharArray(), bytes.copyOf())
                repository.connection.contentSections = setOf(DriveContentSection.HISTORY, DriveContentSection.BOOKMARKS)
                try { repository.applyRecovery(stale); fail("Changed selections invalidate recovery preview") }
                catch (_: IllegalStateException) { }
                assertEquals(before, database.getHistoryDao().find(id))
            } finally { key.fill(0) }
            repository.disconnect()
            assertFalse(repository.connection.enabled)
            assertNull(repository.connection.read())
            assertEquals(selectedBackend, backend.backend)
        } finally {
            repository.disconnect()
            database.openHelper.writableDatabase.execSQL("DELETE FROM manga WHERE manga_id=?", arrayOf(id))
        }
    }
}
