package org.koitharu.kotatsu.download.ui.worker

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dagger.Reusable
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.internal.closeQuietly
import okhttp3.OkHttpClient
import okio.IOException
import okio.buffer
import okio.sink
import okio.use
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.core.image.InkStoryImageDecoder
import org.koitharu.kotatsu.core.model.ids
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.network.CommonHeaders
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.core.network.imageproxy.ImageProxyInterceptor
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.Throttler
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.core.util.ext.awaitFinishedWorkInfosByTag
import org.koitharu.kotatsu.core.util.ext.awaitUpdateWork
import org.koitharu.kotatsu.core.util.ext.awaitWorkInfosByTag
import org.koitharu.kotatsu.core.util.ext.deleteAwait
import org.koitharu.kotatsu.core.util.ext.deleteWork
import org.koitharu.kotatsu.core.util.ext.deleteWorks
import org.koitharu.kotatsu.core.util.ext.ensureSuccess
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.getWorkInputData
import org.koitharu.kotatsu.core.util.ext.getWorkSpec
import org.koitharu.kotatsu.core.util.ext.isImage
import org.koitharu.kotatsu.core.util.ext.openSource
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toFileOrNull
import org.koitharu.kotatsu.core.util.ext.toMimeType
import org.koitharu.kotatsu.core.util.ext.toMimeTypeOrNull
import org.koitharu.kotatsu.core.util.ext.withTicker
import org.koitharu.kotatsu.core.util.ext.writeAllCancellable
import org.koitharu.kotatsu.core.util.progress.RealtimeEtaEstimator
import org.koitharu.kotatsu.download.domain.DownloadProgress
import org.koitharu.kotatsu.download.domain.DownloadState
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageCache
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.PageCache
import org.koitharu.kotatsu.local.data.TempFileFilter
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.exception.TooManyRequestExceptions
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.requireBody
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

class DownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    @MangaHttpClient private val okHttp: OkHttpClient,
    @PageCache private val cache: LocalStorageCache,
    private val localMangaRepository: LocalMangaRepository,
    private val mangaLock: MangaLock,
    private val mangaDataRepository: MangaDataRepository,
    private val mangaRepositoryFactory: MangaRepository.Factory,
    private val settings: AppSettings,
    @LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
    private val slowdownDispatcher: DownloadSlowdownDispatcher,
    private val chapterDispatcher: DownloadChapterDispatcher,
    private val imageProxyInterceptor: ImageProxyInterceptor,
    private val remoteLibraries: org.koitharu.kotatsu.remote.library.RemoteLibraryManager,
    private val libraryImages: org.koitharu.kotatsu.remote.library.RemoteLibraryImageCache,
    notificationFactoryFactory: DownloadNotificationFactory.Factory,
) : CoroutineWorker(appContext, params) {

    private lateinit var task: DownloadTask
    private val selectionStore = DownloadSelectionStore(File(appContext.noBackupFilesDir, "download_selections"))
    private val notificationFactory = notificationFactoryFactory.create(
        uuid = params.id, isSilent = params.inputData.getBoolean(DownloadTask.IS_SILENT, false),
    )
    private val notificationManager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Volatile
    private var lastPublishedState: DownloadState? = null
    private val currentState: DownloadState
        get() = checkNotNull(lastPublishedState)

    private val admission = ChapterAdmission { chapterDispatcher.acquire() }
    private val pauseStore by lazy { applicationContext.getSharedPreferences("download_pauses", Context.MODE_PRIVATE) }

    private val etaEstimator = RealtimeEtaEstimator()
    private val notificationThrottler = Throttler(400)

    override suspend fun doWork(): Result {
        val manga = mangaDataRepository.findMangaById(
            inputData.getLong(DownloadTask.MANGA_ID, 0), withChapters = true,
        ) ?: return Result.failure()
        publishState(DownloadState(manga = manga, isIndeterminate = true).also { lastPublishedState = it })
        return try {
            task = runInterruptible(Dispatchers.IO) { DownloadTask.fromData(inputData, selectionStore, id) }
            try {
                setForeground(getForegroundInfo())
            } catch (e: Exception) {
                if (DownloadForegroundPolicy.canRetry(e, Build.VERSION.SDK_INT, runAttemptCount)) {
                    return Result.retry()
                }
                throw e
            }
            val downloadedIds = getDoneChapters(manga)
            val pausingHandle = PausingHandle()
            if (pauseStore.getBoolean(id.toString(), task.isPaused)) {
                pausingHandle.pause()
            }
            withContext(pausingHandle) {
                downloadMangaImpl(manga, task, downloadedIds)
            }
            pauseStore.edit().remove(id.toString()).apply()
            Result.success(currentState.toWorkData())
        } catch (_: CancellationException) {
            withContext(NonCancellable) {
                val notification = notificationFactory.create(currentState.copy(isStopped = true))
                notificationManager.notify(id.hashCode(), notification)
            }
            Result.failure(
                currentState.copy(eta = -1L, isStuck = false).toWorkData(),
            )
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            e.printStackTraceDebug()
            Result.failure(
                currentState.copy(
                    error = e,
                    errorMessage = e.getDisplayMessage(applicationContext.resources),
                    eta = -1L,
                    isStuck = false,
                ).toWorkData(),
            )
        } finally {
            notificationManager.cancel(id.hashCode())
        }
    }

    override suspend fun getForegroundInfo() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ForegroundInfo(
            id.hashCode(),
            notificationFactory.create(lastPublishedState),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    } else {
        ForegroundInfo(
            id.hashCode(),
            notificationFactory.create(lastPublishedState),
        )
    }

    private suspend fun downloadMangaImpl(
        subject: Manga,
        task: DownloadTask,
        excludedIds: Set<Long>,
    ) {
        var manga = subject
        val chaptersToSkip = excludedIds.toMutableSet()
        val pausingReceiver = PausingReceiver(id, PausingHandle.current())
        mangaLock.withLock(manga) {
            val destination = localMangaRepository.getOutputDir(manga, task.destination)
            checkNotNull(destination) { applicationContext.getString(R.string.cannot_find_available_storage) }
            ContextCompat.registerReceiver(
                applicationContext,
                pausingReceiver,
                PausingReceiver.createIntentFilter(id),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            val tempFiles = ConcurrentLinkedQueue<File>()
            var output: LocalMangaOutput? = null
            var isCompleted = false
            try {
                val handle = PausingHandle.current()
                if (pauseStore.getBoolean(id.toString(), task.isPaused)) handle.pause() else handle.resume()
                checkIsPaused()
                if (manga.isLocal) {
                    manga = localMangaRepository.getRemoteManga(manga)
                        ?: error("Cannot obtain remote manga instance")
                }
                val repo = mangaRepositoryFactory.create(manga.source)
                val mangaDetails = if (manga.chapters.isNullOrEmpty() || manga.description.isNullOrEmpty()) repo.getDetails(manga) else manga
                output = LocalMangaOutput.getOrCreate(
                    root = destination,
                    manga = mangaDetails,
                    format = task.format ?: settings.preferredDownloadFormat,
                )
                val coverUrl = mangaDetails.largeCoverUrl.ifNullOrEmpty { mangaDetails.coverUrl }
                if (!coverUrl.isNullOrEmpty()) {
                    runCatchingCancellable {
                    downloadFile(
                        url = coverUrl,
                        destination = destination,
                        source = repo.source,
                        tempFiles = tempFiles,
                        repository = repo,
                        page = MangaPage(-1L, coverUrl, null, repo.source),
                    ).let { file ->
                        output.addCover(file, getMediaType(coverUrl, file))
                        file.deleteAwait()
                    }
                    }.onFailure(Throwable::printStackTraceDebug)
                }
                val chapters = getChapters(mangaDetails, task)
                for ((chapterIndex, chapter) in chapters.withIndex()) {
                    checkIsPaused()
                    if (chaptersToSkip.remove(chapter.value.id)) {
                        publishState(currentState.copy(downloadedChapters = currentState.downloadedChapters + 1))
                        continue
                    }
                    admission.begin()
                    try {
                        chapterDispatcher.awaitStart()
                        checkIsPaused()
                        val pages = runFailsafe {
                            if (repo is org.koitharu.kotatsu.core.parser.ChapterTextRepository) {
                                val images = mutableListOf<Pair<File, MimeType>>()
                                val html = org.koitharu.kotatsu.local.data.NovelChapterArchive.prepare(
                                    repo.getChapterHtml(chapter.value),
                                ) { url, number ->
                                    val file = downloadFile(url, destination, repo.source, tempFiles, repo,
                                        MangaPage(number.toLong(), url, null, repo.source))
                                    val type = getMediaType(url, file)
                                    if (type?.isImage != true) throw IOException("Invalid novel image: $url")
                                    images += file to type
                                }
                                if (html.isBlank()) throw IOException("Chapter returned no text: ${chapter.value.title}")
                                val file = destination.createTempFile("html").also { tempFiles += it }
                                withContext(Dispatchers.IO) { file.writeText(html) }
                                for ((index, image) in images.withIndex()) {
                                    output.addPage(chapter, image.first, index + 1, image.second)
                                    image.first.deleteAwait()
                                }
                                output.addPage(chapter, file, 0, "text/html".toMimeTypeOrNull())
                                file.deleteAwait()
                                publishState(currentState.copy(
                                    totalChapters = chapters.size, currentChapter = chapterIndex,
                                    totalPages = 1, currentPage = 0, isIndeterminate = false,
                                ))
                                // The text and image entries are already stored; no image pages remain to fetch.
                                emptyList()
                            } else {
                            repo.getPages(mangaDetails, chapter.value)
                            }
                        } ?: continue
                        val pageCounter = AtomicInteger(0)
                        val successfulPages = AtomicInteger(0)
                        channelFlow {
                            val semaphore = Semaphore(MAX_PAGES_PARALLELISM)
                            for ((pageIndex, page) in pages.withIndex()) {
                                checkIsPaused()
                                launch {
                                    semaphore.withPermit {
                                    val downloaded = runFailsafe {
                                            val url = repo.getPageUrl(page)
                                            val file = (if (url.startsWith("library-image:")) null else cache[url])
                                                ?: downloadFile(
                                                    url = url,
                                                    destination = destination,
                                                    source = repo.source,
                                                    tempFiles = tempFiles,
                                                    repository = repo,
                                                    page = page,
                                                )
                                            output.addPage(
                                                chapter = chapter,
                                                file = file,
                                                pageNumber = pageIndex,
                                                type = getMediaType(url, file),
                                            )
                                        if (file.extension == "tmp") {
                                            file.deleteAwait()
                                        }
                                        true
                                    }
                                    if (downloaded == true) {
                                        successfulPages.incrementAndGet()
                                        send(pageIndex)
                                    }
                                    }
                                }
                            }
                        }.map {
                            DownloadProgress(
                                totalChapters = chapters.size,
                                currentChapter = chapterIndex,
                                totalPages = pages.size,
                                currentPage = pageCounter.getAndIncrement(),
                            )
                        }.withTicker(2L, TimeUnit.SECONDS).collect { progress ->
                            publishState(
                                currentState.copy(
                                    totalChapters = progress.totalChapters,
                                    currentChapter = progress.currentChapter,
                                    totalPages = progress.totalPages,
                                    currentPage = progress.currentPage,
                                    isIndeterminate = false,
                                    eta = etaEstimator.getEta(),
                                    isStuck = etaEstimator.isStuck(),
                                ),
                            )
                        }
                        if (successfulPages.get() != pages.size) {
                            continue
                        }
                        if (output.flushChapter(chapter.value)) {
                            runCatchingCancellable {
                                localStorageChanges.emit(LocalMangaParser(output.rootFile).getManga(withDetails = false))
                            }.onFailure(Throwable::printStackTraceDebug)
                        }
                        publishState(currentState.copy(downloadedChapters = currentState.downloadedChapters + 1))
                    } finally {
                        admission.finish()
                    }
                }
                publishState(currentState.copy(isIndeterminate = true, eta = -1L, isStuck = false))
                output.mergeWithExisting()
                output.finish()
                val localManga = LocalMangaParser(output.rootFile).getManga(withDetails = false)
                localStorageChanges.emit(localManga)
                publishState(currentState.copy(localManga = localManga, eta = -1L, isStuck = false))
                isCompleted = true
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    publishState(
                        currentState.copy(
                            error = e,
                            errorMessage = e.getDisplayMessage(applicationContext.resources),
                        ),
                    )
                }
                throw e
            } finally {
                withContext(NonCancellable) {
                    runCatching { applicationContext.unregisterReceiver(pausingReceiver) }
                        .onFailure(Throwable::printStackTraceDebug)
                    try {
                        output?.cleanup()
                    } finally {
                        output?.closeQuietly()
                        if (!isCompleted && output != null && output.rootFile.exists()) {
                            runCatchingCancellable {
                                localStorageChanges.emit(LocalMangaParser(output.rootFile).getManga(withDetails = false))
                            }.onFailure(Throwable::printStackTraceDebug)
                        }
                        tempFiles.forEach { it.deleteAwait() }
                    }
                }
            }
        }
    }

    private suspend fun <R> runFailsafe(
        block: suspend () -> R,
    ): R? {
        checkIsPaused()
        var countDown = MAX_FAILSAFE_ATTEMPTS
        failsafe@ while (true) {
            try {
                return block()
            } catch (e: IOException) {
                val retryDelay = if (e is TooManyRequestExceptions) {
                    e.getRetryDelay()
                } else {
                    DOWNLOAD_ERROR_DELAY
                }
                if (countDown <= 0 || retryDelay < 0 || retryDelay > MAX_RETRY_DELAY) {
                    val pausingHandle = PausingHandle.current()
                    if (pausingHandle.skipAllErrors()) {
                        return null
                    }
                    publishState(
                        currentState.copy(
                            isPaused = true,
                            error = e,
                            errorMessage = e.getDisplayMessage(applicationContext.resources),
                            eta = -1L,
                            isStuck = false,
                        ),
                    )
                    countDown = MAX_FAILSAFE_ATTEMPTS
                    pausingHandle.pause()
                    try {
                        admission.release()
                        pausingHandle.awaitResumed()
                        admission.resume()
                        if (pausingHandle.skipCurrentError()) {
                            return null
                        }
                    } finally {
                        publishState(currentState.copy(isPaused = false, error = null, errorMessage = null))
                    }
                } else {
                    countDown--
                    delay(retryDelay)
                }
            }
        }
    }

    private suspend fun checkIsPaused() {
        val pausingHandle = PausingHandle.current()
        if (pausingHandle.isPaused) {
            publishState(currentState.copy(isPaused = true, eta = -1L, isStuck = false))
            try {
                admission.release()
                pausingHandle.awaitResumed()
                admission.resume()
            } finally {
                publishState(currentState.copy(isPaused = false))
            }
        }
    }

    private suspend fun getMediaType(url: String, file: File): MimeType? = runInterruptible(Dispatchers.IO) {
        BitmapDecoderCompat.probeMimeType(file)?.let { mimeType ->
            if (mimeType.isImage || mimeType.toString() != "application/octet-stream") {
                return@runInterruptible mimeType
            }
        }
        detectImageMimeType(file)?.let { return@runInterruptible it }
        MimeTypes.getMimeTypeFromUrl(url)
    }

    private suspend fun downloadFile(
        url: String,
        destination: File,
        source: MangaSource,
        tempFiles: MutableCollection<File>,
        repository: org.koitharu.kotatsu.core.parser.MangaRepository? = null,
        page: MangaPage? = null,
    ): File {
        org.koitharu.kotatsu.remote.library.LibraryImageReference.parse(url)?.let { reference ->
            val active = remoteLibraries.session(reference.connectionId)
            check(active.connection.cacheScope == reference.scope) { "Library account changed; reopen this page" }
            active.publication(reference.publicationId)
            libraryImages.cache[url]?.let { return it }
            return remoteLibraries.imageResponse(url).ensureSuccess().use { response ->
                response.requireBody().use { body ->
                    libraryImages.cache.set(url, body.source(), body.contentType()?.toMimeType())
                }
            }
        }
        if (url.startsWith("data:image/", ignoreCase = true)) {
            val metadata = url.substringBefore(',')
            if (!metadata.endsWith(";base64", ignoreCase = true)) throw IOException("Unsupported inline image encoding")
            val bytes = try {
                java.util.Base64.getMimeDecoder().decode(url.substringAfter(','))
            } catch (e: IllegalArgumentException) {
                throw IOException("Invalid inline image", e)
            }
            return destination.createTempFile("tmp").also { file ->
                tempFiles += file
                withContext(Dispatchers.IO) { file.writeBytes(bytes) }
            }
        }
        if (url.startsWith("content:", ignoreCase = true) || url.startsWith("file:", ignoreCase = true)) {
            val uri = url.toUri()
            val cr = applicationContext.contentResolver
            val ext = uri.toFileOrNull()?.let {
                MimeTypes.getNormalizedExtension(it.name)
            } ?: cr.getType(uri)?.toMimeTypeOrNull()?.let { MimeTypes.getExtension(it) }
            val file = destination.createTempFile(ext)
            tempFiles += file
            try {
                cr.openSource(uri).use { input ->
                    file.sink(append = false).buffer().use {
                        it.writeAllCancellable(input)
                    }
                }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
            return file
        }
        val request = if (repository != null && page != null) {
            repository.createPageRequest(url, page)
        } else {
            okhttp3.Request.Builder()
                .url(url)
                .get()
                .header(CommonHeaders.ACCEPT, "image/webp,image/png;q=0.9,image/jpeg,*/*;q=0.8")
                .cacheControl(CommonHeaders.CACHE_CONTROL_NO_STORE)
                .tag(MangaSource::class.java, source)
                .build()
        }
        val httpClient = repository?.getImageClient() ?: okHttp
        slowdownDispatcher.delay(source)
        return imageProxyInterceptor.interceptPageRequest(request, httpClient)
            .ensureSuccess()
            .use { response ->
                var file: File? = null
                try {
                    response.requireBody().use { body ->
                        val responseMimeType = body.contentType()?.toMimeType()
                        if (InkStoryImageDecoder.isInkStorySource(source)) {
                            val payload = InkStoryImageDecoder.resolveNetworkPayload(
                                bytes = body.bytes(),
                                responseMimeType = responseMimeType,
                                pageUrl = url,
                                mangaSource = source,
                            ) ?: throw IllegalStateException("InkStory payload is not a supported image")
                            file = destination.createTempFile(
                                ext = MimeTypes.getExtension(payload.mimeType),
                            ).also { tempFiles += it }
                            file.sink(append = false).buffer().use {
                                it.write(payload.bytes)
                            }
                        } else {
                            file = destination.createTempFile(
                                ext = MimeTypes.getExtension(responseMimeType)
                            ).also { tempFiles += it }
                            file.sink(append = false).buffer().use {
                                it.writeAllCancellable(body.source())
                            }
                        }
                    }
                } catch (e: Exception) {
                    file?.delete()
                    throw e
                }
                checkNotNull(file)
            }
    }

    private fun File.createTempFile(ext: String?) = File(
        this,
        buildString {
            append(UUID.randomUUID().toString())
            if (!ext.isNullOrEmpty()) {
                append('.')
                append(ext)
            }
            append(".tmp")
        },
    )

    private suspend fun publishState(state: DownloadState) {
        val previousState = currentState
        lastPublishedState = state
        if (previousState.isParticularProgress && state.isParticularProgress) {
            etaEstimator.onProgressChanged(state.progress, state.max)
        } else {
            etaEstimator.reset()
            notificationThrottler.reset()
        }
        val notification = notificationFactory.create(state)
        if (state.isFinalState) {
            if (!notificationFactory.isSilent) {
                notificationManager.notify(id.toString(), id.hashCode(), notification)
            }
        } else if (notificationThrottler.throttle()) {
            notificationManager.notify(id.hashCode(), notification)
        } else {
            return
        }
        setProgress(state.toWorkData())
    }

    private suspend fun getDoneChapters(manga: Manga) = runCatchingCancellable {
        localMangaRepository.getDetails(manga).chapters?.ids()
    }.getOrNull().orEmpty()

    private fun getChapters(
        manga: Manga,
        task: DownloadTask,
    ): List<IndexedValue<MangaChapter>> {
        val chapters = checkNotNull(manga.chapters) { "Chapters list must not be null" }
        val chaptersIdsSet = task.chaptersIds?.toMutableSet()
        val result = ArrayList<IndexedValue<MangaChapter>>((chaptersIdsSet ?: chapters).size)
        val counters = HashMap<String?, Int>()
        for (chapter in chapters) {
            val index = counters[chapter.branch] ?: 0
            counters[chapter.branch] = index + 1
            if (chaptersIdsSet != null && !chaptersIdsSet.remove(chapter.id)) {
                continue
            }
            result.add(IndexedValue(index, chapter))
        }
        if (chaptersIdsSet != null) {
            check(chaptersIdsSet.isEmpty()) {
                "${chaptersIdsSet.size} of ${task.chaptersIds.size} requested chapters not found in manga"
            }
        }
        check(result.isNotEmpty()) { "Chapters list must not be empty" }
        return result
    }

    @Reusable
    class Scheduler @Inject constructor(
        @ApplicationContext private val context: Context,
        private val mangaDataRepository: MangaDataRepository,
        private val workManager: WorkManager,
    ) {

        private companion object { val retryMutex = Mutex() }

        private val selectionStore = DownloadSelectionStore(File(context.noBackupFilesDir, "download_selections"))

        fun observeWorks(): Flow<List<WorkInfo>> = workManager
            .getWorkInfosByTagFlow(TAG)

        @SuppressLint("RestrictedApi")
        suspend fun getInputData(id: UUID): Data? {
            val spec = workManager.getWorkSpec(id) ?: return null
            return Data.Builder()
                .putAll(spec.input)
                .putLong(DownloadState.DATA_TIMESTAMP, spec.scheduleRequestedAt)
                .build()
        }

        suspend fun getTask(workId: UUID): DownloadTask? {
            val data = workManager.getWorkInputData(workId) ?: return null
            return runInterruptible(Dispatchers.IO) { DownloadTask.fromData(data, selectionStore, workId) }
        }

        suspend fun cancel(id: UUID) {
            workManager.cancelWorkById(id).await()
            context.getSharedPreferences("download_pauses", Context.MODE_PRIVATE).edit().remove(id.toString()).apply()
        }

        suspend fun cancelAll() {
            workManager.cancelAllWorkByTag(TAG).await()
            context.getSharedPreferences("download_pauses", Context.MODE_PRIVATE).edit().clear().apply()
        }

        fun pause(id: UUID) {
            rememberPause(context, id, true)
            context.sendBroadcast(PausingReceiver.getPauseIntent(context, id))
        }

        suspend fun resumeVerified(id: UUID) {
            val work = workManager.getWorkInfoById(id).await() ?: return
            if (work.state == WorkInfo.State.RUNNING && DownloadState.isPaused(work.progress) &&
                work.progress.getBoolean(DownloadState.DATA_CHALLENGE, false)) resume(id)
        }

        fun resume(id: UUID) {
            rememberPause(context, id, false)
            context.sendBroadcast(PausingReceiver.getResumeIntent(context, id))
        }

        /** Retry terminal failures only; the worker reuses chapters already stored in the output. */
        suspend fun retry(id: UUID) = retryMutex.withLock {
            val failed = workManager.getWorkInfoById(id).await() ?: return@withLock
            if (failed.state != WorkInfo.State.FAILED) return@withLock
            // Older builds omitted metering from input Data. WorkInfo still retains the effective constraint.
            val task = getTask(id)?.forRetry(failed.constraints.requiredNetworkType != NetworkType.UNMETERED)
                ?: return@withLock
            val name = "download_retry_$id"
            // A cancelled UI call may have queued its successor already. Never queue it twice.
            if (workManager.getWorkInfosForUniqueWork(name).await().isEmpty()) {
                workManager.enqueueUniqueWork(name, androidx.work.ExistingWorkPolicy.KEEP, createRequest(task)).await()
            }
            workManager.deleteWork(id)
            runInterruptible(Dispatchers.IO) { selectionStore.delete(id) }
        }

        fun skip(id: UUID) {
            rememberPause(context, id, false)
            context.sendBroadcast(PausingReceiver.getSkipIntent(context, id))
        }

        fun skipAll(id: UUID) {
            rememberPause(context, id, false)
            context.sendBroadcast(PausingReceiver.getSkipAllIntent(context, id))
        }

        suspend fun delete(id: UUID) = retryMutex.withLock {
            workManager.cancelWorkById(id).await()
            workManager.deleteWork(id)
            runInterruptible(Dispatchers.IO) { selectionStore.delete(id) }
        }

        suspend fun delete(ids: Collection<UUID>) = retryMutex.withLock {
            val wm = workManager
            ids.forEach { id -> wm.cancelWorkById(id).await() }
            workManager.deleteWorks(ids)
            runInterruptible(Dispatchers.IO) { ids.forEach(selectionStore::delete) }
        }

        suspend fun removeCompleted() = retryMutex.withLock {
            val finishedWorks = workManager.awaitFinishedWorkInfosByTag(TAG)
            workManager.deleteWorks(finishedWorks.mapToSet { it.id })
            runInterruptible(Dispatchers.IO) { finishedWorks.forEach { selectionStore.delete(it.id) } }
            pruneSelections()
        }

        suspend fun updateConstraints(allowMeteredNetwork: Boolean) = retryMutex.withLock {
            val constraints = createConstraints(allowMeteredNetwork)
            val works = workManager.awaitWorkInfosByTag(TAG)
            for (work in works) {
                if (work.state.isFinished) {
                    continue
                }
                val oldInput = workManager.getWorkInputData(work.id) ?: continue
                val input = runInterruptible(Dispatchers.IO) {
                    DownloadTask.updateMeteredInput(oldInput, allowMeteredNetwork, selectionStore, work.id)
                }
                val request = OneTimeWorkRequestBuilder<DownloadWorker>()
                    .setInputData(input)
                    .setConstraints(constraints)
                    .addTag(TAG)
                    .setId(work.id)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()
                workManager.awaitUpdateWork(request)
            }
        }

        suspend fun schedule(tasks: Collection<Pair<Manga, DownloadTask>>) = retryMutex.withLock {
            val selected = tasks.filterNot { it.second.chaptersIds?.isEmpty() == true }
            if (selected.isEmpty()) {
                return@withLock
            }
            pruneSelections()
            val requests = selected.map { (manga, task) ->
                mangaDataRepository.storeManga(manga, replaceExisting = true)
                createRequest(task)
            }
            workManager.enqueue(requests).await()
        }

        private suspend fun createRequest(task: DownloadTask): androidx.work.OneTimeWorkRequest {
            val owner = UUID.randomUUID()
            val data = runInterruptible(Dispatchers.IO) { task.toData(selectionStore, owner) }
            return OneTimeWorkRequestBuilder<DownloadWorker>()
                .setId(owner)
                .setConstraints(createConstraints(task.allowMeteredNetwork))
                .addTag(TAG)
                .keepResultsForAtLeast(30, TimeUnit.DAYS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .setInputData(data)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
        }

        private suspend fun pruneSelections() {
            val live = workManager.awaitWorkInfosByTag(TAG).mapToSet { it.id }
            try {
                runInterruptible(Dispatchers.IO) { selectionStore.prune(live) }
            } catch (e: IOException) {
                // Cleanup is optional; a transient orphan-file failure must not discard a new selection.
                e.printStackTraceDebug()
            }
        }

        private fun createConstraints(allowMeteredNetwork: Boolean) = Constraints.Builder()
            .setRequiredNetworkType(if (allowMeteredNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)
            .build()
    }

    private companion object {

        private fun detectImageMimeType(file: File): MimeType? {
            if (!file.isFile || file.length() <= 0L) {
                return null
            }
            val header = ByteArray(12)
            val size = file.inputStream().use { input ->
                input.read(header)
            }
            if (size <= 0) {
                return null
            }
            return detectImageMimeType(header.copyOf(size))
        }

        private fun detectImageMimeType(bytes: ByteArray): MimeType? {
            if (bytes.size >= 12
                && bytes[0] == 'R'.code.toByte()
                && bytes[1] == 'I'.code.toByte()
                && bytes[2] == 'F'.code.toByte()
                && bytes[3] == 'F'.code.toByte()
                && bytes[8] == 'W'.code.toByte()
                && bytes[9] == 'E'.code.toByte()
                && bytes[10] == 'B'.code.toByte()
                && bytes[11] == 'P'.code.toByte()
            ) {
                return MimeType("image/webp")
            }
            if (bytes.size >= 3
                && bytes[0] == 0xff.toByte()
                && bytes[1] == 0xd8.toByte()
                && bytes[2] == 0xff.toByte()
            ) {
                return MimeType("image/jpeg")
            }
            if (bytes.size >= 8
                && bytes[0] == 0x89.toByte()
                && bytes[1] == 0x50.toByte()
                && bytes[2] == 0x4e.toByte()
                && bytes[3] == 0x47.toByte()
                && bytes[4] == 0x0d.toByte()
                && bytes[5] == 0x0a.toByte()
                && bytes[6] == 0x1a.toByte()
                && bytes[7] == 0x0a.toByte()
            ) {
                return MimeType("image/png")
            }
            if (bytes.size >= 6
                && bytes[0] == 'G'.code.toByte()
                && bytes[1] == 'I'.code.toByte()
                && bytes[2] == 'F'.code.toByte()
                && bytes[3] == '8'.code.toByte()
                && (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte())
                && bytes[5] == 'a'.code.toByte()
            ) {
                return MimeType("image/gif")
            }
            return null
        }

        const val MAX_FAILSAFE_ATTEMPTS = 2
        const val MAX_PAGES_PARALLELISM = 4
        const val DOWNLOAD_ERROR_DELAY = 2_000L
        const val MAX_RETRY_DELAY = 7_200_000L // 2 hours
        const val TAG = "download"
    }
}
