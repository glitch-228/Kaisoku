package org.koitharu.kotatsu.tracker.domain

import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.MangaListQuickFilter
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

class UpdatesListQuickFilter @Inject constructor(
	private val favouritesRepository: FavouritesRepository,
	settings: AppSettings,
    private val memory: org.koitharu.kotatsu.list.domain.RememberedQuickFilters,
) : MangaListQuickFilter(settings) {

    fun useScreen(screen: String) = rememberScreen(memory, screen)

    override suspend fun getRestorableFilterOptions(tokens: Set<String>): List<ListFilterOption> = buildList {
        addAll(getAvailableFilterOptions())
        for (token in tokens.take(32)) {
            val id = token.takeIf { it.startsWith("category:") }?.substringAfter(':')?.substringBefore(':')?.toLongOrNull() ?: continue
            val category = runCatchingCancellable { favouritesRepository.getCategory(id) }.getOrNull()
                ?: continue
            val option = ListFilterOption.Favorite(category)
            if (org.koitharu.kotatsu.list.domain.QuickFilterKeys.key(option) == token) add(option)
        }
    }

	override suspend fun getAvailableFilterOptions(): List<ListFilterOption> =
		favouritesRepository.getMostUpdatedCategories(
			limit = 4,
		).map {
			ListFilterOption.Favorite(it)
		}
}
