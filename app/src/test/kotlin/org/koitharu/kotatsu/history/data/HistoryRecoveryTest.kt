package org.koitharu.kotatsu.history.data

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.*

class HistoryRecoveryTest {
    @Test fun exactChapterWinsOverAnotherBranchWithCloserLength() {
        val history = history(chapterId = 12, chaptersCount = 1)
        assertEquals(history, history.recoverIfNeeded(manga(listOf(chapter(11), chapter(12), chapter(22, "other")))))
    }

    @Test fun replacedChapterStartsAtPageOneWithoutChangingStoredHistory() {
        val history = history(chapterId = 99, chaptersCount = 2)
        val recovered = history.recoverIfNeeded(manga(listOf(chapter(11), chapter(12))))
        assertEquals(11L, recovered.chapterId)
        assertEquals(0, recovered.page)
        assertEquals(0f, recovered.scroll)
        assertEquals(23, history.page)
        assertEquals(history.updatedAt, recovered.updatedAt)
        assertEquals(history.createdAt, recovered.createdAt)
    }

    @Test fun equallySizedTranslationsRemainUnresolved() {
        val history = history(chapterId = 99, chaptersCount = 1)
        assertEquals(history, history.recoverIfNeeded(manga(listOf(chapter(11), chapter(22, "other")))))
    }

    @Test fun unknownBranchCountsRemainUnresolvedAcrossTranslations() {
        val history = history(chapterId = 99, chaptersCount = 0)
        assertEquals(history, history.recoverIfNeeded(manga(listOf(chapter(11), chapter(22, "other")))))
    }

    @Test fun invalidProgressAndMissingListsDoNotInventAChapter() {
        for (percent in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f, 2f)) {
            val history = history(99, 2).copy(percent = percent)
            assertEquals(history, history.recoverIfNeeded(manga(listOf(chapter(11), chapter(12)))))
        }
        val history = history(99, 2)
        assertEquals(history, history.recoverIfNeeded(manga(emptyList())))
    }

    @Test fun completedHistoryRecoversLastChapterAndClearsPageOffset() {
        val recovered = history(99, 2).copy(percent = 1f).recoverIfNeeded(manga(listOf(chapter(11), chapter(12))))
        assertEquals(12L, recovered.chapterId)
        assertEquals(0, recovered.page)
    }

    private fun history(chapterId: Long, chaptersCount: Int) = HistoryEntity(
        mangaId = 1, createdAt = 123, updatedAt = 456, chapterId = chapterId,
        page = 23, scroll = 800f, percent = .5f, deletedAt = 0, chaptersCount = chaptersCount,
    )

    private fun chapter(id: Long, branch: String? = null) = MangaChapter(
        id = id, title = "Chapter", number = id.toFloat(), volume = 0, url = "/chapter/$id",
        scanlator = null, uploadDate = 0, branch = branch, source = MangaParserSource.READMANGA_RU,
    )

    private fun manga(chapters: List<MangaChapter>) = Manga(
        id = 1, title = "Saved", altTitles = emptySet(), url = "/saved", publicUrl = "https://fixture.test/saved",
        rating = RATING_UNKNOWN, contentRating = null, coverUrl = null, tags = emptySet(), state = null,
        authors = emptySet(), chapters = chapters, source = MangaParserSource.READMANGA_RU,
    )
}
