package org.koitharu.kotatsu.download.ui.dialog

import org.junit.Assert.*
import org.junit.Test

class ChapterDownloadCountsTest {
    @Test fun smallLists() {
        assertTrue(chapterDownloadCounts(0).none())
        assertEquals(listOf(1, 5, 10, 11), chapterDownloadCounts(11).toList())
    }

    @Test fun largeListsHaveGroupingSafeIdsAndBoundedChoices() {
        val choices = chapterDownloadCounts(Int.MAX_VALUE).take(300).toList()
        assertTrue(1_000 in choices)
        assertTrue(choices.size < 300)
        assertTrue(choices.zipWithNext().all { (a, b) -> b > a })
        assertEquals(Int.MAX_VALUE, choices.last())
        assertEquals(listOf(1), chapterDownloadCounts(1).toList())
    }
}
