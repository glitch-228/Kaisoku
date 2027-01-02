package org.koitharu.kotatsu.search.ui.multi

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource

class SearchCardMergeTest {

    @Test
    fun lateDirectResultsKeepTheResolvedCardAndAddIndependentTitles() {
        val resolved = card(1, "/one")
        val directCopy = card(1, "/one")
        val other = card(2, "/two")
        val result = mergeSearchCards(listOf(resolved), listOf(directCopy, other))
        assertEquals(2, result.size)
        assertSame(resolved, result[0])
        assertSame(other, result[1])
        assertEquals(result, mergeSearchCards(result, listOf(directCopy)))
    }

    @Test
    fun exactSourceUrlDeduplicatesAliasesWithoutMergingDifferentEditionsByTitle() {
        val first = card(1, "/one")
        val alias = card(20, "/one")
        val edition = card(2, "/another-edition")
        val foreign = card(1, "/one", UnknownMangaSource)
        assertEquals(listOf(first, edition, foreign), mergeSearchCards(listOf(first), listOf(alias, edition, foreign)))
    }

    private fun card(id: Long, path: String, source: MangaSource = LocalMangaSource) = MangaGridModel(
        Manga(id, "Same visible title", emptySet(), path, "https://source.invalid$path", -1f,
            null, null, emptySet(), null, emptySet(), source = source),
        null, 0, null, false, false,
    )
}
