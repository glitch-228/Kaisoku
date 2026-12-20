package org.koitharu.kotatsu.main.ui.owners

import androidx.fragment.app.Fragment
import org.koitharu.kotatsu.core.ui.widgets.SlidingBottomNavigationView

interface BottomNavOwner {

	val bottomNav: SlidingBottomNavigationView?
	val floatingNavInset: Int
}

internal fun Fragment.listBottomInset(systemBottom: Int): Int =
	maxOf(systemBottom, (activity as? BottomNavOwner)?.floatingNavInset ?: 0)
