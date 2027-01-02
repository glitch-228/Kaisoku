package org.koitharu.kotatsu.core.ui.widgets

import org.junit.Assert.*
import org.junit.Test

class BottomNavSizingTest {
    @Test fun defaultsFollowTheThemeWithATwoLineBudget() {
        assertEquals(BottomNavSizing(), BottomNavSizing().normalized())
        assertEquals(80, BottomNavSizing().minimumHeightPx(80, 1f, true))
        assertEquals(48, BottomNavSizing().minimumHeightPx(80, 1f, false))
    }

    @Test fun corruptedOrExtremeDimensionsStayBounded() {
        assertEquals(BottomNavSizing(40, 20, 160, 24, 3), BottomNavSizing(
            Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE,
        ).normalized())
        assertEquals(BottomNavSizing(0, 0, 0, -1, 1), BottomNavSizing(
            Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE,
        ).normalized())
    }

    @Test fun restoredIntermediateLabelSizesUseTheNearestSupportedAppearance() {
        assertEquals(14, BottomNavSizing(labelSizeSp = 13).normalized().labelSizeSp)
        assertEquals(10, BottomNavSizing(labelSizeSp = 1).normalized().labelSizeSp)
        assertEquals(18, BottomNavSizing(labelSizeSp = 18).normalized().labelSizeSp)
    }

    @Test fun explicitMinimumCanBeCompactWithoutReducingTheTouchFloor() {
        assertEquals(64, BottomNavSizing(minHeightDp = 64).minimumHeightPx(80, 1f, true))
        assertEquals(56, BottomNavSizing(minHeightDp = 1).minimumHeightPx(80, 1f, true))
        assertEquals(160, BottomNavSizing(minHeightDp = Int.MAX_VALUE).minimumHeightPx(80, 1f, true))
        assertEquals(48, BottomNavSizing().minimumHeightPx(0, 1f, true))
    }

    @Test fun densityScalesTheMinimumAndTheTouchFloorEqually() {
        assertEquals(132, BottomNavSizing().minimumHeightPx(0, 2.75f, false))
        assertEquals(176, BottomNavSizing(minHeightDp = 64).minimumHeightPx(220, 2.75f, true))
    }
}
