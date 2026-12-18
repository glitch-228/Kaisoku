package org.koitharu.kotatsu.stats.domain

import org.junit.Assert.*
import org.junit.Test
import java.util.TimeZone

class ReadingRecapTest {
    @Test
    fun `year boundary clips duration without double crediting pages`() {
        val first = RecapAccumulator(2025, TimeZone.getTimeZone("Europe/Moscow"))
        val second = RecapAccumulator(2026, TimeZone.getTimeZone("Europe/Moscow"))
        val newYear = second.boundaries.first()
        first.add(1, "Book", newYear - 1_000, 2_000, 5)
        second.add(1, "Book", newYear - 1_000, 2_000, 5)
        assertEquals(1_000, first.finish().duration)
        assertEquals(1_000, second.finish().duration)
        assertEquals(5, first.finish().pages)
        assertEquals(0, second.finish().pages)
        assertEquals(1_000, first.finish().monthlyDuration.last())
        assertEquals(1_000, second.finish().monthlyDuration.first())
    }

    @Test
    fun `aggregate retains title identities and excludes out of year sessions`() {
        val stats = RecapAccumulator(2026, TimeZone.getTimeZone("UTC"))
        stats.add(1, "Same title", stats.boundaries[2], 8_000, 4)
        stats.add(2, "Same title", stats.boundaries[3], 12_000, 9)
        stats.add(1, "Same title", stats.boundaries[4], 5_000, 3)
        stats.add(3, "Future", stats.boundaries.last(), 5_000, 10)
        val result = stats.finish()
        assertEquals(2, result.titles)
        assertEquals(16, result.pages)
        assertEquals(25_000, result.duration)
        assertEquals(listOf(1L, 2L), result.topTitles.map { it.id })
        assertEquals(result.duration, result.monthlyDuration.sum())
    }

    @Test
    fun `empty and invalid sessions do not invent credit`() {
        val stats = RecapAccumulator(2026)
        stats.add(1, "Invalid", stats.boundaries.first(), -1, 9)
        assertEquals(0, stats.finish().titles)
        assertEquals(0, stats.finish().duration)
    }
}
