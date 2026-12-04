package org.koitharu.kotatsu.local.data.output

import android.util.AtomicFile
import androidx.core.net.toFile
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.internal.closeQuietly
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.core.util.ext.deleteAwait
import org.koitharu.kotatsu.core.util.ext.takeIfReadable
import org.koitharu.kotatsu.core.util.ext.toFileNameSafe
import org.koitharu.kotatsu.core.zip.ZipOutput
import org.koitharu.kotatsu.local.data.hasImageExtension
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import java.io.File

class LocalMangaDirOutput(
    rootFile: File,
    manga: Manga,
) : LocalMangaOutput(rootFile) {

    private val chaptersOutput = HashMap<MangaChapter, ZipOutput>()
    private val mutex = Mutex()
    private val access = DirectoryOutputAccess.open(rootFile) {
        check(rootFile.isDirectory || rootFile.mkdirs()) { "Cannot create download directory: $rootFile" }
        MangaIndex(File(rootFile, ENTRY_NAME_INDEX).takeIfReadable()?.readText()).apply {
            if (!manga.isLocal) setMangaInfo(manga)
        }
    }
    private val index = access.value

    override suspend fun mergeWithExisting() = Unit

    override suspend fun addCover(file: File, type: MimeType?) = mutex.withLock {
        access.checkOpen()
        val name = buildString {
            append("cover")
            MimeTypes.getExtension(type)?.let { ext ->
                append('.')
                append(ext)
            }
        }
        runInterruptible(Dispatchers.IO) {
            file.copyTo(File(rootFile, name), overwrite = true)
        }
        index.setCoverEntry(name)
        flushIndex()
    }

    override suspend fun addPage(chapter: IndexedValue<MangaChapter>, file: File, pageNumber: Int, type: MimeType?) =
        mutex.withLock {
            access.checkOpen()
            val output = chaptersOutput.getOrPut(chapter.value) {
                ZipOutput(File(rootFile, chapterFileName(chapter) + SUFFIX_TMP))
            }
            val name = buildString {
                append(FILENAME_PATTERN.format(chapter.value.branch.hashCode(), chapter.index + 1, pageNumber))
                MimeTypes.getExtension(type)?.let { ext ->
                    append('.')
                    append(ext)
                }
            }
            runInterruptible(Dispatchers.IO) {
                output.put(name, file)
            }
            index.addChapter(chapter, chapterFileName(chapter))
        }

    override suspend fun flushChapter(chapter: MangaChapter): Boolean = mutex.withLock {
        access.checkOpen()
        val output = chaptersOutput.remove(chapter) ?: return@withLock false
        output.flushAndFinish()
        flushIndex()
        true
    }

    override suspend fun finish() = mutex.withLock {
        access.checkOpen()
        flushIndex()
        for (output in chaptersOutput.values) {
            output.flushAndFinish()
        }
        chaptersOutput.clear()
    }

    override suspend fun cleanup() = mutex.withLock {
        access.checkOpen()
        for (output in chaptersOutput.values) {
            output.file.deleteAwait()
        }
    }

    override fun close() {
        try { for (output in chaptersOutput.values) output.closeQuietly() }
        finally { access.close() }
    }

    suspend fun deleteChapters(ids: Set<Long>) = deletionMutex.withLock {
        mutex.withLock {
            check(chaptersOutput.isEmpty()) { "Finish or cancel downloads before deleting chapters" }
            access.deleting { deleteChaptersLocked(ids) }
        }
    }

    private suspend fun deleteChaptersLocked(ids: Set<Long>) {
        MangaIndex.read(File(rootFile, ENTRY_NAME_INDEX))?.let(index::setFrom)
        if (index.getMangaInfo() == null) {
            check(!File(rootFile, ENTRY_NAME_INDEX).exists()) { "The chapter index is damaged" }
            // Freeze the legacy order-derived IDs before removing any sibling.
            val imported = org.koitharu.kotatsu.local.data.input.LocalMangaParser(rootFile).getManga(true).manga
            index.setImportedMangaInfo(imported)
            imported.chapters.orEmpty().forEachIndexed { order, chapter ->
                index.addChapter(IndexedValue(order, chapter.copy(number = order + 1f)), chapter.url.toUri().fragment.orEmpty())
            }
            flushIndex()
            check(MangaIndex.read(File(rootFile, ENTRY_NAME_INDEX))?.getMangaInfo()?.chapters?.map { it.id }?.toSet() ==
                imported.chapters.orEmpty().map { it.id }.toSet()) { "Cannot verify the persisted chapter index" }
        }
        if (index.getMangaInfo()?.isLocal == true) {
            // Newly copied chapters use path identities; persist them before another deletion.
            val fresh = org.koitharu.kotatsu.local.data.input.LocalMangaParser(rootFile).getManga(true).manga
            fresh.chapters.orEmpty().forEachIndexed { order, chapter ->
                index.addChapter(IndexedValue(order, chapter.copy(number = order + 1f)), chapter.url.toUri().fragment.orEmpty())
            }
            flushIndex()
        }
        val manga = checkNotNull(index.getMangaInfo())
        val chapters = checkNotNull(manga.chapters) {
            "No chapters found"
        }.withIndex()
        val victims = chapters.filter { it.value.id in ids }
        check(victims.map { it.value.id }.toSet() == ids) { "Some requested chapters were not found" }
        val root = rootFile.canonicalFile
        // Resolve every target before changing files. Imported chapter paths live in URI fragments.
        val targets = victims.map { chapter ->
            val file = index.getChapterFileName(chapter.value.id)?.let { File(rootFile, it) }
                ?: chapter.value.url.toUri().let { uri ->
                    val base = uri.toFile()
                    uri.fragment?.takeIf { it.isNotEmpty() }?.let { File(base, it) } ?: base
                }
            val target = file.canonicalFile
            check(target.toPath().startsWith(root.toPath())) { "Chapter path is outside the title directory" }
            chapter.value.id to target
        }
        for ((id, target) in targets) {
            index.markChapterDeletion(id)
            flushIndex()
            if (target == root || manga.isLocal && target.isDirectory) {
                // Loose pages form one chapter alongside subdirectories and chapter archives.
                runInterruptible(Dispatchers.IO) {
                    val pages = checkNotNull(target.listFiles()) { "Cannot list the chapter directory" }
                    val pattern = if (manga.isLocal) null else index.getChapterNamesPattern(victims.single { it.value.id == id }.value)
                    val selected = pages.filter { it.isFile && hasImageExtension(it.name) &&
                        (pattern == null || pattern.matches(it.name.substringBefore('.'))) }
                    check(selected.all { it.canonicalFile.parentFile == target }) { "Chapter page is outside the title directory" }
                    selected.forEach { page ->
                        check(page.canonicalFile.parentFile == target) { "Chapter page is outside the title directory" }
                        check(page.delete()) { "Cannot delete chapter page" }
                    }
                }
            } else {
                target.deleteAwait()
            }
            index.removeChapter(id)
            index.finishChapterDeletion(id)
            flushIndex()
        }
    }

    fun setIndex(newIndex: MangaIndex) {
        access.checkOpen()
        index.setFrom(newIndex)
    }

    private suspend fun ZipOutput.flushAndFinish() = runInterruptible(Dispatchers.IO) {
        val e: Throwable? = try {
            finish()
            null
        } catch (e: Throwable) {
            e
        } finally {
            close()
        }
        if (e == null) {
            val resFile = File(file.absolutePath.removeSuffix(SUFFIX_TMP))
            file.renameTo(resFile)
        } else {
            file.delete()
            throw e
        }
    }

    private fun chapterFileName(chapter: IndexedValue<MangaChapter>): String {
        index.getChapterFileName(chapter.value.id)?.let {
            return it
        }
        val baseName = buildString {
            append(chapter.index)
            chapter.value.title?.nullIfEmpty()?.let {
                append('_')
                append(it.toFileNameSafe())
            }
            if (length > 32) {
                deleteRange(31, lastIndex)
            }
        }
        var i = 0
        while (true) {
            val name = (if (i == 0) baseName else baseName + "_$i") + ".cbz"
            if (!File(rootFile, name).exists()) {
                return name
            }
            i++
        }
    }

    private suspend fun flushIndex() = runInterruptible(Dispatchers.IO) {
        val file = AtomicFile(File(rootFile, ENTRY_NAME_INDEX))
        val stream = file.startWrite()
        try {
            stream.write(index.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: Throwable) {
            file.failWrite(stream)
            throw error
        }
    }

    companion object {

        private val deletionMutex = Mutex()
        private const val FILENAME_PATTERN = "%08d_%04d%04d"
    }
}
