package org.koitharu.kotatsu.core.image

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class JxlHeaderBudgetTest {
    @Test fun detectsRawAndContainerSignaturesWithoutTrustingMimeOrFilename() {
        val raw = byteArrayOf(0xff.toByte(), 0x0a, 1, 2)
        val container = byteArrayOf(0,0,0,12,0x4a,0x58,0x4c,0x20,0x0d,0x0a,0x87.toByte(),0x0a)
        assertEquals(ReaderImageHeader.Format.JXL, ReaderImageHeader.detect(raw, raw.size))
        assertEquals(ReaderImageHeader.Format.JXL, ReaderImageHeader.detect(container, container.size))
        assertNull(ReaderImageHeader.detect(container, container.size - 1))
        assertNull(ReaderImageHeader.detect(container.copyOf().apply { this[6] = 0 }, container.size))
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
        assertEquals(ReaderImageHeader.Format.JPEG, ReaderImageHeader.detect(jpeg, jpeg.size))
    }

    @Test fun dimensionsAreBudgetedBeforeAnyNativeLibraryOrBitmapAllocation() {
        assertEquals(4L * 1024 * 1024, JxlDecoder.checkedBitmapBytes(1024, 1024, 64L * 1024 * 1024, false))
        for ((width, height) in listOf(0 to 10, -1 to 100, Int.MAX_VALUE to Int.MAX_VALUE, 4096 to 4096)) {
            assertThrows(IOException::class.java) { JxlDecoder.checkedBitmapBytes(width, height, 64L * 1024 * 1024, false) }
        }
        assertThrows(IOException::class.java) { JxlDecoder.checkedBitmapBytes(2048, 2048, 32L * 1024 * 1024, true) }
    }
}
