package org.koitharu.kotatsu.reader.ui.pager.doublepage

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.core.view.children
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ReaderAnimation
import org.koitharu.kotatsu.core.ui.list.lifecycle.RecyclerViewLifecycleDispatcher
import org.koitharu.kotatsu.core.util.ext.firstVisibleItemPosition
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.resetTransformations
import org.koitharu.kotatsu.databinding.FragmentReaderDoubleBinding
import org.koitharu.kotatsu.reader.domain.indexOfPosition
import org.koitharu.kotatsu.reader.domain.PageLoader
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.reader.ui.config.ReaderZoomScope
import org.koitharu.kotatsu.reader.ui.pager.BaseReaderAdapter
import org.koitharu.kotatsu.reader.ui.pager.BaseReaderFragment
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage
import javax.inject.Inject
import kotlin.math.absoluteValue

@AndroidEntryPoint
open class DoubleReaderFragment : BaseReaderFragment<FragmentReaderDoubleBinding>() {

    @Inject
    lateinit var networkState: NetworkState

    @Inject
    lateinit var pageLoader: PageLoader

    @Inject
    lateinit var settings: AppSettings

    private var recyclerLifecycleDispatcher: RecyclerViewLifecycleDispatcher? = null
    protected var positionMap: IntArray = IntArray(0)
        private set
    protected var originalPageCount: Int = 0
        private set

    override fun onCreateViewBinding(
        inflater: LayoutInflater,
        container: ViewGroup?,
    ) = FragmentReaderDoubleBinding.inflate(inflater, container, false)

    override fun onViewBindingCreated(
        binding: FragmentReaderDoubleBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onViewBindingCreated(binding, savedInstanceState)
        val memory = viewModel.readerSettingsProducer.zoomMemory
        memory.get(ReaderZoomScope.DOUBLE)?.coerceIn(1f, 2.5f)?.let { binding.frame.zoom = it }
        binding.frame.onUserZoomChanged = { zoom ->
            if (viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                memory.record(ReaderZoomScope.DOUBLE, zoom)
            }
        }
        with(binding.recyclerView) {
            clipChildren = false
            clipToPadding = false
            adapter = readerAdapter
            recyclerLifecycleDispatcher = RecyclerViewLifecycleDispatcher().also {
                addOnScrollListener(it)
            }
            addOnScrollListener(PageScrollListener())
            DoublePageSnapHelper(settings).attachToRecyclerView(this)
        }
        viewModel.pageAnimation.observe(viewLifecycleOwner) {
            binding.recyclerView.scrollBy(0, 0)
        }
    }

    override fun onDestroyView() {
        requireViewBinding().frame.onUserZoomChanged = null
        repackPending = false
        recyclerLifecycleDispatcher = null
        requireViewBinding().recyclerView.adapter = null
        super.onDestroyView()
    }

    private val wide = HashSet<ReaderPage>()
    private val layoutRevision = kotlinx.coroutines.flow.MutableStateFlow(0)
    private var repackPending = false

    override fun readerContent() = kotlinx.coroutines.flow.combine(viewModel.content, layoutRevision) { content, revision ->
        // Repacking an already displayed generation must anchor the current page, not replay its initial jump.
        if (revision > 0 && readerAdapter?.hasItems == true && adapterContentGeneration == content.generation) {
            content.copy(state = null, forceStateRestore = false)
        } else content
    }

    private fun onWide(page: ReaderPage, index: Int): Boolean {
        if (!settings.fitWideSpreads || index < 0 || viewBinding == null) return false
        if (wide.add(page) && !repackPending) {
            repackPending = true
            viewBinding?.recyclerView?.post {
                repackPending = false
                if (viewBinding != null) layoutRevision.value++
            }
        }
        // Wait for the partner to be a spacer. A decoded image must never mask a real page.
        val adapter = readerAdapter ?: return false
        return adapter.getItemOrNull(index xor 1)?.index == -1
    }

    override fun adapterPages(pages: List<ReaderPage>): List<ReaderPage> =
        pages.padForDoublePage(settings.isReaderDoubleCoverPage, wide)

    override suspend fun onPagesChanged(pages: List<ReaderPage>, pendingState: ReaderState?) = coroutineScope {
        if (!settings.fitWideSpreads) wide.clear()
        else if (wide.isNotEmpty()) wide.retainAll(pages.toHashSet())
        originalPageCount = pages.size
        val paddedPages = adapterPages(pages)
        positionMap = IntArray(paddedPages.size)
        var originalIndex = 0
        for (i in paddedPages.indices) {
            if (paddedPages[i].index < 0) {
                positionMap[i] = -1
            } else {
                positionMap[i] = originalIndex++
            }
        }
        val items = launch {
            requireAdapter().setItems(paddedPages)
            yield()
            viewBinding?.recyclerView?.let { rv ->
                recyclerLifecycleDispatcher?.invalidate(rv)
                if (wide.isNotEmpty()) rv.doOnLayout {
                    for (i in 0 until rv.childCount) {
                        (rv.getChildViewHolder(rv.getChildAt(i)) as? DoublePageHolder)?.updatePairPosition()
                    }
                }
            }
        }
        if (pendingState != null) {
            var position = paddedPages.indexOfPosition(pendingState.chapterId, pendingState.page) ?: -1
            items.join()
            if (position != -1) {
                position = position.toPagePosition()
                with(requireViewBinding().recyclerView) {
                    firstVisibleItemPosition = position
                    awaitReaderLayout()
                }
                notifyPageChanged(position, position + 1)
            } else {
                Snackbar.make(requireView(), R.string.not_found_404, Snackbar.LENGTH_SHORT)
                    .show()
            }
        } else {
            items.join()
        }
    }

    override fun onCreateAdapter() = DoublePagesAdapter(
        onWide = ::onWide,
        lifecycleOwner = viewLifecycleOwner,
        loader = pageLoader,
        readerSettingsProducer = viewModel.readerSettingsProducer,
        networkState = networkState,
        exceptionResolver = exceptionResolver,
    )

    override fun onZoomIn() {
        viewBinding?.frame?.onZoomIn()
    }

    override fun onZoomOut() {
        viewBinding?.frame?.onZoomOut()
    }

    override fun switchPageBy(delta: Int) {
        if (delta.absoluteValue > 1 || !isAnimationEnabled()) {
            val lm = viewBinding?.recyclerView?.layoutManager as? LinearLayoutManager ?: return
            val offset = (getCurrentItem() + delta * 2).coerceIn(0, (positionMap.size - 1).coerceAtLeast(0))
            lm.scrollToPositionWithOffset(offset.toPagePosition(), 0)
            return
        }
        val rv = viewBinding?.recyclerView ?: return
        val distance = rv.width * delta
        rv.smoothScrollBy(distance, 0, AccelerateDecelerateInterpolator())
    }

    override fun switchPageTo(position: Int, smooth: Boolean) {
        val lm = viewBinding?.recyclerView?.layoutManager as? LinearLayoutManager ?: return
        val targetPosition = positionMap.indexOf(position).takeIf { it >= 0 } ?: position.toPagePosition()
        lm.scrollToPositionWithOffset(targetPosition.toPagePosition(), 0)
    }

    override fun getCurrentState(): ReaderState? = viewBinding?.run {
        val adapter = recyclerView.adapter as? BaseReaderAdapter<*>
        val currentPosition = getCurrentItem()
        val page = sequenceOf(
            currentPosition,
            currentPosition + 1,
            currentPosition - 1,
        ).mapNotNull { position ->
            adapter?.getItemOrNull(position)?.takeIf { it.index >= 0 }
        }.firstOrNull() ?: return@run null
        ReaderState(
            chapterId = page.chapterId,
            page = page.index,
            scroll = 0,
        )
    }

    protected open fun notifyPageChanged(lowerPos: Int, upperPos: Int) {
        val originalLower = positionMap.getOrElse(lowerPos) { -1 }
        val originalUpper = positionMap.getOrElse(upperPos) { -1 }
        val lower = if (originalLower >= 0) originalLower else originalUpper
        val upper = if (originalUpper >= 0) originalUpper else originalLower
        if (lower >= 0) {
            viewModel.onCurrentPageChanged(
                lower,
                upper.coerceAtLeast(lower),
                contentGeneration = adapterContentGeneration,
            )
        }
    }

    private fun getCurrentItem() = (requireViewBinding().recyclerView.layoutManager as LinearLayoutManager)
        .findFirstCompletelyVisibleItemPosition().toPagePosition()

    private fun Int.toPagePosition() = this and 1.inv()

    private inner class PageScrollListener : RecyclerView.OnScrollListener() {

        private var firstPos = RecyclerView.NO_POSITION
        private var lastPos = RecyclerView.NO_POSITION

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            super.onScrolled(recyclerView, dx, dy)
            val lm = recyclerView.layoutManager as? LinearLayoutManager ?: run {
                firstPos = RecyclerView.NO_POSITION
                lastPos = RecyclerView.NO_POSITION
                return
            }
            val newFirstPos = lm.findFirstVisibleItemPosition()
            val newLastPos = lm.findLastVisibleItemPosition()
            applyPageAnimation(recyclerView, lm, newFirstPos)
            if (newFirstPos != firstPos || newLastPos != lastPos) {
                firstPos = newFirstPos
                lastPos = newLastPos
                notifyPageChanged(newFirstPos, newLastPos)
            }
        }

        private fun applyPageAnimation(
            recyclerView: RecyclerView,
            layoutManager: LinearLayoutManager,
            firstVisiblePosition: Int,
        ) {
            if (!isAnimationEnabled() || viewModel.pageAnimation.value != ReaderAnimation.ADVANCED) {
                recyclerView.children.forEach { it.resetTransformations() }
                return
            }
            if (firstVisiblePosition == RecyclerView.NO_POSITION) return
            val width = recyclerView.width.toFloat()
            val start = firstVisiblePosition.toPagePosition()
            val left = layoutManager.findViewByPosition(start) ?: return
            val offset = -left.left
            if (width <= 0f || offset == 0) {
                recyclerView.children.forEach { it.resetTransformations() }
                return
            }
            val fraction = (offset / width).coerceIn(0f, 1f)
            val half = width / 2f
            recyclerView.children.forEach { child ->
                when (recyclerView.getChildAdapterPosition(child)) {
                    start -> {
                        child.translationX = offset.toFloat()
                        child.translationZ = 0f
                        child.rotationY = 0f
                        child.alpha = 1f
                    }
                    start + 1 -> {
                        child.translationX = half - child.left
                        child.pivotX = 0f
                        child.pivotY = child.height / 2f
                        child.cameraDistance = 20_000f
                        child.translationZ = 3f
                        child.rotationY = -180f * fraction
                        child.alpha = if (fraction < 0.5f) 1f else 0f
                    }
                    start + 2 -> {
                        child.translationX = -child.left.toFloat()
                        child.pivotX = child.width.toFloat()
                        child.pivotY = child.height / 2f
                        child.cameraDistance = 20_000f
                        child.translationZ = 3f
                        child.rotationY = 180f * (1f - fraction)
                        child.alpha = if (fraction >= 0.5f) 1f else 0f
                    }
                    start + 3 -> {
                        child.translationX = half - child.left
                        child.translationZ = 0f
                        child.rotationY = 0f
                        child.alpha = 1f
                    }
                    else -> child.resetTransformations()
                }
            }
        }
    }
}
