package org.koitharu.kotatsu.download.ui.dialog

import androidx.collection.MutableLongLongMap
import org.junit.Assert.assertEquals
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.core.model.UnknownMangaSource

class ChaptersSelectMacroTest {
    @Test fun firstChaptersUseEachTitlesPreferredEdition() {
        val macro = ChaptersSelectMacro.FirstChapters(2, 3, mapOf(1L to "A", 2L to "B"))
        val chapters = listOf(chapter(10, "B"), chapter(11, "A"), chapter(12, "B"), chapter(13, "A"))
        assertEquals(setOf(11L, 13L), macro.getChaptersIds(1, chapters))
        assertEquals(setOf(10L, 12L), macro.getChaptersIds(2, chapters))
        assertEquals(setOf(10L), macro.copy(1).getChaptersIds(2, chapters))
    }

    @Test fun unnamedBranchIsAnExactBranchAndMissingTitleDoesNotSelectEverything() {
        val macro = ChaptersSelectMacro.FirstChapters(2, 3, mapOf(1L to null, 2L to "missing"))
        val chapters = listOf(chapter(10, "A"), chapter(11, null), chapter(12, null))
        assertEquals(setOf(11L, 12L), macro.getChaptersIds(1, chapters))
        assertEquals(emptySet<Long>(), macro.getChaptersIds(2, chapters))
        assertEquals(emptySet<Long>(), macro.getChaptersIds(3, chapters))
        assertEquals(emptySet<Long>(), macro.copy(0).getChaptersIds(1, chapters))
        assertEquals(emptySet<Long>(), macro.copy(-1).getChaptersIds(1, chapters))
    }

    @Test fun unreadStartsFromExactHistoryIdAndKeepsItsBranch() {
        val current = MutableLongLongMap().apply { set(1, 12) }
        val macro = ChaptersSelectMacro.UnreadChapters(3, 5, current, mapOf(1L to "A"))
        val chapters = listOf(chapter(10, "A"), chapter(11, "B"), chapter(12, "B"),
            chapter(13, "A"), chapter(14, "B"))
        assertEquals(setOf(12L, 14L), macro.getChaptersIds(1, chapters))
        assertEquals(setOf(12L), macro.copy(1).getChaptersIds(1, chapters))
        assertEquals(emptySet<Long>(), macro.copy(0).getChaptersIds(1, chapters))
    }

    @Test fun unreadWithoutHistoryUsesItsOwnPreferredBranch() {
        val macro = ChaptersSelectMacro.UnreadChapters(1, 5, MutableLongLongMap(), mapOf(2L to null))
        val chapters = listOf(chapter(10, "A"), chapter(11, null))
        assertEquals(setOf(11L), macro.getChaptersIds(2, chapters))
        assertEquals(emptySet<Long>(), macro.getChaptersIds(3, chapters))
        assertEquals(emptySet<Long>(), macro.getChaptersIds(2, emptyList()))
    }

    @Test fun missingHistoryIdDoesNotSilentlyChooseAnotherEdition() {
        val current = MutableLongLongMap().apply { set(1, 99) }
        val macro = ChaptersSelectMacro.UnreadChapters(3, 5, current, mapOf(1L to "A"))
        assertEquals(emptySet<Long>(), macro.getChaptersIds(1, listOf(chapter(10, "A"))))
    }

    private fun chapter(id: Long, branch: String?) = MangaChapter(
        id = id, title = null, number = id.toFloat(), volume = 0, url = "/chapter/$id", scanlator = null,
        uploadDate = 0, branch = branch, source = UnknownMangaSource,
    )
}
