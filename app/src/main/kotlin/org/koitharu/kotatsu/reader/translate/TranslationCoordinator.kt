package org.koitharu.kotatsu.reader.translate

import androidx.core.net.toFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.isZipUri
import org.koitharu.kotatsu.parsers.model.MangaPage
import dagger.hilt.android.scopes.ActivityRetainedScoped
import org.koitharu.kotatsu.reader.domain.PageLoader
import javax.inject.Inject
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.ActivityRetainedLifecycle
import org.koitharu.kotatsu.core.archive.ArchiveAccess

/**
 * Orchestrates: ensure source bitmap → translate → render → cache.
 * Owns a per-page [StateFlow] so any [BasePageHolder] currently bound to that
 * page can observe and swap the SSIV source.
 */
@ActivityRetainedScoped
class TranslationCoordinator @Inject constructor(
    private val translator: MultimodalTranslator,
    private val googleLensTranslator: GoogleLensTranslator,
    private val renderer: TranslationRenderer,
    private val cache: RenderedPageCache,
    private val pageLoader: PageLoader,
    private val settings: AppSettings,
    @ApplicationContext context: Context,
    lifecycle: ActivityRetainedLifecycle,
) {

    private fun translatorFor(provider: TranslateProvider): PageTranslator = when (provider) {
        TranslateProvider.GOOGLE_LENS -> googleLensTranslator
        else -> translator
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val states = mutableMapOf<Long, MutableStateFlow<PageTranslationState>>()
    private val jobs = mutableMapOf<Long, Job>()
    private class RenderIdentity(val key: String, val background: Boolean, val cachePrefix: String, val parts: Int)
    private val identities = mutableMapOf<Long, RenderIdentity>()
    private val sensitivePages = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val statesLock = Any()
    private val archiveListener = ArchiveAccess.get(context).sessions.addLockListener {
        synchronized(statesLock) {
            sensitivePages.forEach { id ->
                jobs.remove(id)?.cancel()
                identities.remove(id)
                states.remove(id)?.value = PageTranslationState.Idle
            }
            sensitivePages.clear()
        }
    }
    init { lifecycle.addOnClearedListener { archiveListener.close(); scope.cancel() } }

    private val semaphore = Semaphore(settings.translateConcurrency.coerceIn(1, 4))

    private val activeJobs = AtomicInteger(0)
    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy
    private val _errors = MutableSharedFlow<Throwable>(
        extraBufferCapacity = 16,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val errors: SharedFlow<Throwable> = _errors
    private val totalUnits = AtomicInteger(0)
    private val doneUnits = AtomicInteger(0)
    private val _progress = MutableStateFlow(TranslationProgress(0, 0))
    val progress: StateFlow<TranslationProgress> = _progress

    private fun publishProgress() {
        _progress.value = TranslationProgress(doneUnits.get(), totalUnits.get())
    }

    private fun resetProgress() {
        totalUnits.set(0)
        doneUnits.set(0)
        _progress.value = TranslationProgress(0, 0)
    }

    fun stateFor(pageId: Long): StateFlow<PageTranslationState> = synchronized(statesLock) {
        states.getOrPut(pageId) { MutableStateFlow(PageTranslationState.Idle) }
    }

    /** Render-overlay variant. Result eventually appears on [stateFor]. */
    fun requestTranslate(page: MangaPage, force: Boolean = false) {
        val configuration = PageTranslationConfig.capture(settings)
        val identity = RenderIdentity(cache.keyFor(page.id, configuration), configuration.overlayBackground,
            configuration.cachePrefix, configuration.requestedParts)
        synchronized(statesLock) {
            val state = states.getOrPut(page.id) { MutableStateFlow(PageTranslationState.Idle) }
            if (!force && identities[page.id]?.key == identity.key &&
                (state.value is PageTranslationState.Loading || state.value is PageTranslationState.Done)) return
            jobs.remove(page.id)?.cancel()
            identities[page.id] = identity
            state.value = PageTranslationState.Loading
        }
        val newJob = scope.launch(start = CoroutineStart.LAZY) {
            if (activeJobs.getAndIncrement() == 0) _isBusy.value = true
            try {
                semaphore.withPermit {
                    val sensitive = pageLoader.isSensitive(page)
                    if (sensitive) sensitivePages += page.id
                    val key = identity.key
                    if (!force && !sensitive) {
                        cache.get(key)?.let { hit ->
                            if (hit.preRendered) {
                                if (!publish(page.id, identity, PageTranslationState.Done(hit.bitmap, hit.blocks, hit.overflow, preRendered = true))) {
                                    hit.bitmap.recycle()
                                }
                            } else {
                                val source = loadSourceBitmap(page)
                                val layout = runInterruptible { renderer.render(source, hit.blocks, identity.background) }
                                if (layout.bitmap !== source) source.recycle()
                                if (!hit.bitmap.isRecycled) hit.bitmap.recycle()
                                cache.put(key, layout.bitmap, hit.blocks, layout.overflow)
                                if (!publish(page.id, identity, PageTranslationState.Done(layout.bitmap, hit.blocks, layout.overflow))) {
                                    layout.bitmap.recycle()
                                }
                            }
                            return@withPermit
                        }
                    }
                    val bitmap = loadSourceBitmap(page)
                    var failedTiles = 0
                    val result = try {
                        translatorFor(configuration.text.provider).translateConfigured(
                            bitmap = bitmap,
                            configuration = configuration,
                            onTotal = { n -> totalUnits.addAndGet(n); publishProgress() },
                            onTileDone = { ok ->
                                doneUnits.incrementAndGet()
                                if (!ok) failedTiles++
                                publishProgress()
                            },
                        )
                    } catch (e: CancellationException) {
                        bitmap.recycle()
                        throw e
                    } catch (e: Throwable) {
                        bitmap.recycle()
                        if (publish(page.id, identity, PageTranslationState.Failed(e))) _errors.tryEmit(e)
                        return@withPermit
                    }
                    val blocks: List<TranslatedBlock>
                    val rendered: android.graphics.Bitmap
                    var overflow = emptyList<TranslationOverflow>()
                    var preRendered = false
                    when (result) {
                        is PageTranslationResult.Blocks -> {
                            blocks = mergeOverlappingBlocks(result.blocks)
                            val layout = try {
                                runInterruptible { renderer.render(bitmap, blocks, identity.background) }
                            } catch (e: Throwable) {
                                bitmap.recycle()
                                throw e
                            }
                            rendered = layout.bitmap
                            overflow = layout.overflow
                            if (rendered !== bitmap) bitmap.recycle()
                        }
                        is PageTranslationResult.Image -> {
                            // Backend already rendered the page; the source bitmap is no longer needed.
                            blocks = result.blocks
                            rendered = result.rendered
                            preRendered = true
                            bitmap.recycle()
                        }
                    }
                    if (sensitive) pageLoader.requireArchiveSession(page)
                    if (!sensitive) cache.put(key, rendered, blocks, overflow, preRendered)
                    val published = publish(page.id, identity,
                        PageTranslationState.Done(rendered, blocks, overflow, isPartial = failedTiles > 0, preRendered = preRendered))
                    if (!published) rendered.recycle()
                    if (published && failedTiles > 0) {
                        _errors.tryEmit(TranslateException.Partial(failedTiles))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (publish(page.id, identity, PageTranslationState.Failed(e))) _errors.tryEmit(e)
            } finally {
                if (activeJobs.decrementAndGet() == 0) {
                    _isBusy.value = false
                    resetProgress()
                }
            }
        }
        synchronized(statesLock) {
            if (identities[page.id] === identity) jobs[page.id] = newJob else newJob.cancel()
        }
        newJob.start()
    }

    private fun publish(pageId: Long, identity: RenderIdentity, value: PageTranslationState): Boolean =
        synchronized(statesLock) {
            if (identities[pageId] !== identity) false else {
                states[pageId]?.value = value
                true
            }
        }

    /** OCR-only — used by the bottom sheet. Bypasses render + state map. */
    suspend fun requestOcr(page: MangaPage): List<TranslatedBlock> {
        val configuration = PageTranslationConfig.capture(settings)
        val sensitive = pageLoader.isSensitive(page)
        if (!sensitive) cache.get(cache.keyFor(page.id, configuration))?.let {
            it.bitmap.recycle()
            return it.blocks
        }
        if (activeJobs.getAndIncrement() == 0) _isBusy.value = true
        return try {
            val bitmap = loadSourceBitmap(page)
            try {
                val result = translatorFor(configuration.text.provider).translateConfigured(
                    bitmap = bitmap,
                    configuration = configuration,
                    onTotal = { n -> totalUnits.addAndGet(n); publishProgress() },
                    onTileDone = { _ -> doneUnits.incrementAndGet(); publishProgress() },
                )
                if (sensitive) pageLoader.requireArchiveSession(page)
                when (result) {
                    is PageTranslationResult.Blocks -> mergeOverlappingBlocks(result.blocks)
                    is PageTranslationResult.Image -> {
                        result.rendered.recycle()
                        result.blocks
                    }
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            if (activeJobs.decrementAndGet() == 0) {
                _isBusy.value = false
                resetProgress()
            }
        }
    }

    /**
     * Merge text blocks whose bounding rectangles overlap heavily.
     * The LLM often returns one box per line of dialog plus a larger bubble-level
     * box around them — painting all of them stacks translations on top of each
     * other. We greedily merge by IoU / containment.
     */
    private fun mergeOverlappingBlocks(blocks: List<TranslatedBlock>): List<TranslatedBlock> {
        if (blocks.size <= 1) return blocks
        val remaining = blocks.mapNotNull { block ->
            val r = block.rect
            if (!r.left.isFinite() || !r.top.isFinite() || !r.right.isFinite() || !r.bottom.isFinite()) return@mapNotNull null
            val rect = android.graphics.RectF(r.left.coerceIn(0f, 1f), r.top.coerceIn(0f, 1f), r.right.coerceIn(0f, 1f), r.bottom.coerceIn(0f, 1f))
            if (rect.width() <= 0.001f || rect.height() <= 0.001f) null else block.copy(rect = rect)
        }.sortedByDescending { it.rect.areaNorm() }.toMutableList()
        val out = mutableListOf<TranslatedBlock>()
        while (remaining.isNotEmpty()) {
            val pivot = remaining.removeAt(0)
            var merged = pivot
            val it = remaining.iterator()
            while (it.hasNext()) {
                val other = it.next()
                if (shouldMerge(merged.rect, other.rect) && isDuplicateText(merged.translatedText, other.translatedText)) {
                    merged = mergeTwo(merged, other)
                    it.remove()
                }
            }
            out += merged
        }
        return out
    }

    private fun mergeTwo(a: TranslatedBlock, b: TranslatedBlock): TranslatedBlock {
        // Same bubble seen twice (e.g. across a tile seam): keep the longer text AND its own
        // rect, so we don't both duplicate the text and stretch the box across both copies.
        if (isDuplicateText(a.translatedText, b.translatedText)) {
            return if (b.translatedText.length > a.translatedText.length) b else a
        }
        return TranslatedBlock(
            originalText = joinText(a.originalText, b.originalText),
            translatedText = joinText(a.translatedText, b.translatedText),
            rect = android.graphics.RectF(
                minOf(a.rect.left, b.rect.left),
                minOf(a.rect.top, b.rect.top),
                maxOf(a.rect.right, b.rect.right),
                maxOf(a.rect.bottom, b.rect.bottom),
            ),
        )
    }

    private fun joinText(a: String, b: String): String {
        val at = a.trim()
        val bt = b.trim()
        if (bt.isBlank()) return at
        if (at.isBlank()) return bt
        return "$at $bt"
    }

    private fun isDuplicateText(a: String, b: String): Boolean {
        val x = a.lowercase()
        val y = b.lowercase()
        if (x == y || x.contains(y) || y.contains(x)) return true
        val prefix = x.commonPrefixWith(y).length
        val minLen = minOf(x.length, y.length)
        return minLen > 0 && prefix >= minLen * 0.6
    }

    private fun shouldMerge(a: android.graphics.RectF, b: android.graphics.RectF): Boolean {
        val interLeft = maxOf(a.left, b.left)
        val interTop = maxOf(a.top, b.top)
        val interRight = minOf(a.right, b.right)
        val interBottom = minOf(a.bottom, b.bottom)
        if (interLeft >= interRight || interTop >= interBottom) return false
        val interArea = (interRight - interLeft) * (interBottom - interTop)
        val aArea = a.areaNorm()
        val bArea = b.areaNorm()
        val smaller = minOf(aArea, bArea)
        val union = aArea + bArea - interArea
        val iou = if (union > 0f) interArea / union else 0f
        val containment = if (smaller > 0f) interArea / smaller else 0f
        return iou > 0.25f || containment > 0.55f
    }

    private fun android.graphics.RectF.areaNorm(): Float =
        (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)

    /** Hide the overlay for a page; reverts state to Idle so the holder reloads the original. */
    fun hideTranslation(pageId: Long) {
        synchronized(statesLock) {
            jobs.remove(pageId)?.cancel()
            identities.remove(pageId)
            states[pageId]?.value = PageTranslationState.Idle
        }
    }

    fun forgetPage(pageId: Long) {
        synchronized(statesLock) {
            jobs.remove(pageId)?.cancel()
            identities.remove(pageId)
            states.remove(pageId)?.value = PageTranslationState.Idle
        }
    }

    /** Rebuilds only the image-space layout after rotation/font scaling, reusing cached translations. */
    fun rerender(page: MangaPage) {
        val (state, previous, identity) = synchronized(statesLock) {
            val current = states[page.id] ?: return
            Triple(current, current.value as? PageTranslationState.Done ?: return, identities[page.id] ?: return)
        }
        if (previous.preRendered || previous.blocks.isEmpty()) return
        // Rotation/background rendering reuses the original OCR configuration, never a new split count.
        val background = settings.translateOverlayBackground
        val renderedIdentity = RenderIdentity(cache.keyFor(page.id, identity.cachePrefix, background, identity.parts),
            background, identity.cachePrefix, identity.parts)
        scope.launch {
            try {
                val source = loadSourceBitmap(page)
                val layout = runInterruptible { renderer.render(source, previous.blocks, background) }
                if (layout.bitmap !== source) source.recycle()
                if (synchronized(statesLock) {
                        states[page.id] !== state || state.value !== previous || identities[page.id] !== identity
                    }) {
                    layout.bitmap.recycle()
                    return@launch
                }
                if (pageLoader.isSensitive(page)) pageLoader.requireArchiveSession(page)
                else cache.put(renderedIdentity.key, layout.bitmap, previous.blocks, layout.overflow)
                val published = synchronized(statesLock) {
                    if (states[page.id] === state && state.value === previous && identities[page.id] === identity) {
                        state.value = previous.copy(rendered = layout.bitmap, overflow = layout.overflow)
                        identities[page.id] = renderedIdentity
                        true
                    } else false
                }
                if (!published) layout.bitmap.recycle()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _errors.tryEmit(error)
            }
        }
    }

    suspend fun clearAll() {
        synchronized(statesLock) {
            for (job in jobs.values) job.cancel()
            jobs.clear()
            identities.clear()
            for (state in states.values) state.value = PageTranslationState.Idle
        }
        cache.clearAll()
    }

    private suspend fun loadSourceBitmap(page: MangaPage): android.graphics.Bitmap {
        val uri = pageLoader.loadPage(page, force = false)
        if (pageLoader.isSensitive(page)) return pageLoader.decodeBitmap(uri)
        val ready = if (uri.isZipUri()) pageLoader.convertBimap(uri) else uri
        return runInterruptible(Dispatchers.IO) {
            BitmapDecoderCompat.decode(ready.toFile())
        }
    }
}
