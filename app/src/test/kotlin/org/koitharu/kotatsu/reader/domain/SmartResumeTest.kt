package org.koitharu.kotatsu.reader.domain

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.time.Instant

class SmartResumeTest {
    private fun chapter(id: Long) = MangaChapter(id, "chapter", id.toFloat(), 0, "/$id", null, 0, null, LocalMangaSource)
    private val saved = MangaHistory(Instant.EPOCH, Instant.EPOCH, 2, 0, 0, 1f, 2)

    @Test fun onlyAConfirmedSuccessorOfTheCompletedFormerLastChapterQualifies() {
        val chapters = listOf(chapter(1), chapter(2), chapter(3))
        assertEquals(3L, smartResumeChapter(saved, chapters, null)?.id)
        assertNull(smartResumeChapter(saved.copy(percent = .9f), chapters, null))
        assertNull(smartResumeChapter(saved, chapters.take(2), null))
        assertNull(smartResumeChapter(saved.copy(chapterId = 99), chapters, null))
        assertNull(smartResumeChapter(saved, listOf(chapter(2), chapter(1), chapter(3)), null))
    }

    @Test fun explicitUnreadOverridesLegacyCompletionAndReverseOrderUsesTheSameRule() {
        val chapters = listOf(chapter(1), chapter(2), chapter(3))
        assertNull(smartResumeChapter(saved, chapters, setOf(1)))
        assertNull(smartResumeChapter(saved, chapters, setOf(2, 3)))
        val reversed = listOf(chapter(3), chapter(2), chapter(1))
        assertEquals(1L, smartResumeChapter(saved, reversed, setOf(2))?.id)
    }

    @Test fun refreshedOverallPercentageDoesNotEraseTheSavedTerminalBoundary() {
        val refreshed = saved.copy(percent = 2f / 3, page = 9)
        val chapters = listOf(chapter(1), chapter(2), chapter(3))
        val verified = smartResumeAtSavedEnd(refreshed, 10, false)
        assertTrue(verified)
        assertEquals(3L, smartResumeChapter(refreshed, chapters, null, verified)?.id)
        assertNull(smartResumeChapter(refreshed, chapters, setOf(1), verified))
        assertNull(smartResumeChapter(refreshed.copy(chapterId = 99), chapters, null, verified))
        assertNull(smartResumeChapter(refreshed, chapters.take(2), null, verified))
        assertFalse(smartResumeAtSavedEnd(refreshed.copy(page = 8), 10, false))
        assertFalse(smartResumeAtSavedEnd(refreshed.copy(page = 10), 10, false))
        assertFalse(smartResumeAtSavedEnd(refreshed, 0, false))
        assertFalse(smartResumeAtSavedEnd(refreshed, null, false))
    }

    @Test fun textRequiresTheExactSavedEndAndInvalidPercentIsNotCompletion() {
        assertTrue(smartResumeAtSavedEnd(saved.copy(scroll = 10_000), null, true))
        assertFalse(smartResumeAtSavedEnd(saved.copy(scroll = 9_999), null, true))
        assertFalse(smartResumeAtSavedEnd(saved.copy(scroll = 10_001), null, true))
        val chapters = listOf(chapter(1), chapter(2), chapter(3))
        assertNull(smartResumeChapter(saved.copy(percent = Float.POSITIVE_INFINITY), chapters, null))
    }
}
