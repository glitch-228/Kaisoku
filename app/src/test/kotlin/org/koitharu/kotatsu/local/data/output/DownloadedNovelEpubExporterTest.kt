package org.koitharu.kotatsu.local.data.output

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.book.BookArchive
import org.koitharu.kotatsu.local.data.book.BookArchiveEntry
import org.koitharu.kotatsu.local.data.book.EpubParser
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class DownloadedNovelEpubExporterTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun singleArchiveExportsOfflineTextImagesAndExactSourceChapterIdentities() {
        val source = fixture()
        val original = source.readBytes()
        val target = File(temporary.root, "novel.epub")
        DownloadedNovelEpubExporter { false }.export(source, target)
        ZipFile(target).use { zip ->
            val opf = zip.getInputStream(zip.getEntry("OEBPS/package.opf")).reader().readText()
            assertTrue(opf.contains("urn:kaisoku:REMANGA:123"))
            assertTrue(opf.contains("REMANGA:456"))
            val html = zip.getInputStream(zip.getEntry("OEBPS/page-0.xhtml")).reader().readText()
            assertTrue(html.contains("A readable paragraph"))
            assertTrue(html.contains("image-0-1.jpg"))
            assertFalse(html.contains("<script"))
            assertEquals("image", zip.getInputStream(zip.getEntry("OEBPS/image-0-1.jpg")).reader().readText())
            val archive = object : BookArchive {
                override val entries = zip.entries().asSequence().map { BookArchiveEntry(it.name, it.size) }.toList()
                override fun read(name: String, maximumBytes: Long) = zip.getInputStream(zip.getEntry(name)).readBytes().also {
                    require(it.size <= maximumBytes)
                }
            }
            assertEquals("Novel", EpubParser.parse(archive).title)
        }
        assertArrayEquals(original, source.readBytes())
    }

    @Test fun directoryOfChapterArchivesKeepsTheSameChapterIdentity() {
        val folder = temporary.newFolder("Downloaded novel")
        val index = index("chapter.cbz")
        File(folder, "index.json").writeText(index.toString())
        writeChapter(File(folder, "chapter.cbz"), includeIndex = false)
        val target = File(temporary.root, "directory.epub")
        DownloadedNovelEpubExporter { false }.export(folder, target)
        ZipFile(target).use { zip ->
            assertTrue(zip.getInputStream(zip.getEntry("OEBPS/package.opf")).reader().readText().contains("REMANGA:456"))
        }
    }

    @Test fun cancellationAndProtectedInputNeverPublishOrChangeTheOriginal() {
        val source = fixture()
        val original = source.readBytes()
        val target = File(temporary.root, "cancelled.epub")
        var checks = 0
        assertThrows(InterruptedException::class.java) {
            DownloadedNovelEpubExporter { false }.export(source, target) { if (++checks > 3) throw InterruptedException() }
        }
        assertFalse(target.exists())
        assertFalse(temporary.root.listFiles()!!.any { it.name.startsWith(".novel-epub-") })
        assertArrayEquals(original, source.readBytes())
        assertThrows(IllegalArgumentException::class.java) { DownloadedNovelEpubExporter { true }.export(source, target) }
        assertFalse(target.exists())
    }

    @Test fun existingDestinationAndMissingIllustrationFailWithoutOverwritingAnything() {
        val source = fixture()
        val target = temporary.newFile("existing.epub").also { it.writeText("user book") }
        assertThrows(IllegalArgumentException::class.java) { DownloadedNovelEpubExporter { false }.export(source, target) }
        assertEquals("user book", target.readText())
        val missing = File(temporary.root, "missing.cbz")
        writeChapter(missing, includeIndex = true, image = false)
        val output = File(temporary.root, "missing.epub")
        assertThrows(Exception::class.java) { DownloadedNovelEpubExporter { false }.export(missing, output) }
        assertFalse(output.exists())
    }

    private fun fixture() = File(temporary.root, "novel.cbz").also { writeChapter(it, true) }
    private fun writeChapter(file: File, includeIndex: Boolean, image: Boolean = true) {
        ZipOutputStream(file.outputStream()).use { zip ->
            val entries = linkedMapOf("00000000_00010000.html" to
                "<p>A readable paragraph</p><img src=\"kaisoku-page:1\"><script>private script</script>")
            if (includeIndex) entries["index.json"] = index(null).toString()
            if (image) entries["00000000_00010001.jpg"] = "image"
            entries.forEach { (name, value) -> zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry() }
        }
    }
    private fun index(filename: String?): MangaIndex {
        val chapter = MangaChapter(id = 456, title = "Chapter", number = 1f, volume = 0, url = "/chapter/456",
            scanlator = null, uploadDate = 0, branch = null, source = MangaParserSource.REMANGA)
        val manga = Manga(id = 123, title = "Novel", altTitles = emptySet(), url = "/novel", publicUrl = "https://example.org/novel",
            rating = -1f, contentRating = null, coverUrl = null, tags = emptySet(), state = null, authors = setOf("Author"),
            source = MangaParserSource.REMANGA, largeCoverUrl = null, description = null, chapters = listOf(chapter))
        return MangaIndex(null).apply { setMangaInfo(manga); addChapter(IndexedValue(0, chapter), filename) }
    }
}
