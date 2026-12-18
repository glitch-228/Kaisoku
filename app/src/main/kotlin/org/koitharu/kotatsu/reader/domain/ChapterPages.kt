package org.koitharu.kotatsu.reader.domain

import androidx.collection.LongSparseArray
import androidx.collection.contains
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage

class ChapterPages private constructor(private val pages: ArrayDeque<ReaderPage>) : List<ReaderPage> by pages {

	// map chapterId to index in pages deque
	private val indices = LongSparseArray<IntRange>()

	constructor() : this(ArrayDeque())

	val chaptersSize: Int
		get() = indices.size()

	@Synchronized
	fun removeFirst() {
		if (pages.isEmpty()) return
		val chapterId = pages.first().chapterId
		indices.remove(chapterId)
		var delta = 0
		while (pages.isNotEmpty() && pages.first().chapterId == chapterId) {
			pages.removeFirst()
			delta--
		}
		shiftIndices(delta)
	}

	@Synchronized
	fun removeLast() {
		if (pages.isEmpty()) return
		val chapterId = pages.last().chapterId
		indices.remove(chapterId)
		while (pages.isNotEmpty() && pages.last().chapterId == chapterId) {
			pages.removeLast()
		}
	}

	@Synchronized
	fun addLast(id: Long, newPages: List<ReaderPage>): Boolean {
		if (newPages.isEmpty() || id in indices) {
			return false
		}
		indices.put(id, pages.size until (pages.size + newPages.size))
		pages.addAll(newPages)
		return true
	}

	@Synchronized
	fun addFirst(id: Long, newPages: List<ReaderPage>): Boolean {
		if (newPages.isEmpty() || id in indices) {
			return false
		}
		shiftIndices(newPages.size)
		indices.put(id, newPages.indices)
		pages.addAll(0, newPages)
		return true
	}

	@Synchronized
	fun clear() {
		indices.clear()
		pages.clear()
	}

	/** Use the visible snapshot even if an interrupted preload already changed this buffer. */
	@Synchronized
	fun retainVisibleChapter(chapterId: Long, visiblePages: List<ReaderPage>) {
		require(visiblePages.isNotEmpty() && visiblePages.all { it.chapterId == chapterId })
		val snapshot = visiblePages.toList()
		clear()
		addLast(chapterId, snapshot)
	}

	fun size(id: Long) = indices[id]?.run {
		endInclusive - start + 1
	} ?: 0

	/** Keep a useful page window when short chapters sit between long ones. */
	@Synchronized
	fun trim(fromStart: Boolean, minRemainingPages: Int) {
		require(minRemainingPages >= 0)
		var removedPages = 0
		val removedChapters = ArrayList<Long>()
		while (chaptersSize - removedChapters.size > 1) {
			val edge = if (fromStart) removedPages else pages.lastIndex - removedPages
			val chapterId = pages[edge].chapterId
			val chapterSize = size(chapterId)
			if (pages.size - removedPages - chapterSize < minRemainingPages) break
			removedChapters.add(chapterId)
			removedPages += chapterSize
		}
		if (removedPages == 0) return
		removedChapters.forEach(indices::remove)
		repeat(removedPages) {
			if (fromStart) pages.removeFirst() else pages.removeLast()
		}
		// Reindex once for the whole trim, rather than once per short chapter.
		if (fromStart) shiftIndices(-removedPages)
	}

	fun subList(id: Long): List<ReaderPage> {
		val range = indices[id] ?: return emptyList()
		return pages.subList(range.first, range.last + 1)
	}

	operator fun contains(chapterId: Long) = chapterId in indices

	private fun shiftIndices(delta: Int) {
		for (i in 0 until indices.size()) {
			val range = indices.valueAt(i)
			indices.setValueAt(i, range + delta)
		}
	}

	private operator fun IntRange.plus(delta: Int): IntRange {
		return IntRange(start + delta, endInclusive + delta)
	}
}
