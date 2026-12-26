package org.koitharu.kotatsu.details.ui.pager

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.details.ui.pager.pages.shouldPrefetchPages

class DetailsNavigationTest {
    @Test fun tabIdsRemainStableWhenBothOptionalTabsChange() {
        assertEquals(listOf(0, 1, 2), detailsTabs(true, true))
        assertEquals(listOf(0, 1), detailsTabs(true, false))
        assertEquals(listOf(0, 2), detailsTabs(false, true))
        assertEquals(listOf(0), detailsTabs(false, false))
    }

    @Test fun thumbnailUpdatesDoNotContinueASwipe() {
        assertTrue(shouldPrefetchPages(0, initial = true, scrollable = true))
        assertTrue(shouldPrefetchPages(-10, initial = false, scrollable = true))
        assertFalse(shouldPrefetchPages(0, initial = false, scrollable = true))
        assertTrue(shouldPrefetchPages(0, initial = false, scrollable = false))
        assertTrue(shouldPrefetchPages(10, initial = false, scrollable = true))
    }
}
