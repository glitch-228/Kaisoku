package org.koitharu.kotatsu.local.data.input

import android.app.Application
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
        val file = File.createTempFile("native-reader-fixture-", ".pdf")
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
            assertEquals(2, parser.getPages(chapter).size)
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
