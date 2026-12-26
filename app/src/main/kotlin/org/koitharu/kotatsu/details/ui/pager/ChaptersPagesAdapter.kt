package org.koitharu.kotatsu.details.ui.pager

import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.details.ui.pager.bookmarks.BookmarksFragment
import org.koitharu.kotatsu.details.ui.pager.chapters.ChaptersFragment
import org.koitharu.kotatsu.details.ui.pager.pages.PagesFragment

class ChaptersPagesAdapter(
	fragment: Fragment,
	initialTabs: List<Int>,
) : FragmentStateAdapter(fragment), TabLayoutMediator.TabConfigurationStrategy {

	var tabs = initialTabs
		set(value) {
			if (field == value) return
			field = value
			notifyDataSetChanged()
		}

	override fun getItemId(position: Int): Long = tabs.getOrNull(position)?.toLong() ?: -1L
	override fun containsItem(itemId: Long): Boolean = tabs.any { it.toLong() == itemId }
	override fun getItemCount(): Int = tabs.size

	override fun createFragment(position: Int): Fragment = when (tabs[position]) {
		ChaptersPagesSheet.TAB_CHAPTERS -> ChaptersFragment()
		ChaptersPagesSheet.TAB_PAGES -> PagesFragment()
		ChaptersPagesSheet.TAB_BOOKMARKS -> BookmarksFragment()
		else -> error("Invalid tab")
	}

	override fun onConfigureTab(tab: TabLayout.Tab, position: Int) {
		when (tabs[position]) {
			ChaptersPagesSheet.TAB_CHAPTERS -> tab.setIcon(R.drawable.ic_list).setContentDescription(R.string.chapters)
			ChaptersPagesSheet.TAB_PAGES -> tab.setIcon(R.drawable.ic_grid).setContentDescription(R.string.pages)
			ChaptersPagesSheet.TAB_BOOKMARKS -> tab.setIcon(R.drawable.ic_bookmark).setContentDescription(R.string.bookmarks)
		}
	}
}

internal fun detailsTabs(pages: Boolean, bookmarks: Boolean) = buildList {
	add(ChaptersPagesSheet.TAB_CHAPTERS)
	if (pages) add(ChaptersPagesSheet.TAB_PAGES)
	if (bookmarks) add(ChaptersPagesSheet.TAB_BOOKMARKS)
}
