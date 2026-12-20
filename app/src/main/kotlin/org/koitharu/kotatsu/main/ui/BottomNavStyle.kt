package org.koitharu.kotatsu.main.ui

/**
 * Presentation of the main bottom navigation bar: either anchored to the bottom edge across the full
 * width, or a detached rounded pill with margins around it.
 */
data class BottomNavStyle(
	val isFloating: Boolean,
	val cornerRadiusDp: Int,
)

internal data class BottomNavSpace(val containerMargin: Int = 0, val listInset: Int = 0)

internal fun bottomNavSpace(
	pinned: Boolean,
	shown: Boolean,
	floating: Boolean,
	height: Int,
	bottomMargin: Int,
): BottomNavSpace = when {
	!pinned || !shown -> BottomNavSpace()
	// The pill's margin already includes the system navigation inset.
	floating -> BottomNavSpace(listInset = height + bottomMargin)
	else -> BottomNavSpace(containerMargin = height + bottomMargin)
}
