package org.koitharu.kotatsu.favourites.ui.list

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.flattenLatest
import org.koitharu.kotatsu.favourites.domain.FavoritesListQuickFilter
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListFragment.Companion.NO_ID
import org.koitharu.kotatsu.history.domain.MarkAsReadUseCase
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.domain.QuickFilterListener
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.tracker.domain.CheckNewChaptersUseCase
import javax.inject.Inject
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import kotlinx.coroutines.flow.SharedFlow


private const val CONTENT_STOP_TIMEOUT_MS = 5000L

@HiltViewModel
class FavouritesListViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val repository: FavouritesRepository,
	private val mangaListMapper: MangaListMapper,
	private val markAsReadUseCase: MarkAsReadUseCase,
	quickFilterFactory: FavoritesListQuickFilter.Factory,
	settings: AppSettings,
	mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
	private val checkNewChaptersUseCase: CheckNewChaptersUseCase,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges), QuickFilterListener {

	val categoryId: Long = savedStateHandle[AppRouter.KEY_ID] ?: NO_ID
    val arrangement = org.koitharu.kotatsu.core.util.ext.MutableEventFlow<List<Manga>>()
	private val quickFilter = quickFilterFactory.create(categoryId)
	private val refreshTrigger = MutableStateFlow(Any())
    override val libraryMapper get() = mangaListMapper
    override val omitFavoriteBadge get() = true

	override val listMode = settings.observeAsFlow(AppSettings.KEY_LIST_MODE_FAVORITES) { favoritesListMode }
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, settings.favoritesListMode)

	val sortOrder: StateFlow<ListSortOrder?> = if (categoryId == NO_ID) {
		settings.observeAsFlow(AppSettings.KEY_FAVORITES_ORDER) {
			allFavoritesSortOrder
		}
	} else {
		repository.observeOrder(categoryId).withErrorHandling()
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	override val content = combine(
		observeFavorites(),
		observeListModeWithTriggers(),
		refreshTrigger,
	) { list, mode, _ ->
		// Filters are read at map time rather than combined in: observeFavorites() already re-queries on
		// every filter change, so a second input on the same flow would render the chips one frame ahead
		// of their results.
		list.mapList(mode, quickFilter.appliedOptions.value).also { libraryRevision.value++ }
	}.distinctUntilChanged().catch {
		emit(listOf(it.toErrorState(canRetry = false)))
	}.stateIn(
		viewModelScope + Dispatchers.Default,
		SharingStarted.WhileSubscribed(CONTENT_STOP_TIMEOUT_MS),
		listOf(LoadingState),
	)

	override fun onRefresh() {
		launchLoadingJob(Dispatchers.Default) {
			val list = repository.run {
				if (categoryId == NO_ID) getAllManga() else getManga(categoryId)
			}
			checkNewChaptersUseCase(list)
			refreshTrigger.value = Any()
		}
	}

	override fun onRetry() = Unit

	override fun setFilterOption(option: ListFilterOption, isApplied: Boolean) =
		quickFilter.setFilterOption(option, isApplied)

	override fun toggleFilterOption(option: ListFilterOption) = quickFilter.toggleFilterOption(option)

	override fun clearFilter() = quickFilter.clearFilter()

    suspend fun filterPanelOptions() = quickFilter.panelOptions()
    fun selectedFilters(): Set<ListFilterOption> = quickFilter.appliedOptions.value
    fun applyFilters(options: Collection<ListFilterOption>) {
        quickFilter.replaceOptions(options)
    }

	fun markAsRead(items: Set<Manga>) {
		launchLoadingJob(Dispatchers.Default) {
			markAsReadUseCase(items)
			onRefresh()
		}
	}

	fun removeFromFavourites(ids: Set<Long>) {
		if (ids.isEmpty()) {
			return
		}
		launchJob(Dispatchers.Default) {
			val handle = if (categoryId == NO_ID) {
				repository.removeFromFavourites(ids)
			} else {
				repository.removeFromCategory(categoryId, ids)
			}
			onActionDone.call(ReversibleAction(R.string.removed_from_favourites, handle))
		}
	}

	fun setSortOrder(order: ListSortOrder) {
		if (categoryId == NO_ID) {
            settingsForFavorites.allFavoritesSortOrder = order
            return
		}
		launchJob {
			repository.setCategoryOrder(categoryId, order)
		}
	}

    private val settingsForFavorites = settings
    private val dataRepository = mangaDataRepository
    private var previousPick: Long? = null

    suspend fun pickRandom(): Manga? {
        val filters = quickFilter.restoredOptions.combineWithSettings().first()
        val id = repository.randomId(categoryId, filters, previousPick) ?: return null
        val manga = dataRepository.findMangaById(id, withChapters = false) ?: return null
        if (!settingsForFavorites.sourceContentPolicy.allows(manga) ||
            filters != quickFilter.restoredOptions.combineWithSettings().first()) return null
        previousPick = id
        return manga
    }


    fun arrangeFavorites() = launchJob(Dispatchers.Default) {
        val filters = if (settingsForFavorites.isNsfwContentDisabled) setOf(ListFilterOption.SFW) else emptySet()
        arrangement.call(repository.observeAll(categoryId, ListSortOrder.MANUAL, filters, Int.MAX_VALUE).first())
    }

    fun saveArrangement(ids: List<Long>) = launchJob(Dispatchers.Default) {
        repository.reorderFavorites(categoryId, ids)
        if (categoryId == NO_ID) settingsForFavorites.allFavoritesSortOrder = ListSortOrder.MANUAL
        else repository.setCategoryOrder(categoryId, ListSortOrder.MANUAL)
    }

	private suspend fun List<Manga>.mapList(mode: ListMode, filters: Set<ListFilterOption>): List<ListModel> {
		if (isEmpty()) {
			return if (filters.isEmpty()) {
				listOf(getEmptyState(hasFilters = false))
			} else {
				listOfNotNull(quickFilter.filterItem(filters), getEmptyState(hasFilters = true))
			}
		}
		val result = ArrayList<ListModel>(size + 1)
		quickFilter.filterItem(filters)?.let(result::add)
		result.addAll(mangaListMapper.libraryModels(this, mode, MangaListMapper.NO_FAVORITE))
		return result
	}

	private fun observeFavorites() = combine(
        sortOrder.filterNotNull(), quickFilter.restoredOptions.combineWithSettings(),
    ) { order, filters ->
        if (categoryId == NO_ID) repository.observeAll(order, filters, Int.MAX_VALUE)
        else repository.observeAll(categoryId, order, filters, Int.MAX_VALUE)
    }.flattenLatest()

	private fun getEmptyState(hasFilters: Boolean) = if (hasFilters) {
		EmptyState(
			icon = R.drawable.ic_empty_favourites,
			textPrimary = R.string.nothing_found,
			textSecondary = R.string.text_empty_holder_secondary_filtered,
			actionStringRes = R.string.reset_filter,
		)
	} else {
		EmptyState(
			icon = R.drawable.ic_empty_favourites,
			textPrimary = R.string.text_empty_holder_primary,
			textSecondary = if (categoryId == NO_ID) {
				R.string.you_have_not_favourites_yet
			} else {
				R.string.favourites_category_empty
			},
			actionStringRes = 0,
		)
	}
}
