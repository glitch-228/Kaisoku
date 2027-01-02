package org.koitharu.kotatsu.tracker.ui.feed

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.prefs.observeAsStateFlow
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.model.DateTimeAgo
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.calculateTimeAgo
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.domain.QuickFilterListener
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.tracker.domain.TrackingRepository
import org.koitharu.kotatsu.tracker.domain.UpdatesListQuickFilter
import org.koitharu.kotatsu.tracker.domain.model.TrackingLogItem
import org.koitharu.kotatsu.tracker.ui.feed.model.FeedItem
import org.koitharu.kotatsu.tracker.ui.feed.model.UpdatedMangaHeader
import org.koitharu.kotatsu.tracker.work.TrackWorker
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

private const val PAGE_SIZE = 20
private const val AUTO_UPDATE_DEBOUNCE_MS = 15 * 60 * 1000L

@HiltViewModel
class FeedViewModel @Inject constructor(
    private val settings: AppSettings,
    private val repository: TrackingRepository,
    private val scheduler: TrackWorker.Scheduler,
    private val mangaListMapper: MangaListMapper,
    quickFilter: UpdatesListQuickFilter,
) : BaseViewModel(), QuickFilterListener by quickFilter {

    private val quickFilter = quickFilter.apply { useScreen("feed") }

    private val limit = MutableStateFlow(PAGE_SIZE)
    private val isReady = AtomicBoolean(false)
    private val lastAutoUpdateTime = AtomicLong(0L)

    val isRunning = scheduler.observeIsRunning()
        .stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Lazily, false)

    val isHeaderEnabled = settings.observeAsStateFlow(
        scope = viewModelScope + Dispatchers.Default,
        key = AppSettings.KEY_FEED_HEADER,
        valueProducer = { isFeedHeaderVisible },
    )

    val onActionDone = MutableEventFlow<ReversibleAction>()

    @Suppress("USELESS_CAST")
    val content = combine(
        observeHeader(),
        combine(
            limit,
            quickFilter.restoredOptions.combineWithSettings(),
            settings.observeAsFlow(AppSettings.KEY_FEED_UNREAD_ONLY) { isFeedUnreadOnly },
        ) { count, filters, unreadOnly -> Triple(count, filters, unreadOnly) }
            .flatMapLatest { repository.observeTrackingLog(it.first, it.second, it.third) },
    ) { header, list ->
        // Read at map time rather than combined in: the query above already re-runs on every filter
        // change, so a second input would render the chips one frame ahead of their results.
        val filters = quickFilter.appliedOptions.value
        val result = ArrayList<ListModel>((list.size * 1.4).toInt().coerceAtLeast(3))
        quickFilter.filterItem(filters)?.let(result::add)
        if (header != null) {
            result += header
        }
        if (list.isEmpty()) {
            result += EmptyState(
                icon = R.drawable.ic_empty_feed,
                textPrimary = R.string.text_empty_holder_primary,
                textSecondary = R.string.text_feed_holder,
                actionStringRes = 0,
            )
        } else {
            isReady.set(true)
            list.mapListTo(result)
        }
        result as List<ListModel>
    }.catch { e ->
        emit(listOf(e.toErrorState(canRetry = false)))
    }.stateIn(
        viewModelScope + Dispatchers.Default,
        SharingStarted.WhileSubscribed(CONTENT_STOP_TIMEOUT_MS),
        listOf(LoadingState),
    )

    init {
        quickFilter.isStateFilterEnabled = false
        launchJob(Dispatchers.Default) {
            repository.gc()
        }
    }

    fun clearFeed(clearCounters: Boolean) {
        launchLoadingJob(Dispatchers.Default) {
            repository.clearLogs()
            if (clearCounters) {
                repository.clearCounters()
            }
            onActionDone.call(ReversibleAction(R.string.updates_feed_cleared, null))
        }
    }

    fun requestMoreItems() {
        if (isReady.compareAndSet(true, false)) {
            limit.value += PAGE_SIZE
        }
    }

    fun update() {
        lastAutoUpdateTime.set(System.currentTimeMillis())
        scheduler.startNow()
    }

    /** Refresh the feed when it comes to the foreground, while avoiding repeated network checks. */
    fun updateIfNeeded() {
        if (!settings.isFeedRefreshOnOpenEnabled) return
        val now = System.currentTimeMillis()
        val last = lastAutoUpdateTime.get()
        if (now - last >= AUTO_UPDATE_DEBOUNCE_MS) {
            update()
        }
    }

    fun setHeaderEnabled(value: Boolean) {
        settings.isFeedHeaderVisible = value
    }

    fun onItemClick(item: FeedItem) {
        launchJob(Dispatchers.Default, CoroutineStart.ATOMIC) {
            repository.markAsRead(item.id)
        }
    }

    fun removeItem(item: FeedItem) {
        launchJob(Dispatchers.Default) {
            val removed = repository.removeLog(item.id) ?: return@launchJob
            onActionDone.call(
                ReversibleAction(R.string.update_removed) {
                    repository.restoreLog(removed)
                },
            )
        }
    }

    private suspend fun List<TrackingLogItem>.mapListTo(destination: MutableList<ListModel>) {
        val feedItems = mangaListMapper.toFeedItemList(this)
        var prevDate: DateTimeAgo? = null
        for (index in indices) {
            val item = this[index]
            val date = calculateTimeAgo(item.createdAt)
            if (prevDate != date) {
                destination += if (date != null) {
                    ListHeader(date)
                } else {
                    ListHeader(R.string.unknown)
                }
            }
            prevDate = date
            destination += feedItems[index]
        }
    }

    private fun observeHeader() = isHeaderEnabled.flatMapLatest { hasHeader ->
        if (hasHeader) {
            combine(
                quickFilter.restoredOptions.combineWithSettings(),
                settings.observeAsFlow(AppSettings.KEY_FEED_UNREAD_ONLY) { isFeedUnreadOnly },
            ) { filters, unreadOnly -> filters to unreadOnly }.flatMapLatest {
                repository.observeUpdatedManga(10, it.first, it.second)
            }.map { mangaList ->
                if (mangaList.isEmpty()) {
                    null
                } else {
                    val listModels = mangaListMapper.toListModelList(
                        manga = mangaList.mapTo(ArrayList(mangaList.size)) { it.manga },
                        mode = ListMode.GRID,
                    )
                    UpdatedMangaHeader(
                        listModels,
                    )
                }
            }
        } else {
            flowOf(null)
        }
    }

    private fun Flow<Set<ListFilterOption>>.combineWithSettings(): Flow<Set<ListFilterOption>> = combine(
        settings.observeAsFlow(AppSettings.KEY_DISABLE_NSFW) { isNsfwContentDisabled },
    ) { filters, skipNsfw ->
        if (skipNsfw) {
            filters + ListFilterOption.SFW
        } else {
            filters
        }
    }

    private companion object {
        private const val CONTENT_STOP_TIMEOUT_MS = 5000L
    }
}
