package org.koitharu.kotatsu.favourites.domain

import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.MangaListQuickFilter
import org.koitharu.kotatsu.parsers.model.ContentType

class FavoritesListQuickFilter @AssistedInject constructor(
	@Assisted private val categoryId: Long,
	private val settings: AppSettings,
	private val repository: FavouritesRepository,
	networkState: NetworkState,
    memory: org.koitharu.kotatsu.list.domain.RememberedQuickFilters,
) : MangaListQuickFilter(settings) {

	init {
		setFilterOption(ListFilterOption.Downloaded, !networkState.value)
        rememberScreen(memory, "favorites.$categoryId")
	}

	override suspend fun getAvailableFilterOptions(): List<ListFilterOption> = buildList {
		add(ListFilterOption.Macro.COMICS)
        add(ListFilterOption.Macro.NOVELS)
        add(ListFilterOption.Downloaded)
		add(ListFilterOption.NOT_DOWNLOADED)
		if (settings.isTrackerEnabled) {
			add(ListFilterOption.Macro.NEW_CHAPTERS)
		}
		add(ListFilterOption.Macro.COMPLETED)
		add(ListFilterOption.ContentType(ContentType.MANGA))
		add(ListFilterOption.ContentType(ContentType.MANHWA))
		add(ListFilterOption.ContentType(ContentType.MANHUA))
		repository.findPopularTagTitles(categoryId, 3).mapTo(this) {
			ListFilterOption.TagTitle(it)
		}
		repository.findPopularSources(categoryId, Int.MAX_VALUE).mapTo(this) {
			ListFilterOption.Source(it)
		}
	}

    suspend fun panelOptions(): List<ListFilterOption> =
        getAvailableFilterOptions() + org.koitharu.kotatsu.parsers.model.MangaState.entries.map { ListFilterOption.State(it) }

    override suspend fun getRestorableFilterOptions(tokens: Set<String>): List<ListFilterOption> =
        getAvailableFilterOptions() + repository.findPopularTagTitles(categoryId, 200).map { ListFilterOption.TagTitle(it) }

	@AssistedFactory
	interface Factory {

		fun create(categoryId: Long): FavoritesListQuickFilter
	}
}
