package org.koitharu.kotatsu.reader.ui.pager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidedPageTest {
    @Test
    fun blankPagesSkipBothDirections() {
        for (order in BubbleOrder.entries) {
            assertTrue(GuidedPage(IntArray(380 * 480) { -1 }, 380, 480)
                .scan(order, { true }, LetterBank()).isEmpty())
        }
    }

    @Test
    fun magnificationDoesNotAffectDetection() {
        assertEquals(2f, adjustBubbleZoom(2f, 0), 0.001f)
        assertEquals(2.3f, adjustBubbleZoom(2f, 1), 0.001f)
        assertEquals(2.5f, adjustBubbleZoom(2f, 2), 0.001f)
    }

    @Test
    fun `offset captions that touch keep both words and omit the empty corners`() {
        val pixels = IntArray(380 * 480) { 0xff000000.toInt() }
        var color = -1
        fun fillRect(x: Int, y: Int, w: Int, h: Int) {
            for (row in y until y + h) pixels.fill(color, row * 380 + x, row * 380 + x + w)
        }
        run {
            fillRect(180, 40, 84, 142)
            fillRect(100, 140, 84, 142)
            color = 0xff000000.toInt()
            // Connected letter strokes and detached dots, as in cursive scripts.
            for ((x, y) in listOf(192 to 130, 112 to 230)) {
                fillRect(x, y, 60, 8)
                for (dx in 0..50 step 10) fillRect(x + dx, y - 24, 6, 26)
                fillRect(x + 20, y - 38, 6, 6)
            }
        }
        val stops = GuidedPage(pixels, 380, 480).scan(BubbleOrder.RTL, { true }, LetterBank())
        assertEquals(1, stops.size)
        val stop = stops.single()
        assertTrue(stop.includes(223, 110) && stop.includes(140, 210))
        assertTrue(!stop.includes(130, 60) && !stop.includes(235, 250))
    }
}
