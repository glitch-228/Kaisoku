package org.koitharu.kotatsu.history.data

import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.findById
import kotlin.math.abs
import kotlin.math.ceil

internal fun HistoryEntity.recoverIfNeeded(manga: Manga): HistoryEntity {
    val chapters = manga.findRecoveryChapters(this)
    if (manga.isLocal || chapters.isNullOrEmpty() || chapters.findById(chapterId) != null) {
        return this
    }
    val newChapterIndex = estimateRecoveredChapterIndex(chapters.size) ?: return this
    val newChapterId = chapters.getOrNull(newChapterIndex)?.id ?: return this
    val newEntity = copy(
        chapterId = newChapterId,
        page = 0,
        scroll = 0f,
        percent = estimateRecoveredPercent(chapters.size),
        chaptersCount = chapters.size,
    )
    // This is only a best-effort position for opening the reader. Persist it after the reader
    // confirms a visible page; otherwise a failed load can replace valid history with a guess.
    return newEntity
}

/**
 * Pick the branch that most closely matches the chapter count stored on the existing history
 * row — that way "recovered" reads land on the same translation/language the user was reading,
 * even if other branches have since grown.
 */
private fun Manga.findRecoveryChapters(history: HistoryEntity): List<MangaChapter>? {
    val allChapters = chapters?.takeUnless { it.isEmpty() } ?: return null
    // An exact chapter wins even when another translation has a closer chapter count.
    if (allChapters.any { it.id == history.chapterId }) return allChapters
    val branches = allChapters.groupBy { it.branch }.values
    if (branches.size == 1) return branches.single()
    if (history.chaptersCount <= 0) return null
    val distance = branches.minOf { abs(it.size - history.chaptersCount) }
    return branches.singleOrNull { abs(it.size - history.chaptersCount) == distance }
}

private fun HistoryEntity.estimateRecoveredChapterIndex(newChaptersCount: Int): Int? {
    if (newChaptersCount <= 0 || !ReadingProgress.isValid(percent)) {
        return null
    }
    val referenceCount = chaptersCount.takeIf { it > 0 } ?: newChaptersCount
    val referenceIndex = if (ReadingProgress.isCompleted(percent)) {
        referenceCount - 1
    } else {
        ceil(percent.toDouble() * referenceCount).toInt() - 1
    }
    return referenceIndex.coerceIn(0, newChaptersCount - 1)
}

private fun HistoryEntity.estimateRecoveredPercent(newChaptersCount: Int): Float {
    if (chaptersCount <= 0 || newChaptersCount <= 0 || !ReadingProgress.isValid(percent)) {
        return percent
    }
    return (percent * chaptersCount / newChaptersCount).coerceIn(0f, 1f)
}
