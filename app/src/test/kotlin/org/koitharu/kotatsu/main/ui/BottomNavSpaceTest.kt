package org.koitharu.kotatsu.main.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BottomNavSpaceTest {

	@Test
	fun pinnedPillKeepsFullViewportAndReservesSpaceAtListEnd() {
		val space = bottomNavSpace(pinned = true, shown = true, floating = true, height = 80, bottomMargin = 36)
		assertEquals(0, space.containerMargin)
		assertEquals(116, space.listInset)
	}

	@Test
	fun anchoredBarStillResizesContainer() {
		val space = bottomNavSpace(pinned = true, shown = true, floating = false, height = 104, bottomMargin = 0)
		assertEquals(104, space.containerMargin)
		assertEquals(0, space.listInset)
	}

	@Test
	fun hidingOrUnpinningClearsReservedSpace() {
		for (floating in listOf(true, false)) {
			assertEquals(BottomNavSpace(), bottomNavSpace(false, true, floating, 80, 36))
			assertEquals(BottomNavSpace(), bottomNavSpace(true, false, floating, 80, 36))
		}
	}
}
