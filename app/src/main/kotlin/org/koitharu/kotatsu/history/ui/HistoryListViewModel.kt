package org.koitharu.kotatsu.history.ui

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.prefs.observeAsStateFlow
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.calculateTimeAgo
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.flattenLatest
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.history.domain.HistoryListQuickFilter
import org.koitharu.kotatsu.history.domain.MarkAsReadUseCase
import org.koitharu.kotatsu.history.domain.model.MangaWithHistory
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.domain.QuickFilterListener
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.InfoModel
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.parsers.model.Manga
import java.time.Instant
import javax.inject.Inject
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import kotlinx.coroutines.flow.SharedFlow



@HiltViewModel
class HistoryListViewModel @Inject constructor(
	private val repository: HistoryRepository,
	private val settings: AppSettings,
	private val mangaListMapper: MangaListMapper,
	private val markAsReadUseCase: MarkAsReadUseCase,
	private val quickFilter: HistoryListQuickFilter,
	mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges), QuickFilterListener by quickFilter {

	private val sortOrder: StateFlow<ListSortOrder> = settings.observeAsStateFlow(
		scope = viewModelScope + Dispatchers.IO,
		key = AppSettings.KEY_HISTORY_ORDER,
		valueProducer = { historySortOrder },
	)

	override val listMode = settings.observeAsStateFlow(
		scope = viewModelScope + Dispatchers.Default,
		key = AppSettings.KEY_LIST_MODE_HISTORY,
		valueProducer = { historyListMode },
	)

	private val isGroupingEnabled = settings.observeAsFlow(
		key = AppSettings.KEY_HISTORY_GROUPING,
		valueProducer = { isHistoryGroupingEnabled },
	).combine(sortOrder) { g, s ->
		g && s.isGroupingSupported()
	}

    override val libraryMapper get() = mangaListMapper
	private var contentJob: Job? = null

	val isStatsEnabled = settings.observeAsStateFlow(
		scope = viewModelScope + Dispatchers.Default,
		key = AppSettings.KEY_STATS_ENABLED,
		valueProducer = { isStatsEnabled },
	)

	override val content = MutableStateFlow<List<ListModel>>(listOf(LoadingState))

	init {
		val history = observeHistoryFlow(
			sortOrder = sortOrder,
			filters = quickFilter.restoredOptions.combineWithSettings(),
			repository = repository,
		)
		val contentState = content
		contentJob = createHistoryContentFlow(
			history = history,
			isGroupingEnabled = isGroupingEnabled,
			listMode = observeListModeWithTriggers(),
			isIncognito = settings.observeAsFlow(AppSettings.KEY_INCOGNITO_MODE) { isIncognitoModeEnabled },
			sortOrder = sortOrder,
			quickFilter = quickFilter,
			mangaListMapper = mangaListMapper,
		).onEach { libraryRevision.value++; contentState.value = it }
			.launchIn(viewModelScope + Dispatchers.Default)
	}

	override fun onCleared() {
		contentJob?.cancel()
		contentJob = null
		super.onCleared()
	}

	override fun onRefresh() = Unit

	override fun onRetry() = Unit

	fun clearHistory(minDate: Instant?) {
		launchJob(Dispatchers.Default) {
			val stringRes = if (minDate == null) {
				repository.clear()
				R.string.history_cleared
			} else {
				repository.deleteAfter(minDate.toEpochMilli())
				R.string.removed_from_history
			}
			onActionDone.call(ReversibleAction(stringRes, null))
		}
	}

	fun removeNotFavorite() {
		launchJob(Dispatchers.Default) {
			repository.deleteNotFavorite()
			onActionDone.call(ReversibleAction(R.string.removed_from_history, null))
		}
	}

	fun removeFromHistory(ids: Set<Long>) {
		if (ids.isEmpty()) {
			return
		}
		launchJob(Dispatchers.Default) {
			val handle = repository.delete(ids)
			onActionDone.call(ReversibleAction(R.string.removed_from_history, handle))
		}
	}

	fun markAsRead(items: Set<Manga>) {
		launchLoadingJob(Dispatchers.Default) {
			markAsReadUseCase(items)
		}
	}


}

private fun observeHistoryFlow(
	sortOrder: Flow<ListSortOrder>,
	filters: Flow<Set<ListFilterOption>>,
	repository: HistoryRepository,
): Flow<List<MangaWithHistory>> = combine(
	sortOrder,
	filters,
) { order, filters ->
	repository.observeAllWithHistory(order, filters, Int.MAX_VALUE)
}.flattenLatest()

private fun createHistoryContentFlow(
	history: Flow<List<MangaWithHistory>>,
	isGroupingEnabled: Flow<Boolean>,
	listMode: Flow<ListMode>,
	isIncognito: Flow<Boolean>,
	sortOrder: Flow<ListSortOrder>,
	quickFilter: HistoryListQuickFilter,
	mangaListMapper: MangaListMapper,
): Flow<List<ListModel>> = org.koitharu.kotatsu.core.util.ext.combine(
	history,
	isGroupingEnabled,
	listMode,
	isIncognito,
	sortOrder,
	// Extra marker flow kept to satisfy the six-input combine's arity: it's never read for data,
	// but without it the type machinery lands on the five-flow swift overload.
	kotlinx.coroutines.flow.flowOf(Unit),
) { list, grouped, mode, incognito, order, _ ->
	// Filters are read at map time, not combined in: the history query above already re-runs on
	// every filter change, so adding them to the combine too would render the chips one frame
	// ahead of their results.
	mapHistoryContent(
		list = list,
		grouped = grouped,
		mode = mode,
		filters = quickFilter.appliedOptions.value,
		isIncognito = incognito,
		sortOrder = order,
		quickFilter = quickFilter,
		mangaListMapper = mangaListMapper,
	)
}.catch { e ->
	emit(listOf(e.toErrorState(canRetry = false)))
}

private suspend fun mapHistoryContent(
	list: List<MangaWithHistory>,
	grouped: Boolean,
	mode: ListMode,
	filters: Set<ListFilterOption>,
	isIncognito: Boolean,
	sortOrder: ListSortOrder,
	quickFilter: HistoryListQuickFilter,
	mangaListMapper: MangaListMapper,
): List<ListModel> {
	if (list.isEmpty()) {
		return if (filters.isEmpty()) {
			listOf(historyEmptyState(hasFilters = false))
		} else {
			listOfNotNull(quickFilter.filterItem(filters), historyEmptyState(hasFilters = true))
		}
	}
	val result = ArrayList<ListModel>((if (grouped) (list.size * 1.4).toInt() else list.size) + 2)
	quickFilter.filterItem(filters)?.let(result::add)
	if (isIncognito) {
		result += InfoModel(
			key = AppSettings.KEY_INCOGNITO_MODE,
			title = R.string.incognito_mode,
			text = R.string.incognito_mode_hint,
			icon = R.drawable.ic_incognito,
		)
	}
	val mangaModels = mangaListMapper.libraryModels(
		manga = list.mapTo(ArrayList(list.size)) { it.manga },
		mode = mode,
	)
	var prevHeader: ListHeader? = null
	var isEmpty = true
	for (index in list.indices) {
		val history = list[index].history
		isEmpty = false
		if (grouped) {
			val header = history.header(sortOrder)
			if (header != prevHeader) {
				if (header != null) {
					result += header
				}
				prevHeader = header
			}
		}
		result += mangaModels[index]
	}
	if (filters.isNotEmpty() && isEmpty) {
		result += historyEmptyState(hasFilters = true)
	}
	return result
}

private fun MangaHistory.header(order: ListSortOrder): ListHeader? = when (order) {
	ListSortOrder.LAST_READ,
	ListSortOrder.LONG_AGO_READ -> calculateTimeAgo(updatedAt)?.let {
		ListHeader(it)
	} ?: ListHeader(R.string.unknown)

	ListSortOrder.OLDEST,
	ListSortOrder.NEWEST -> calculateTimeAgo(createdAt)?.let {
		ListHeader(it)
	} ?: ListHeader(R.string.unknown)

	ListSortOrder.UNREAD,
	ListSortOrder.PROGRESS -> ListHeader(
		when {
			ReadingProgress.isCompleted(percent) -> R.string.status_completed
			percent in 0f..0.01f -> R.string.status_planned
			percent in 0f..1f -> R.string.status_reading
			else -> R.string.unknown
		},
	)

	ListSortOrder.ALPHABETIC,
	ListSortOrder.ALPHABETIC_REVERSE,
	ListSortOrder.RELEVANCE,
    ListSortOrder.MANUAL,
	ListSortOrder.NEW_CHAPTERS,
	ListSortOrder.NEW_CHAPTERS_REVERSE,
	ListSortOrder.UNREAD_CHAPTERS,
	ListSortOrder.UNREAD_CHAPTERS_REVERSE,
	ListSortOrder.UPDATED,
	ListSortOrder.UPDATED_REVERSE,
	ListSortOrder.TOTAL_CHAPTERS,
	ListSortOrder.TOTAL_CHAPTERS_REVERSE,
	ListSortOrder.RATING,
	ListSortOrder.RATING_REVERSE -> null
}

private fun historyEmptyState(hasFilters: Boolean) = if (hasFilters) {
	EmptyState(
		icon = R.drawable.ic_empty_history,
		textPrimary = R.string.nothing_found,
		textSecondary = R.string.text_empty_holder_secondary_filtered,
		actionStringRes = R.string.reset_filter,
	)
} else {
	EmptyState(
		icon = R.drawable.ic_empty_history,
		textPrimary = R.string.text_history_holder_primary,
		textSecondary = R.string.text_history_holder_secondary,
		actionStringRes = 0,
	)
}
