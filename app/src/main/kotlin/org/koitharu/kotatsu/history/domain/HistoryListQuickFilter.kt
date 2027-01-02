package org.koitharu.kotatsu.history.domain

import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.MangaListQuickFilter
import javax.inject.Inject

class HistoryListQuickFilter @Inject constructor(
	private val settings: AppSettings,
	private val repository: HistoryRepository,
	networkState: NetworkState,
    memory: org.koitharu.kotatsu.list.domain.RememberedQuickFilters,
) : MangaListQuickFilter(settings) {

	init {
		setFilterOption(ListFilterOption.Downloaded, !networkState.value)
        rememberScreen(memory, "history")
	}

	override suspend fun getAvailableFilterOptions(): List<ListFilterOption> = buildList {
		add(ListFilterOption.Macro.COMICS)
        add(ListFilterOption.Macro.NOVELS)
        add(ListFilterOption.Downloaded)
		if (settings.isTrackerEnabled) {
			add(ListFilterOption.Macro.NEW_CHAPTERS)
		}
		add(ListFilterOption.Macro.UNREAD)
		add(ListFilterOption.Macro.COMPLETED)
		add(ListFilterOption.Macro.READING)
		add(ListFilterOption.Macro.FAVORITE)
		add(ListFilterOption.NOT_FAVORITE)
		if (!settings.isNsfwContentDisabled) {
			add(ListFilterOption.Macro.NSFW)
		}
		repository.getPopularTags(3).mapTo(this) {
			ListFilterOption.Tag(it)
		}
		repository.getPopularSources(Int.MAX_VALUE).mapTo(this) {
			ListFilterOption.Source(it)
		}
	}

    override suspend fun getRestorableFilterOptions(tokens: Set<String>): List<ListFilterOption> =
        getAvailableFilterOptions() + repository.getPopularTags(200).map { ListFilterOption.Tag(it) }
}
