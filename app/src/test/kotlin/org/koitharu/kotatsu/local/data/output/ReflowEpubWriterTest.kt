package org.koitharu.kotatsu.local.data.output

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.local.data.book.BookArchive
import org.koitharu.kotatsu.local.data.book.BookArchiveEntry
import org.koitharu.kotatsu.local.data.book.EpubParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

class ReflowEpubWriterTest {
    @Test
    fun `export round trips metadata spine text and illustration through our reader`() {
        val bytes = ByteArrayOutputStream().also { out ->
            ReflowEpubWriter.write(out, "A & <B>", setOf("Writer & Co"), 2) { index ->
                ReflowEpubWriter.Page("Part ${index + 1}", reflowPdfText("First line\nnext line.\n\nNew paragraph."),
                    if (index == 1) byteArrayOf(1, 2, 3) else null)
            }
        }.toByteArray()
        val files = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            assertEquals("mimetype", entry!!.name)
            assertEquals(ZipEntry.STORED, entry.method)
            while (entry != null) {
                files[entry.name] = zip.readBytes()
                entry = zip.nextEntry
            }
        }
        val archive = object : BookArchive {
            override val entries = files.map { BookArchiveEntry(it.key, it.value.size.toLong()) }
            override fun read(name: String, maximumBytes: Long) = files.getValue(name).also {
                assertTrue(it.size <= maximumBytes)
            }
        }
        val book = EpubParser.parse(archive)
        assertEquals("A & <B>", book.title)
        assertEquals(setOf("Writer & Co"), book.authors)
        assertEquals(listOf("OEBPS/page-0.xhtml", "OEBPS/page-1.xhtml"), book.chapters.map { it.path })
        assertEquals(listOf("Part 1", "Part 2"), book.navigation.map { it.title })
        val html = book.readChapter(archive, book.chapters[1]) { "file:///$it" }
        assertTrue(html.contains("First line next line."))
        assertTrue(html.contains("page-1.jpg"))
        assertFalse(html.contains("<script"))
    }

    @Test
    fun `cancel stops before loading another page`() {
        var loaded = 0
        assertThrows(InterruptedException::class.java) {
            ReflowEpubWriter.write(ByteArrayOutputStream(), "Book", emptySet(), 10,
                { if (loaded == 2) throw InterruptedException() }) {
                loaded++
                ReflowEpubWriter.Page("Part", "<p>Text</p>")
            }
        }
        assertEquals(2, loaded)
    }

    @Test
    fun `reflow joins broken words and escapes document text`() {
        assertEquals("<p>A broken word &amp; &lt;tag&gt;.</p><p>Second paragraph.</p>",
            reflowPdfText("A bro-\nken word & <tag>.\n\nSecond paragraph."))
    }
}
