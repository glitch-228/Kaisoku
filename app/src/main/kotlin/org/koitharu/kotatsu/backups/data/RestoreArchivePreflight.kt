package org.koitharu.kotatsu.backups.data

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.serializer
import org.koitharu.kotatsu.backups.data.model.BackupIndex
import org.koitharu.kotatsu.backups.data.model.BookmarkBackup
import org.koitharu.kotatsu.backups.data.model.CategoryBackup
import org.koitharu.kotatsu.backups.data.model.FavouriteBackup
import org.koitharu.kotatsu.backups.data.model.FavoriteOrderBackup
import org.koitharu.kotatsu.backups.data.model.HistoryBackup
import org.koitharu.kotatsu.backups.data.model.MangaPreferencesBackup
import org.koitharu.kotatsu.backups.data.model.ScrobblingBackup
import org.koitharu.kotatsu.backups.data.model.SourceBackup
import org.koitharu.kotatsu.backups.data.model.StatisticBackup
import org.koitharu.kotatsu.backups.data.model.TrackBackup
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.backups.mihon.ForeignImportEnvelope
import org.koitharu.kotatsu.backups.mihon.ForeignImportTransfer
import org.koitharu.kotatsu.filter.data.PersistableFilter
import org.koitharu.kotatsu.history.exact.ChapterReadEnvelope
import org.koitharu.kotatsu.history.exact.ChapterReadTransfer
import org.koitharu.kotatsu.scrobbling.v2.TrackerLinkTransfer
import org.koitharu.kotatsu.scrobbling.v2.categories.CategoryStatusCodec
import org.koitharu.kotatsu.scrobbling.v2.categories.CategoryStatusLimits
import org.koitharu.kotatsu.sync.extended.MetadataOverrideCodec
import org.koitharu.kotatsu.sync.extended.MetadataOverrideTransfer
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Date
import java.util.zip.CRC32
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** Complete, bounded validation of the exact snapshot subsequently given to restore. No mutations. */
internal object RestoreArchivePreflight {
    const val SNAPSHOT_PREFIX = "restore-preflight-"
    private const val MAX_ARCHIVE_BYTES = 2L * 1024 * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 512L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024
    private const val MAP_BYTES = 16 * 1024 * 1024
    private val json = Json {
        allowSpecialFloatingPointValues = true; coerceInputValues = true
        ignoreUnknownKeys = true; useAlternativeNames = false
    }

    data class Result(val sections: Set<BackupSection>, val date: Date?,
        val metadata: ByteArray? = null, val remoteLibraries: String? = null, val settings: Map<String, Any?>? = null)

    fun snapshot(input: InputStream, cacheDir: File, checkCancelled: () -> Unit): File {
        val file = File.createTempFile(SNAPSHOT_PREFIX, ".zip", cacheDir)
        try {
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                var spaceCheck = 0L
                while (true) {
                    checkCancelled()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_ARCHIVE_BYTES) { "Backup archive is too large" }
                    if (total >= spaceCheck) {
                        if (cacheDir.usableSpace < 64L * 1024 * 1024) throw IOException("Not enough space to prepare backup")
                        spaceCheck = total + 8L * 1024 * 1024
                    }
                    output.write(buffer, 0, count)
                }
            }
            return file
        } catch (error: Throwable) { file.delete(); throw error }
    }

    fun ownedSnapshot(cacheDir: File, path: String): File {
        val file = File(path).canonicalFile
        require(file.parentFile == cacheDir.canonicalFile && file.name.startsWith(SNAPSHOT_PREFIX) && file.isFile) {
            "Prepared backup is missing"
        }
        return file
    }

    fun inspect(file: File, selected: Set<BackupSection>? = null, validateContents: Boolean = true,
        checkCancelled: () -> Unit = {}): Result {
        require(file.length() in 1..MAX_ARCHIVE_BYTES) { "Invalid backup archive size" }
        return ZipFile(file).use { zip ->
            val entries = linkedMapOf<String, java.util.zip.ZipEntry>()
            val sections = linkedMapOf<BackupSection, java.util.zip.ZipEntry>()
            var declaredBytes = 0L
            for (entry in zip.entries()) {
                checkCancelled()
                val name = entry.name.replace('\\', '/')
                require(name.isNotEmpty() && !name.startsWith('/') && ':' !in name &&
                    name.split('/').none { it == ".." || it == "." }) { "Invalid backup entry path" }
                require(entries.size < 256 && entries.put(entry.name, entry) == null) { "Duplicate or excessive backup entries" }
                require(entry.size in 0..MAX_ENTRY_BYTES && entry.crc >= 0) { "Invalid backup entry size" }
                declaredBytes += entry.size
                require(declaredBytes <= MAX_TOTAL_BYTES) { "Backup contents are too large" }
                BackupSection.of(entry)?.let { section ->
                    require(sections.put(section, entry) == null) { "Duplicate backup section" }
                }
            }
            require(sections.isNotEmpty()) { "No backup sections found" }
            require(selected == null || sections.keys.containsAll(selected)) { "Selected backup section is missing" }
            if (validateContents) {
                // A central directory alone is insufficient: compare every local entry and CRC with it.
                val seen = hashSetOf<String>()
                ZipInputStream(file.inputStream().buffered()).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var entry = input.nextEntry
                    while (entry != null) {
                        checkCancelled()
                        val expected = entries[entry.name] ?: error("Unindexed backup entry")
                        require(seen.add(entry.name)) { "Duplicate local backup entry" }
                        val crc = CRC32()
                        var size = 0L
                        while (true) {
                            checkCancelled()
                            val count = input.read(buffer)
                            if (count < 0) break
                            size += count
                            require(size <= expected.size && size <= MAX_ENTRY_BYTES) { "Invalid expanded backup size" }
                            crc.update(buffer, 0, count)
                        }
                        input.closeEntry()
                        require(size == expected.size && crc.value == expected.crc) { "Backup checksum mismatch" }
                        entry = input.nextEntry
                    }
                }
                require(seen == entries.keys) { "Backup entry directory is incomplete" }
            }
            var date: Date? = null
            var metadata: ByteArray? = null
            var remote: String? = null
            var settings: Map<String, Any?>? = null
            for ((section, entry) in sections) {
                if (section != BackupSection.INDEX && (selected == null || section !in selected)) continue
                checkCancelled()
                zip.getInputStream(entry).use { input ->
                    when (section) {
                        BackupSection.INDEX -> date = Date(records<BackupIndex>(input, checkCancelled).single().createdAt)
                        BackupSection.HISTORY -> consume<HistoryBackup>(input, checkCancelled)
                        BackupSection.CATEGORIES -> consume<CategoryBackup>(input, checkCancelled)
                        BackupSection.FAVOURITES -> consume<FavouriteBackup>(input, checkCancelled)
                        BackupSection.FAVORITE_ORDER -> consume<FavoriteOrderBackup>(input, checkCancelled)
                        BackupSection.BOOKMARKS -> consume<BookmarkBackup>(input, checkCancelled)
                        BackupSection.SOURCES -> consume<SourceBackup>(input, checkCancelled)
                        BackupSection.SCROBBLING -> consume<ScrobblingBackup>(input, checkCancelled)
                        BackupSection.STATS -> consume<StatisticBackup>(input, checkCancelled)
                        BackupSection.SAVED_FILTERS -> consume<PersistableFilter>(input, checkCancelled)
                        BackupSection.TRACKS -> consume<TrackBackup>(input, checkCancelled)
                        BackupSection.MANGA_PREFERENCES -> {
                            val ids = HashSet<Long>()
                            records<MangaPreferencesBackup>(input, checkCancelled).forEach {
                                require(it.metadataVersion in 0..1 && ids.size < 20_000 && ids.add(it.manga.id)) { "Invalid preference metadata" }
                            }
                        }
                        BackupSection.SETTINGS -> {
                            val value = org.json.JSONObject(singleObject(input, MAP_BYTES).toString())
                            settings = value.keys().asSequence().associateWith { value.get(it) }
                        }
                        BackupSection.SETTINGS_READER_GRID -> singleObject(input, MAP_BYTES)
                        BackupSection.EXACT_COMPLETION -> json.decodeFromString<List<ChapterReadEnvelope>>(
                            bounded(input, ChapterReadTransfer.MAX_BYTES)).single().validate()
                        BackupSection.FOREIGN_IMPORT_STATE -> json.decodeFromString<List<ForeignImportEnvelope>>(
                            bounded(input, ForeignImportTransfer.MAX_BYTES)).single().validate()
                        BackupSection.REMOTE_LIBRARIES -> remote = singleObject(input, MAP_BYTES).toString()
                        BackupSection.TRACKER_LINKS -> TrackerLinkTransfer.decode(singleObject(input,
                            TrackerLinkTransfer.MAX_BYTES).toString().toByteArray())
                        BackupSection.TRACKER_CATEGORIES -> CategoryStatusCodec.decodeTransfer(singleObject(input,
                            CategoryStatusLimits.BYTES).toString())
                        BackupSection.METADATA_OVERRIDES -> metadata = singleObject(input,
                            MetadataOverrideTransfer.MAX_BYTES).toString().toByteArray().also { MetadataOverrideCodec.decode(it) }
                    }
                }
            }
            Result(sections.keys.toSet(), date, metadata, remote, settings)
        }
    }

    private fun singleObject(input: InputStream, maximum: Int): JsonObject {
        val raw = bounded(input, maximum + 2)
        org.koitharu.kotatsu.core.util.BoundedJson.validateObject(
            ("{\"section\":" + raw + "}").toByteArray(Charsets.UTF_8), maximum + 16)
        return (json.parseToJsonElement(raw) as? JsonArray)?.singleOrNull() as? JsonObject
            ?: error("Invalid backup object section")
    }

    private fun bounded(input: InputStream, maximum: Int): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size().toLong() + count <= maximum) { "Backup section is too large" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }

    private inline fun <reified T> records(input: InputStream, noinline checkCancelled: () -> Unit): Sequence<T> =
        records(input, serializer<T>(), checkCancelled)

    private fun <T> records(input: InputStream, serializer: DeserializationStrategy<T>, checkCancelled: () -> Unit): Sequence<T> =
        json.decodeToSequence(RecordBoundedInput(input, checkCancelled), serializer, DecodeSequenceMode.ARRAY_WRAPPED)
            .onEach { checkCancelled() }

    private inline fun <reified T> consume(input: InputStream, noinline checkCancelled: () -> Unit) {
        var count = 0
        records<T>(input, checkCancelled).forEach { require(++count <= 1_000_000) { "Too many backup records" } }
    }

    /** Bound each streamed record/string before the deserializer can allocate it. */
    private class RecordBoundedInput(input: InputStream, private val checkCancelled: () -> Unit) : java.io.FilterInputStream(input) {
        private var depth = 0
        private var quoted = false
        private var escaped = false
        private var recordBytes = 0
        private var stringBytes = 0
        override fun read(): Int = super.read().also { if (it >= 0) accept(it) }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            checkCancelled()
            val count = `in`.read(bytes, offset, length)
            for (i in offset until offset + maxOf(count, 0)) accept(bytes[i].toInt() and 255)
            return count
        }
        private fun accept(value: Int) {
            if (depth > 1) require(++recordBytes <= 32 * 1024 * 1024) { "Backup record is too large" }
            if (quoted) {
                require(++stringBytes <= 16 * 1024 * 1024) { "Backup string is too large" }
                if (escaped) escaped = false else if (value == 92) escaped = true else if (value == 34) quoted = false
            } else when (value) {
                34 -> { quoted = true; stringBytes = 0 }
                91, 123 -> { depth++; require(depth <= 64) { "Backup nesting is too deep" } }
                93, 125 -> { depth--; if (depth <= 1) recordBytes = 0 }
            }
        }
    }
}
