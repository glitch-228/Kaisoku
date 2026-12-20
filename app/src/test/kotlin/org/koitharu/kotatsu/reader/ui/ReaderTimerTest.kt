package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.*
import org.junit.Test

class ReaderTimerTest {
    @Test fun frequencyAndBoostSetRealPageDuration() {
        for (frame in listOf(8L, 16L, 33L)) {
            for (boost in listOf(1f, 2f, 5f)) {
                val clock = PageClock()
                val interval = ScrollTimer.delayForSpeed(1f)
                val first = (1..200).first { clock.advance(frame, interval, boost, 1f, false, true) }
                assertEquals((interval / boost).coerceAtLeast(300f).toDouble(), (frame * first).toDouble(), frame.toDouble())
            }
        }
    }

    @Test fun subpixelTicksCountAndBoostPreservesElapsedTime() {
        val clock = PageClock()
        repeat(50) { assertFalse(clock.advance(10, 1000, 1f, 1f, false, false)) }
        repeat(24) { assertFalse(clock.advance(10, 1000, 2f, 1f, false, true)) }
        assertTrue(clock.advance(10, 1000, 2f, 1f, false, true))
        repeat(200) { assertFalse(clock.advance(16, 1000, 2f, 1f, true, true)) }
        assertFalse(clock.advance(16, 1000, 2f, 1f, false, true))
    }

    @Test fun speedEndpointsKeepExistingBounds() {
        assertEquals(10000L, ScrollTimer.delayForSpeed(0f))
        assertEquals(1000L, ScrollTimer.delayForSpeed(1f))
        assertEquals(1980L, ScrollTimer.delayForSpeed(0.5f))
    }
}
