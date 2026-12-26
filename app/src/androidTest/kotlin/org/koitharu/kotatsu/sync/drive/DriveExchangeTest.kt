package org.koitharu.kotatsu.sync.drive

import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.sync.extended.drive.ExtendedDriveRepository
import java.io.*
import java.net.*
import java.security.MessageDigest
import javax.inject.Inject
import kotlin.concurrent.thread

@HiltAndroidTest
class DriveExchangeTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @Inject lateinit var db: MangaDatabase
    @Inject lateinit var settings: SyncBackendSettings
    @Inject lateinit var store: DriveReplicaStore
    @Inject lateinit var extended: ExtendedDriveRepository
    @Inject lateinit var auth: GoogleDriveAuth

    @Test fun noOpPreservesBandwidthAndUncheckingPreservesBothCloudFormats() = runBlocking {
        hilt.inject()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(settings.accountEmail == null && settings.backend == SyncBackend.NONE) {
            "Run this fixture with clean instrumentation data"
        }
        DriveServer().use { server ->
            val api = GoogleDriveApi(OkHttpClient(), server.url, server.url + "/upload")
            val repo = GoogleDriveSyncRepository(ctx, settings, auth, api, store, extended)
            val a = GoogleDriveApi.DriveUser("A", "a@example.test", "A")
            repo.useAccount(a)
            settings.backend = SyncBackend.GOOGLE_DRIVE
            settings.contentSections = setOf(DriveContentSection.HISTORY, DriveContentSection.BOOKMARKS)
            extended.configure(a, emptySet(), false)
            val id = -System.nanoTime()
            val title = MangaBackup(id, "Drive fixture", url = "/$id", publicUrl = "https://fixture.invalid/$id",
                coverUrl = "", source = "REMANGA")
            db.getMangaDao().upsert(title.toEntity())
            db.getHistoryDao().upsert(HistoryEntity(id, 100, 200, 101, 4, 123f, .25f, 0, 4))
            suspend fun sync() = assertEquals(settings.lastSyncError, DriveSyncResult.Success,
                repo.run(settings.generation, false, false) { "A" })
            server.quotaExceeded = true
            val rejected = repo.run(settings.generation, false, false) { "A" }
            assertTrue(rejected is DriveSyncResult.Error && !rejected.retryable)
            assertTrue(settings.storageBlocked)
            assertFalse(settings.lastSyncError.orEmpty().contains("private"))
            assertTrue(settings.diagnostic.contains("reason=STORAGE"))
            assertNull(settings.uploadSessionUrl)
            val blockedAt = server.calls
            repo.run(settings.generation, true, false) { error("blocked job requested authorization") }
            assertEquals(blockedAt, server.calls)
            server.quotaExceeded = false
            sync()
            assertFalse(settings.storageBlocked)
            assertEquals(2, server.writes)
            val original = server.files.mapValues { it.value.bytes.copyOf() }
            val requests = server.calls
            repeat(2) { sync() }
            assertEquals(4, server.calls - requests)
            assertFalse(settings.diagnostic.contains("a@example.test"))
            assertFalse(settings.diagnostic.contains("Drive fixture"))
            assertEquals("no unchanged uploads", 2, server.writes)
            assertEquals("no unchanged media downloads", 0, server.downloads)
            settings.contentSections = setOf(DriveContentSection.BOOKMARKS)
            sync()
            original.forEach { (key, old) -> assertArrayEquals(old, server.files.getValue(key).bytes) }
            val frozen = server.files.filterKeys { it in original }.values
            val replica = File.createTempFile("record-", ".gz", ctx.cacheDir)
            val zip = File.createTempFile("compat-", ".zip", ctx.cacheDir)
            try {
                replica.writeBytes(frozen.single { it.name.endsWith(".gz") }.bytes)
                assertTrue(DriveReplicaCodec.read(replica).records.any { it.section == "history" && it.key == id.toString() })
                replica.writeBytes(frozen.single { it.name.endsWith(".json") }.bytes)
                DriveSnapshotCodec.read(replica, zip)
                assertTrue(DriveReplicaBackup.read(zip, { _, _ -> error("no categories") }).containsKey("history" to id.toString()))
            } finally { replica.delete(); zip.delete() }
            settings.contentSections = emptySet()
            val before = server.calls
            sync()
            assertEquals("empty selection does no network work", before, server.calls)
            settings.contentSections = setOf(DriveContentSection.HISTORY)
            val stale = settings.generation
            repo.useAccount(GoogleDriveApi.DriveUser("B", "b@example.test", "B"))
            repo.run(stale, false, false) { error("stale worker requested authorization") }
            assertEquals(before, server.calls)
        }
    }
}

private data class CloudFile(val id: String, val name: String, val bytes: ByteArray, val version: Int) {
    fun meta() = buildJsonObject {
        put("id", id); put("name", name); put("size", bytes.size.toString()); put("version", version.toString())
        put("md5Checksum", MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) })
    }
}

private class DriveServer : Closeable {
    private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${listener.localPort}"
    val files = java.util.concurrent.ConcurrentHashMap<String, CloudFile>()
    private val names = mutableMapOf<String, String>()
    @Volatile var quotaExceeded = false
    @Volatile var calls = 0
    @Volatile var writes = 0
    @Volatile var downloads = 0
    private var ids = 0
    private val worker = thread(isDaemon = true) {
        while (!listener.isClosed) {
            val socket = try { listener.accept() } catch (_: SocketException) { break }
            socket.use { serve(it) }
        }
    }

    private fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        @Suppress("DEPRECATION")
        fun line() = input.readLine().orEmpty()
        val parts = line().split(" ")
        if (parts.size < 2) return
        val path = parts[1].substringBefore('?')
        val id = path.substringAfterLast('/')
        val headers = generateSequence { line().takeIf(String::isNotEmpty) }.associate {
            it.substringBefore(':').lowercase() to it.substringAfter(':').trim()
        }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also(input::readFully)
        calls++
        var status = 200
        var location = ""
        val data = when {
            path == "/about" -> """{"user":{"permissionId":"A","displayName":"A","emailAddress":"a@example.test"}}"""
            path == "/files/generateIds" -> """{"ids":["id${++ids}"],"space":"appDataFolder"}"""
            path == "/files" -> buildJsonObject { put("files", JsonArray(files.values.map { it.meta() })) }.toString()
            path.startsWith("/upload/") -> {
                val meta = Json.parseToJsonElement(body.decodeToString()).jsonObject
                val key = meta["id"]?.jsonPrimitive?.content ?: id
                names[key] = meta["name"]?.jsonPrimitive?.content ?: files.getValue(key).name
                location = "Location: $url/session/$key\r\n"
                ""
            }
            path.startsWith("/session/") && quotaExceeded -> {
                status = 403
                """{"error":{"message":"private","errors":[{"reason":"storageQuotaExceeded"}]}}"""
            }
            path.startsWith("/session/") -> {
                writes++
                val file = CloudFile(id, names.getValue(id), body, (files[id]?.version ?: 0) + 1)
                files[id] = file
                file.meta().toString()
            }
            id !in files.keys -> { status = 404; "{}" }
            parts[1].contains("alt=media") -> { downloads++; null }
            else -> files.getValue(id).meta().toString()
        }
        val response = data?.toByteArray() ?: files.getValue(id).bytes
        socket.getOutputStream().apply {
            write("HTTP/1.1 $status Test\r\n${location}Connection: close\r\nContent-Type: application/json\r\nContent-Length: ${response.size}\r\n\r\n".toByteArray())
            write(response); flush()
        }
    }
    override fun close() { listener.close(); worker.join(2000) }
}
