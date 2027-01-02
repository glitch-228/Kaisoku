package org.koitharu.kotatsu.reader.domain

import org.junit.Assert.*
import org.junit.Test

class BorderCropDetectorTest {
    @Test fun blackAndWhiteMarginsKeepAContentPadding() {
        for (border in intArrayOf(-1, -0x1000000)) {
            val pixels = page(100, 120, border)
            val result = checkNotNull(BorderCropDetector.detect(pixels, 100, 120))
            assertEquals(BorderCropDetector.Bounds(18, 18, 82, 102), result)
        }
    }

    @Test fun edgeDetailPreventsOvercropping() {
        val pixels = page(100, 120, -1)
        pixels[50 * 100 + 1] = -0x1000000
        assertEquals(0, BorderCropDetector.detect(pixels, 100, 120)?.left)
    }

    @Test fun blankSmallAndTransparentPagesAreNotCropped() {
        for (color in intArrayOf(-1, -0x1000000, 0))
            assertNull(BorderCropDetector.detect(IntArray(100 * 100) { color }, 100, 100))
        assertNull(BorderCropDetector.detect(IntArray(10 * 100), 10, 100))
        val tinyMark = IntArray(10000) { -1 }.apply { this[5050] = -0x1000000 }
        assertNull(BorderCropDetector.detect(tinyMark, 100, 100))
    }

    @Test fun nonUniformBordersDoNotGuessAPolarity() {
        val pixels = page(100, 120, -1).apply { this[0] = -0x1000000 }
        assertNull(BorderCropDetector.detect(pixels, 100, 120))
    }

    @Test fun veryLargeImagesAlwaysUseABoundedPowerOfTwoSample() {
        for ((width, height) in listOf(4000 to 6000, 12000 to 30000, 1000 to 100000, Int.MAX_VALUE to 1000)) {
            val sample = BorderCropDetector.sampleSize(width, height)
            assertEquals(1, Integer.bitCount(sample))
            val w = (width.toLong() + sample - 1) / sample
            val h = (height.toLong() + sample - 1) / sample
            assertTrue(w * h <= BorderCropDetector.MAX_PIXELS)
            assertTrue(maxOf(w, h) <= BorderCropDetector.MAX_DIMENSION)
        }
    }

    @Test fun maximumSampleScanKeepsBoundsAndReportsHostTiming() {
        val pixels = page(1024, 1024, -0x1000000)
        val started = System.nanoTime()
        repeat(5) { assertNotNull(BorderCropDetector.detect(pixels, 1024, 1024)) }
        println("bounded crop5x1048576pixels hostNs=" + (System.nanoTime() - started))
    }

    private fun page(width: Int, height: Int, border: Int): IntArray = IntArray(width * height) { index ->
        val x = index % width
        val y = index / width
        if (x in 20 until width - 20 && y in 20 until height - 20) 0xff336699.toInt() else border
    }
}
