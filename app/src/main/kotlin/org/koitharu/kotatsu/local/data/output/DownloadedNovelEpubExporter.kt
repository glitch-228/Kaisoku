package org.koitharu.kotatsu.local.data.output

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.safety.Safelist
import org.koitharu.kotatsu.core.archive.ArchiveRepository
import org.koitharu.kotatsu.core.util.AlphanumComparator
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.hasImageExtension
import org.koitharu.kotatsu.local.data.hasZipExtension
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.zip.ZipFile

/** Explicit export from the existing offline text archive. Source files are strictly read-only. */
internal class DownloadedNovelEpubExporter(
    private val isProtected: (File) -> Boolean = { file -> ArchiveRepository.inspectEntries(file).any { it.isEncrypted } },
) {
    fun export(source: File, destination: File, checkCancelled: () -> Unit = {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }): File {
        require(source.canonicalFile != destination.canonicalFile && !destination.exists()) { "EPUB export requires a new file" }
        val parent = destination.absoluteFile.parentFile ?: throw IOException("Export directory is unavailable")
        require(parent.isDirectory) { "Export directory is unavailable" }
        val original = if (source.isDirectory) FolderSource(source) else openArchive(source)
        var chapterSource: ChapterSource? = null
        val temporary = File.createTempFile(".novel-epub-", ".tmp", parent)
        try {
            original.use { root ->
                val index = MangaIndex(root.open("index.json").use { readText(it, 8 * 1024 * 1024) })
                val manga = requireNotNull(index.getMangaInfo()) { "Downloaded title metadata is missing" }
                val chapters = manga.chapters.orEmpty()
                require(chapters.isNotEmpty() && chapters.size <= 5_000) { "No downloaded chapters to export" }
                temporary.outputStream().buffered().use { output ->
                    ReflowEpubWriter.write(output, manga.title, manga.authors, chapters.size, checkCancelled,
                        identifier = "urn:kaisoku:${manga.source.name}:${manga.id}", sourceIdentity = manga.source.name) { position ->
                        checkCancelled()
                        chapterSource?.close()
                        val chapter = chapters[position]
                        val container = if (source.isDirectory) {
                            val relative = index.getChapterFileName(chapter.id) ?: throw IOException("Downloaded chapter path is missing")
                            val file = File(source, relative).canonicalFile
                            require(file.toPath().startsWith(source.canonicalFile.toPath())) { "Chapter path leaves the downloaded title" }
                            if (file.isDirectory) FolderSource(file) else openArchive(file)
                        } else BorrowedSource(root)
                        chapterSource = container
                        val pattern = if (source.isDirectory) null else index.getChapterNamesPattern(chapter)
                        val names = container.names.filter { name -> pattern == null || pattern.matches(name.substringBeforeLast('.', name)) }
                            .sortedWith(AlphanumComparator())
                        val html = names.singleOrNull { it.endsWith(".html", true) || it.endsWith(".htm", true) }
                            ?: throw IOException("Downloaded chapter text is missing")
                        val text = container.open(html).use { readText(it, 4 * 1024 * 1024) }
                        chapterPage(position, chapter, text, names.filter(::hasImageExtension), container)
                    }
                }
            }
            chapterSource?.close()
            chapterSource = null
            checkCancelled()
            // Same-directory publication with no replacement: concurrent output claims remain intact.
            Files.move(temporary.toPath(), destination.toPath())
            return destination
        } finally {
            chapterSource?.close()
            temporary.delete()
        }
    }

    private fun openArchive(file: File): ChapterSource {
        require(file.isFile && hasZipExtension(file.name) && !isProtected(file)) {
            "Export requires an unprotected downloaded text archive"
        }
        return ZipSource(file)
    }

    private fun chapterPage(position: Int, chapter: MangaChapter, html: String, images: List<String>,
        source: ChapterSource): ReflowEpubWriter.Page {
        val doc = Jsoup.parseBodyFragment(html)
        val assets = linkedMapOf<Int, ReflowEpubWriter.Asset>()
        for (image in doc.select("img")) {
            val reference = image.attr("src")
            val number = reference.removePrefix("kaisoku-page:").toIntOrNull()?.takeIf { reference.startsWith("kaisoku-page:") }
                ?: throw IOException("Downloaded chapter contains an unavailable illustration")
            val name = images.getOrNull(number - 1) ?: throw IOException("Downloaded chapter illustration is missing")
            val extension = name.substringAfterLast('.').lowercase()
            val mime = when (extension) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                else -> throw IOException("Unsupported downloaded illustration format")
            }
            val asset = assets.getOrPut(number) {
                ReflowEpubWriter.Asset("image-$position-$number.$extension", mime) { source.open(name) }
            }
            image.attr("src", "cid:${asset.name}")
            image.removeAttr("srcset"); image.removeAttr("data-src")
        }
        val cleaned = Jsoup.clean(doc.body().html(), Safelist.relaxed().addProtocols("img", "src", "cid"))
        val body = Jsoup.parseBodyFragment(cleaned).apply {
            outputSettings().syntax(Document.OutputSettings.Syntax.xml).prettyPrint(false)
        }
        body.select("img[src]").forEach { image -> image.attr("src", image.attr("src").removePrefix("cid:")) }
        return ReflowEpubWriter.Page(chapter.title.orEmpty(), body.body().html(),
            identity = "${chapter.source.name}:${chapter.id}", assets = assets.values.toList())
    }

    private interface ChapterSource : Closeable {
        val names: List<String>
        fun open(name: String): InputStream
    }
    private class ZipSource(file: File) : ChapterSource {
        private val zip = ZipFile(file)
        override val names = try {
            zip.entries().asSequence().filterNot { it.isDirectory }.take(100_001).map { it.name }.toList().also {
                require(it.size <= 100_000 && it.distinct().size == it.size) { "Invalid downloaded archive entries" }
            }
        } catch (error: Throwable) { zip.close(); throw error }
        override fun open(name: String): InputStream = zip.getInputStream(zip.getEntry(name) ?: throw IOException("Archive entry is missing"))
        override fun close() = zip.close()
    }
    private class FolderSource(private val folder: File) : ChapterSource {
        override val names = folder.listFiles()?.filter { it.isFile }?.map { it.name }
            ?: throw IOException("Downloaded title folder is unavailable")
        override fun open(name: String): InputStream {
            val file = File(folder, name).canonicalFile
            require(file.parentFile == folder.canonicalFile) { "Downloaded file leaves its directory" }
            return file.inputStream()
        }
        override fun close() = Unit
    }
    private class BorrowedSource(private val source: ChapterSource) : ChapterSource by source {
        override fun close() = Unit
    }
    private fun readText(input: InputStream, maximum: Int): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size().toLong() + count <= maximum) { "Downloaded chapter metadata or text is too large" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray().decodeToString(throwOnInvalidSequence = true)
    }
}
