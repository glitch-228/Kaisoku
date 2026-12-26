package org.koitharu.kotatsu.details.ui

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import androidx.core.net.toUri
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.local.data.isSupportedArchive
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import org.koitharu.kotatsu.suggestions.local.shareRecommendations
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.bookmarks.domain.BookmarksRepository
import org.koitharu.kotatsu.core.model.getPreferredBranch
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.nav.MangaIntent
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MetadataRefreshSettings
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.hasChapterText
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.TriStateOption
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.computeSize
import org.koitharu.kotatsu.core.util.ext.onEachWhile
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.domain.BranchComparator
import org.koitharu.kotatsu.details.domain.DetailsInteractor
import org.koitharu.kotatsu.details.domain.DetailsLoadUseCase
import org.koitharu.kotatsu.details.domain.ProgressUpdateUseCase
import org.koitharu.kotatsu.details.domain.ReadingTimeUseCase
import org.koitharu.kotatsu.details.domain.RelatedMangaUseCase
import org.koitharu.kotatsu.details.ui.model.HistoryInfo
import org.koitharu.kotatsu.details.ui.model.MangaBranch
import org.koitharu.kotatsu.details.ui.pager.ChaptersPagesViewModel
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.DeleteLocalMangaUseCase
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.findById
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingInfo
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.stats.data.StatsRepository
import javax.inject.Inject

@HiltViewModel
class DetailsViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val historyRepository: HistoryRepository,
    bookmarksRepository: BookmarksRepository,
    settings: AppSettings,
    private val scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
    @LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
    downloadScheduler: DownloadWorker.Scheduler,
    interactor: DetailsInteractor,
    savedStateHandle: SavedStateHandle,
    deleteLocalMangaUseCase: DeleteLocalMangaUseCase,
    private val relatedMangaUseCase: RelatedMangaUseCase,
    private val mangaListMapper: MangaListMapper,
    private val detailsLoadUseCase: DetailsLoadUseCase,
    private val progressUpdateUseCase: ProgressUpdateUseCase,
    private val readingTimeUseCase: ReadingTimeUseCase,
    statsRepository: StatsRepository,
    private val metadataRefreshSettings: MetadataRefreshSettings,
    private val mangaDataRepository: MangaDataRepository,
    synopsisTranslationRepository: org.koitharu.kotatsu.details.translation.SynopsisTranslationRepository,
    private val readerRepositoryFactory: org.koitharu.kotatsu.core.parser.MangaRepository.Factory,
) : ChaptersPagesViewModel(
    appContext = context,
    settings = settings,
    interactor = interactor,
    bookmarksRepository = bookmarksRepository,
    historyRepository = historyRepository,
    downloadScheduler = downloadScheduler,
    deleteLocalMangaUseCase = deleteLocalMangaUseCase,
    localStorageChanges = localStorageChanges,
) {

    internal val inlineSynopsis = org.koitharu.kotatsu.details.translation.InlineSynopsisTranslation(
        synopsisTranslationRepository.service, viewModelScope,
    ) { org.koitharu.kotatsu.reader.translate.TextTranslationConfig.capture(settings) }

    override fun onCleared() {
        inlineSynopsis.close()
        super.onCleared()
    }

    private val intent = MangaIntent(savedStateHandle)
    private val archiveSessionRetired = AtomicBoolean(false)
    private val archiveDisplayLock = Any()
    private var loadingJob: Job
    private val detailsLoadFinished = MutableStateFlow(false)
    val mangaId = intent.mangaId

    val isSavedMetadataOnly = metadataRefreshSettings.observeSavedMetadataOnly(mangaId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, metadataRefreshSettings.isSavedMetadataOnly(mangaId))

    init {
        mangaDetails.value = intent.manga?.let {
            MangaDetails(org.koitharu.kotatsu.core.archive.ArchivePrivacy.publicReference(it))
        }
    }

    internal val localArchiveFile: File?
        get() {
            val local = mangaDetails.value?.local?.file
            if (local != null) return local.takeIf { isSupportedArchive(it.name) }
            val uri = intent.manga?.takeIf { it.source == LocalMangaSource }?.url?.toUri() ?: intent.uri
            return uri?.takeIf { it.scheme == "file" }?.path?.let(::File)?.takeIf { isSupportedArchive(it.name) }
        }

    internal fun retireArchiveSession() {
        inlineSynopsis.close()
        synchronized(archiveDisplayLock) {
            archiveSessionRetired.set(true)
            mangaDetails.value = null
        }
        loadingJob.cancel()
        viewModelScope.cancel()
        remoteManga.value = null
        readingState.value = null
        selectedBranch.value = null
    }

    val history = historyRepository.observeOne(mangaId)
        .onEach { h ->
            readingState.value = h?.let(::ReaderState)
        }.withErrorHandling()
        .stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

    val favouriteCategories = interactor.observeFavourite(mangaId)
        .withErrorHandling()
        .stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptySet())

    val favoriteDate = interactor.observeFavoriteDate(mangaId)
        .withErrorHandling()
        .stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

    val isStatsAvailable = statsRepository.observeHasStats(mangaId)
        .withErrorHandling()
        .stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, false)

    val remoteManga = MutableStateFlow<Manga?>(null)

    val historyInfo: StateFlow<HistoryInfo> = combine(
        mangaDetails,
        selectedBranch,
        history,
        interactor.observeIncognitoMode(manga),
        exactChapterReads,
    ) { m, b, h, im, exact ->
        val info = HistoryInfo(m, b, h, im == TriStateOption.ENABLED, null, exact)
        val estimateHistory = if (h != null && info.completionPercent != null) h.copy(percent = info.percent) else h
        val estimatedTime = readingTimeUseCase.invoke(m, b, estimateHistory)
        info.copy(estimatedTime = estimatedTime)
    }.withErrorHandling()
        .stateIn(
            scope = viewModelScope + Dispatchers.Default,
            started = SharingStarted.Eagerly,
            initialValue = HistoryInfo(null, null, null, false, null),
        )

    val localSize = mangaDetails
        .map { it?.local }
        .distinctUntilChanged()
        .combine(localStorageChanges.onStart { emit(null) }) { x, _ -> x }
        .map { local ->
            if (local != null) {
                runCatchingCancellable {
                    local.file.computeSize()
                }.getOrDefault(0L)
            } else {
                0L
            }
        }.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(5000), 0L)

    val isScrobblingAvailable: Boolean
        get() = scrobblers.any { it.isEnabled }

    val scrobblingInfo: StateFlow<List<ScrobblingInfo>> = interactor.observeScrobblingInfo(mangaId)
        .withErrorHandling()
        .stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

    private val relatedRequest = combine(
        mangaDetails,
        detailsLoadFinished,
        settings.observe(AppSettings.KEY_RELATED_MANGA, AppSettings.KEY_DISABLE_NSFW).onStart { emit(null) },
    ) { details, finished, _ ->
        relatedMangaRequest(details, finished, settings.isRelatedMangaEnabled, settings.isNsfwContentDisabled)
    }.distinctUntilChanged { old, new -> old?.key == new?.key }

    private val recommendationState = relatedRequest.flatMapLatest { request ->
        if (request == null) kotlinx.coroutines.flow.flowOf(org.koitharu.kotatsu.suggestions.local.RecommendationSnapshot())
        else relatedMangaUseCase.observe(request.manga)
    }.shareRecommendations(viewModelScope + Dispatchers.Default, org.koitharu.kotatsu.suggestions.local.RecommendationSnapshot())

    val recommendationError = recommendationState.mapLatest { it.error }

    val relatedManga: StateFlow<List<MangaListModel>> = recommendationState.mapLatest { snapshot ->
        if (settings.useLegacySuggestions) mangaListMapper.toListModelList(snapshot.results.map { it.manga }, ListMode.GRID)
        else mangaListMapper.toRecommendationModels(snapshot.results, ListMode.GRID)
    }.shareRecommendations(viewModelScope + Dispatchers.Default, emptyList())

    val tags = manga.mapLatest {
        mangaListMapper.mapTags(it?.tags.orEmpty())
    }.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

    val branches: StateFlow<List<MangaBranch>> = combine(
        mangaDetails,
        selectedBranch,
        history,
    ) { m, b, h ->
        val c = m?.chapters
        if (c.isNullOrEmpty()) {
            return@combine emptyList()
        }
        val currentBranch = h?.let { m.allChapters.findById(it.chapterId) }?.branch
        c.map { x ->
            MangaBranch(
                name = x.key,
                count = x.value.size,
                isSelected = x.key == b,
                isCurrent = h != null && x.key == currentBranch,
            )
        }.sortedWith(BranchComparator())
    }.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

    suspend fun canRecoverReadingChapter(manga: Manga): Boolean {
        val history = historyRepository.getOne(manga) ?: return true
        return manga.chapters.orEmpty().any { it.id == history.chapterId }
    }

    fun supportsCombinedGenreSearch(): Boolean = getMangaOrNull()?.let { title ->
        title.tags.size > 1 && readerRepositoryFactory.create(title.source).filterCapabilities.isMultipleTagsSupported
    } == true

    suspend fun smartResumeTarget(): Pair<Manga, ReaderState>? {
        if (!settings.isSmartResumeEnabled || historyInfo.value.isIncognitoMode) return null
        val seed = getMangaOrNull() ?: return null
        val previous = history.value ?: return null
        val branch = selectedBranchValue
        if (seed.isLocal || readerRepositoryFactory.isMetadataRefreshPaused(seed)) return null
        val reverse = isReadingOrderReversed.value
        return kotlinx.coroutines.withTimeoutOrNull(6_000) {
            runCatchingCancellable {
                val fresh = readerRepositoryFactory.create(seed.source).refreshDetails(seed)
                if (history.value != previous || selectedBranchValue != branch ||
                    isReadingOrderReversed.value != reverse || getMangaOrNull()?.id != seed.id) return@runCatchingCancellable null
                val chapters = fresh.chapters.orEmpty().filter { it.branch == branch }
                    .let { if (reverse) it.asReversed() else it }
                val exact = historyRepository.chapterReads.snapshot(seed.id).takeIf { it.isActive }
                val readIds = exact?.readIds(chapters)
                val oldLast = chapters.getOrNull(previous.chaptersCount - 1)
                    ?.takeIf { it.id == previous.chapterId && chapters.size > previous.chaptersCount }
                val verifiedEnd = if (exact == null && previous.percent != 1f && oldLast != null) {
                    val repository = readerRepositoryFactory.create(oldLast.source)
                    val isText = oldLast.source.hasChapterText() ||
                        repository is org.koitharu.kotatsu.core.parser.ChapterTextRepository
                    val count = if (isText) null else repository.getPages(fresh, oldLast).size
                    org.koitharu.kotatsu.reader.domain.smartResumeAtSavedEnd(previous, count, isText)
                } else false
                val target = org.koitharu.kotatsu.reader.domain.smartResumeChapter(
                    previous, chapters, readIds, verifiedEnd,
                ) ?: return@runCatchingCancellable null
                if (!settings.isSmartResumeEnabled || historyRepository.getOne(seed) != previous ||
                    selectedBranchValue != branch || isReadingOrderReversed.value != reverse ||
                    historyRepository.chapterReads.snapshot(seed.id).takeIf { it.isActive } != exact ||
                    getMangaOrNull()?.id != seed.id) return@runCatchingCancellable null
                fresh to ReaderState(target.id, 0, 0)
            }.getOrNull()
        }
    }

    val selectedBranchValue: String?
        get() = selectedBranch.value

    init {
        loadingJob = doLoad(force = false)
        launchJob(Dispatchers.Default + SkipErrors) {
            val manga = mangaDetails.firstOrNull { !it?.chapters.isNullOrEmpty() } ?: return@launchJob
            val h = history.firstOrNull()
            if (h != null) {
                progressUpdateUseCase(manga.toManga())
            }
        }
        launchJob(Dispatchers.Default) {
            val manga = mangaDetails.firstOrNull { it != null && it.isLocal } ?: return@launchJob
            remoteManga.value = interactor.findRemote(manga.toManga())
        }
    }

    fun reload(force: Boolean = true) {
        if (archiveSessionRetired.get()) return
        loadingJob.cancel()
        loadingJob = doLoad(force)
    }

    fun setSavedMetadataOnly(enabled: Boolean) {
        val seed = getMangaOrNull() ?: return
        if (enabled) loadingJob.cancel()
        launchJob(Dispatchers.IO) {
            if (enabled) mangaDataRepository.storeManga(seed, replaceExisting = false)
            metadataRefreshSettings.setSavedMetadataOnly(seed.id, enabled)
            if (enabled) {
                loadingJob.cancel()
                loadingJob = doLoad(force = false)
            }
        }
    }

    suspend fun completionTarget(info: ScrobblingInfo): Int? =
        scrobblers.firstOrNull { it.scrobblerService == info.scrobbler }?.completionTarget(info)

    fun completeWithProgress(info: ScrobblingInfo, chapter: Int) {
        val tracker = scrobblers.firstOrNull { it.scrobblerService == info.scrobbler } ?: return
        launchJob(Dispatchers.Default) {
            tracker.submitChapter(info, chapter, complete = true)
        }
    }

    fun updateScrobbling(index: Int, rating: Float, status: ScrobblingStatus?) {
        val scrobbler = getScrobbler(index) ?: return
        launchJob(Dispatchers.Default) {
            scrobbler.updateScrobblingInfo(
                mangaId = mangaId,
                rating = rating,
                status = status,
                comment = null,
            )
        }
    }

    fun unregisterScrobbling(index: Int) {
        val scrobbler = getScrobbler(index) ?: return
        launchJob(Dispatchers.Default) {
            scrobbler.unregisterScrobbling(
                mangaId = mangaId,
            )
        }
    }

    fun removeFromHistory() {
        launchJob(Dispatchers.Default) {
            val handle = historyRepository.delete(setOf(mangaId))
            onActionDone.call(ReversibleAction(R.string.removed_from_history, handle))
        }
    }

    private fun doLoad(force: Boolean) = launchLoadingJob(Dispatchers.Default) {
        try {
            detailsLoadUseCase.invoke(intent, force)
                .onEachWhile {
                    if (it.allChapters.isNotEmpty()) {
                        val manga = it.toManga()
                        val hist = historyRepository.getOne(manga)
                        selectedBranch.value = manga.getPreferredBranch(hist)
                        true
                    } else {
                        false
                    }
                }.collect {
                    currentCoroutineContext().ensureActive()
                    synchronized(archiveDisplayLock) {
                        if (!archiveSessionRetired.get()) mangaDetails.value = it
                    }
                }
        } finally {
            detailsLoadFinished.value = true
        }
    }

    private fun getScrobbler(index: Int): Scrobbler? {
        val info = scrobblingInfo.value.getOrNull(index)
        val scrobbler = if (info != null) {
            scrobblers.find { it.scrobblerService == info.scrobbler && it.isEnabled }
        } else {
            null
        }
        if (scrobbler == null) {
            errorEvent.call(IllegalStateException("Scrobbler [$index] is not available"))
        }
        return scrobbler
    }
}
