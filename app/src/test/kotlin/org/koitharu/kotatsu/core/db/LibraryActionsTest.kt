package org.koitharu.kotatsu.core.db

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.list.domain.libraryWindow
import org.koitharu.kotatsu.stats.domain.milestone
import org.koitharu.kotatsu.local.data.budgetBytes
import org.koitharu.kotatsu.local.data.cleanupDue

class LibraryActionsTest {
    @Test fun milestoneThresholds() {
        assertEquals(0L, 99L.milestone(100).reached)
        assertEquals(100L, 100L.milestone(100).reached)
        assertEquals(500L, 450L.milestone(100).next)
        assertEquals(10000L, 9999L.milestone(1).next)
    }

    @Test fun exclusionsAndBounds() {
        assertEquals(listOf(LibraryTerm("night", false), LibraryTerm("action", true)),
            libraryTerms(" night   -action "))
        assertEquals(8, libraryTerms("a b c d e f g h i").size)
    }

    @Test fun automaticBudgetAndCleanup() {
        assertNull(budgetBytes("0", 25))
        assertNull(budgetBytes("-100", 25))
        assertEquals(512L * 1024 * 1024, listOf(60, 25, 15).sumOf { budgetBytes("512", it)!! } + 1)
        assertFalse(cleanupDue(0, 1, Long.MAX_VALUE))
        assertFalse(cleanupDue(7, 0, Long.MAX_VALUE))
        assertTrue(cleanupDue(7, 100, 604800100))
    }

    @Test fun boundedLibraryRefreshes() {
        assertTrue(libraryWindow(-1, -1, 200).isEmpty())
        assertEquals(0..10, libraryWindow(1, 8, 11))
        for (start in 0 until 100000 step 17) {
            val window = libraryWindow(start, start + 24, 100000)
            assertTrue(start in window)
            assertTrue(minOf(99999, start + 24) in window)
            assertTrue(window.last - window.first < 192)
        }
    }
}
