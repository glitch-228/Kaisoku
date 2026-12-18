package org.koitharu.kotatsu.list.ui.adapter

import android.view.View
import androidx.core.view.doOnPreDraw
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.list.domain.LIBRARY_BLOCK
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.domain.libraryWindow
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable

/** Decorate visible library rows without submitting a new full list on scroll. */
internal class LibraryWindow(
    private val recycler: RecyclerView,
    private val adapter: MangaListAdapter,
    private val scope: CoroutineScope,
    private val mapper: MangaListMapper,
    private val model: MangaListViewModel,
) : RecyclerView.OnScrollListener(), View.OnAttachStateChangeListener {
    private var awaitingLayout = false
    private var requested = IntRange.EMPTY
    private var job: Job? = null
    private var details = emptyMap<Int, MangaListModel>()
    val rows = object : AbstractList<ListModel>() {
        override val size get() = adapter.itemCount
        override fun get(index: Int): ListModel = details[index] ?: adapter.items[index]
    }

    fun hasRow(position: Int) = position in details

    init {
        recycler.addOnScrollListener(this)
        recycler.addOnAttachStateChangeListener(this)
        adapter.addListListener { _, _ ->
            details = emptyMap()
            invalidate()
        }
        scope.launch { model.libraryRevision.collect { invalidate() } }
    }

    override fun onViewDetachedFromWindow(v: View) {
        // OneShotPreDrawListener removes itself on detach, even if the frame never ran.
        awaitingLayout = false
    }

    override fun onViewAttachedToWindow(v: View) {
        if (requested.isEmpty()) invalidate()
    }

    private fun invalidate() {
        job?.cancel()
        requested = IntRange.EMPTY
        // The differ may commit while a tab is hidden, before any cover has a position.
        // Wait for this list's layout, including restored scroll positions and headers.
        if (awaitingLayout || adapter.itemCount <= LIBRARY_BLOCK) return
        awaitingLayout = true
        recycler.doOnPreDraw {
            awaitingLayout = false
            refresh()
        }
        recycler.postInvalidateOnAnimation()
    }

    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
        if (recyclerView.scrollState != RecyclerView.SCROLL_STATE_SETTLING) refresh()
    }

    override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
        if (newState == RecyclerView.SCROLL_STATE_IDLE) refresh()
    }

    private fun refresh() {
        val original = adapter.items
        if (awaitingLayout || original.size <= LIBRARY_BLOCK || recycler.childCount == 0) return
        // Disappearing loading/placeholder views can still be the first or last physical child.
        val layout = recycler.layoutManager as? LinearLayoutManager ?: return
        val first = layout.findFirstVisibleItemPosition()
        val last = layout.findLastVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION || last == RecyclerView.NO_POSITION) return
        val range = libraryWindow(minOf(first, last), maxOf(first, last), original.size)
        if (range == requested || range.isEmpty()) return
        requested = range
        job?.cancel()
        val mode = model.listMode.value
        job = scope.launch {
            val indices = range.filter { original[it] is MangaListModel }
            val flags = if (model.omitFavoriteBadge) MangaListMapper.NO_FAVORITE else MangaListMapper.DEFAULTS
            val enriched = runCatchingCancellable {
                withContext(Dispatchers.Default) {
                    val titles = indices.map { (original[it] as MangaListModel).manga }
                    mapper.toListModelList(titles, mode, flags)
                }
            }.getOrNull() ?: run {
                requested = IntRange.EMPTY
                return@launch
            }
            if (adapter.items !== original || model.listMode.value != mode || requested != range) return@launch
            val previous = details
            if (indices.indices.any { enriched[it].javaClass != original[indices[it]].javaClass }) return@launch
            details = indices.zip(enriched).toMap()
            for ((position, row) in details) {
                if (row != (previous[position] ?: original[position])) adapter.notifyItemChanged(position)
            }
        }
    }
}
