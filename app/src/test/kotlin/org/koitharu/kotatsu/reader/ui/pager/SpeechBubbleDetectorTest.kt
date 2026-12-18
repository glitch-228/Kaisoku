package org.koitharu.kotatsu.reader.ui.pager

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

class SpeechBubbleDetectorTest {
    @Test
    fun `oversized samples are rejected before analysis`() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            SpeechBubbleDetector(IntArray(2_000_001), 2_000_001, 1)
        }
    }

    @Test
    fun `cancelled gesture stops the pixel scan`() {
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
            SpeechBubbleDetector(IntArray(100 * 100) { -1 }, 100, 100) {
                throw java.util.concurrent.CancellationException()
            }.find(50, 50)
        }
    }

    // Published donor 6c4485494399 drawings, frozen after their original geometric assertions.
    // Tests use pixels, avoiding desktop AWT classes in the Android compiler's boot classpath.
    @Test fun balloonsCaptionsTailsAndArtworkKeepTheirExpectedOutlines() {
        val names = requireNotNull(javaClass.getResourceAsStream("/speech-bubbles/index.txt"))
            .bufferedReader().use { it.readLines() }.filter { it.isNotBlank() }
        assertTrue(names.size >= 60)
        for (name in names) {
            DataInputStream(GZIPInputStream(requireNotNull(javaClass.getResourceAsStream("/speech-bubbles/$name")))).use { input ->
                val width = input.readInt(); val height = input.readInt()
                val x = input.readInt(); val y = input.readInt()
                val wide = input.readBoolean(); val radius = input.readInt(); val fits = input.readBoolean()
                val pixels = IntArray(width * height) { input.readInt() }
                val detector = SpeechBubbleDetector(pixels, width, height)
                val bubble = detector.find(x, y, wide, radius) { fits }
                assertEquals(name, input.readBoolean(), detector.clipped)
                fun compare(value: DetectedBubble?) {
                    assertEquals(name, input.readBoolean(), value != null)
                    if (value == null) return
                    assertEquals(name, BubbleBounds(input.readInt(), input.readInt(), input.readInt(), input.readInt()), value.bounds)
                    assertEquals(name, input.readInt(), value.paperColor)
                    assertEquals(name, input.readInt(), value.bodies)
                    assertArrayEquals(name, IntArray(input.readInt()) { input.readInt() }, value.points)
                    compare(value.single)
                }
                compare(bubble)
                assertEquals(name, -1, input.read())
            }
        }
    }

    @Test fun smallRepliesEnlargeMoreWithoutTakingOverTheScreen() {
        val reply = bubbleZoomFactor(120f, 241f, 1200f, 2600f)
        val dialogue = bubbleZoomFactor(239f, 384f, 1200f, 2600f)
        assertTrue(reply in 2f..2.5f)
        assertTrue(dialogue in 1.5f..2f)
        assertEquals(dialogue, bubbleZoomFactor(384f, 239f, 2600f, 1200f), .001f)
        assertTrue(bubbleZoomFactor(220f, 250f, 360f, 760f) * 220 <= 260)
        assertTrue(bubbleZoomFactor(10f, 10f, 360f, 760f) <= 4f)
    }
}
