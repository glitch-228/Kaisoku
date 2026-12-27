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
            // The account has room, but the original upload route continues to refuse every request.
            server.usage = 14_630_000_000L
            server.rejectDirect = true
            val failed = repo.run(settings.generation, false, false) { "A" }
            assertTrue(failed is DriveSyncResult.Error)
            assertFalse("free account was blocked as full", settings.storageBlocked)
            assertEquals(0, server.writes)
            assertEquals(1, server.direct)
            server.rejectDirect = false
            ctx.getSharedPreferences("google_drive_sync", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("drive_storage_blocked", true).apply()
            assertEquals(DriveSyncResult.Success, repo.run(settings.generation, true, false) { "A" })
            assertFalse(settings.storageBlocked)
            assertEquals(3, server.direct)
            assertEquals(2, server.writes)
            assertEquals(2, server.files.size)
            assertEquals(2, server.ids)
            assertTrue(server.validAuth && server.validType)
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
            // A later edit must update both existing files, without allocating new IDs.
            settings.contentSections = setOf(DriveContentSection.HISTORY, DriveContentSection.BOOKMARKS)
            server.usage = 5_910_000_000L
            db.getHistoryDao().upsert(HistoryEntity(id, 100, 300, 101, 5, 123f, .5f, 0, 5))
            sync()
            assertEquals(2, server.ids)
            assertEquals(4, server.writes)
            assertTrue(server.files.values.all { it.version == 2 })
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
    @Volatile var usage = 16_110_000_000L
    @Volatile var rejectDirect = false
    @Volatile var direct = 0
    @Volatile var validAuth = true
    @Volatile var validType = true
    @Volatile var calls = 0
    @Volatile var writes = 0
    @Volatile var downloads = 0
    @Volatile var ids = 0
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
        if (headers["authorization"] != "Bearer A") validAuth = false
        val denied = """{"error":{"message":"private","errors":[{"reason":"storageQuotaExceeded"}]}}"""
        val data = when {
            path == "/about" -> """{"user":{"permissionId":"A","displayName":"A","emailAddress":"a@example.test"},"storageQuota":{"usage":"$usage","limit":"16110000000"}}"""
            path == "/files/generateIds" -> """{"ids":["id${++ids}"],"space":"appDataFolder"}"""
            path == "/files" -> buildJsonObject { put("files", JsonArray(files.values.map { it.meta() })) }.toString()
            parts[1].contains("uploadType=multipart") -> {
                direct++
                val boundary = "--" + headers.getValue("content-type").substringAfter("boundary=").trim('"')
                val split = body.toString(Charsets.ISO_8859_1).split(boundary)
                val meta = Json.parseToJsonElement(split[1].substringAfter("\r\n\r\n").trim()).jsonObject
                val key = meta["id"]?.jsonPrimitive?.content ?: id
                val name = names.getValue(key)
                check(meta["name"]?.jsonPrimitive?.content == name || key in files.keys)
                val bytes = split[2].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1)
                if (rejectDirect) {
                    status = 403
                    denied
                } else {
                    val file = CloudFile(key, name, bytes, (files[key]?.version ?: 0) + 1)
                    writes++
                    files[key] = file
                    file.meta().toString()
                }
            }
            path.startsWith("/upload/files") -> {
                val meta = Json.parseToJsonElement(body.decodeToString()).jsonObject
                val key = meta["id"]?.jsonPrimitive?.content ?: id
                names[key] = meta["name"]?.jsonPrimitive?.content ?: files.getValue(key).name
                location = "Location: $url/upload/session/$key\r\n"
                ""
            }
            path.startsWith("/upload/session/") && quotaExceeded -> {
                if (names.getValue(id).endsWith(".gz") && headers["content-type"] != "application/gzip") validType = false
                status = 403
                denied
            }
            path.startsWith("/upload/session/") -> {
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
