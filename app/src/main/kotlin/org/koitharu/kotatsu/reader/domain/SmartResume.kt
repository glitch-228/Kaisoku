package org.koitharu.kotatsu.reader.domain

import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.parsers.model.MangaChapter

/** Order is the source's effective reading order. An exact identity is required. */
internal fun smartResumeChapter(
    history: MangaHistory,
    chapters: List<MangaChapter>,
    explicitlyRead: Set<Long>?,
    verifiedSavedEnd: Boolean = false,
): MangaChapter? {
    if (history.chaptersCount <= 0 || chapters.size <= history.chaptersCount) return null
    val position = chapters.indexOfFirst { it.id == history.chapterId }
    if (position != history.chaptersCount - 1) return null
    val completed = explicitlyRead?.contains(history.chapterId) ?: (history.percent == 1f || verifiedSavedEnd)
    if (!completed) return null
    return chapters.getOrNull(position + 1)?.takeUnless { explicitlyRead?.contains(it.id) == true }
}

/** Use the saved boundary, never a clamped position or an estimated overall percentage. */
internal fun smartResumeAtSavedEnd(history: MangaHistory, pagesCount: Int?, isText: Boolean): Boolean =
    if (isText) history.scroll == 10_000 else pagesCount != null && pagesCount > 0 && history.page == pagesCount - 1
