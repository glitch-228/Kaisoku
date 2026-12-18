package org.koitharu.kotatsu.local.data.input

import android.graphics.Rect
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.koitharu.kotatsu.core.image.PdfRegionDecoder
import kotlinx.coroutines.runBlocking
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfReaderRenderingTest {
    @Test fun noOutlinePdfReadsInPlaceAndTilesPreservePageCoordinates() {
        val file = File.createTempFile("Статьи по языкознанию ", ".pdf")
        try {
            val document = PdfDocument()
            try {
                for (number in 0..1) {
                    val page = document.startPage(PdfDocument.PageInfo.Builder(100, 200, number).create())
                    page.canvas.drawColor(Color.WHITE)
                    page.canvas.drawRect(0f, 0f, 50f, 200f, Paint().apply { color = Color.RED })
                    page.canvas.drawText("Chapter ${number + 1}", 10f, 30f, Paint().apply { color = Color.BLACK; textSize = 12f })
                    document.finishPage(page)
                }
                file.outputStream().use(document::writeTo)
            } finally { document.close() }
            val original = file.readBytes()
            assertEquals(2, PdfPages.count(file))
            val parser = LocalPdfParser(file)
            val manga = parser.getManga(true).manga
            val chapter = manga.chapters!!.single()
            runBlocking {
                val reader = LocalMangaParser(Uri.parse(manga.url))
                assertFalse(reader.isNovel())
                val pages = reader.getPages(chapter)
                assertEquals(2, pages.size)
                val decoder = PdfRegionDecoder()
                try {
                    val size = decoder.init(InstrumentationRegistry.getInstrumentation().targetContext, Uri.parse(pages.first().url))
                    val base = decoder.decodeRegion(Rect(0, 0, size.x, size.y), 2)
                    try {
                        assertTrue(base.width.toLong() * base.height <= 8_000_000L)
                        assertEquals(base.width * 2, base.height)
                        assertEquals(Color.RED, base.getPixel(base.width / 4, base.height / 2))
                        assertEquals(Color.WHITE, base.getPixel(base.width * 3 / 4, base.height / 2))
                    } finally { base.recycle() }
                    val zoom = decoder.decodeRegion(Rect(size.x / 2 - 100, size.y / 2, size.x / 2 + 100, size.y / 2 + 100), 1)
                    try {
                        assertEquals(200, zoom.width)
                        assertEquals(Color.RED, zoom.getPixel(25, 50))
                        assertEquals(Color.WHITE, zoom.getPixel(175, 50))
                    } finally { zoom.recycle() }
                } finally { decoder.recycle() }
            }
            val all = PdfPages.render(file, 0, 100, 200)
            try {
                assertEquals(Color.RED, all.getPixel(20, 100))
                assertEquals(Color.WHITE, all.getPixel(80, 100))
            } finally { all.recycle() }
            val tile = PdfPages.renderRegion(file, 0, 1f, 60f, 80f, 20, 20)
            try { assertEquals(Color.WHITE, tile.getPixel(5, 5)) } finally { tile.recycle() }
            try { PdfPages.renderRegion(file, 0, 1f, 0f, 0f, 8000, 8000); fail("Oversized allocation") }
            catch (_: IllegalArgumentException) { }
            assertArrayEquals(original, file.readBytes())
        } finally { PdfPages.release(); file.delete() }
    }
}
