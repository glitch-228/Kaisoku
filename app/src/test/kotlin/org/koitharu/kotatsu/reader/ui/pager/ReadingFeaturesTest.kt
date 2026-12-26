package org.koitharu.kotatsu.reader.ui.pager

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.download.ui.worker.ChapterAdmission
import org.koitharu.kotatsu.download.ui.worker.DownloadChapterQueue
import org.koitharu.kotatsu.list.domain.ListFilterOption.Macro
import org.koitharu.kotatsu.list.domain.normalizeListFilters
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import org.koitharu.kotatsu.reader.ui.pager.doublepage.padForDoublePage

class ReadingFeaturesTest {
    @Test fun spreadsPreserveEveryPageAndNeverHideANeighbor() {
        for (size in 1..8) for (cover in listOf(false, true)) for (rtl in listOf(false, true)) {
            val pages = List(size) { i -> ReaderPage(i.toLong(), "/$i", null,
                if (i < 4) 1L else 2L, i % 4, MangaParserSource.READMANGA_RU) }
            for (mask in 0 until (1 shl size)) {
                val wide = pages.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
                val layout = pages.padForDoublePage(cover, wide).let { if (rtl) it.reversed() else it }
                assertEquals(if (rtl) pages.reversed() else pages, layout.filter { it.index >= 0 })
                assertEquals(0, layout.size % 2)
                for ((left, right) in layout.chunked(2)) {
                    assertEquals(left.chapterId, right.chapterId)
                    assertTrue(left.index >= 0 || right.index >= 0)
                    if (left in wide) assertEquals(-1, right.index)
                    if (right in wide) assertEquals(-1, left.index)
                }
            }
        }
    }

    @Test fun releasingAChapterAllowsTheNextTaskAndOnlyOneReadmission() = runBlocking {
        val queue = DownloadChapterQueue { 1 }
        var admissions = 0
        val gate = ChapterAdmission { queue.acquire().also { admissions++ } }
        gate.begin()
        gate.release()
        queue.acquire().close()
        List(4) { async { gate.resume() } }.awaitAll()
        assertEquals(2, admissions)
        gate.finish()
        gate.resume()
        queue.acquire().close()
        assertEquals(2, admissions)
    }

    @Test fun typeFiltersAreExclusiveButKeepOtherConstraints() {
        assertEquals(setOf(Macro.NOVELS, Macro.UNREAD),
            normalizeListFilters(listOf(Macro.COMICS, Macro.UNREAD, Macro.NOVELS)))
        assertEquals(setOf(Macro.COMICS), normalizeListFilters(listOf(Macro.NOVELS, Macro.COMICS)))
    }

    @Test fun guidedReadingDoesNotJoinDiagonalOrSeparatedBubbles() {
        val a = BubbleBounds(0, 0, 100, 100)
        assertTrue(connected(a, BubbleBounds(15, 99, 95, 190)))
        assertFalse(connected(a, BubbleBounds(97, 99, 191, 170)))
        assertFalse(connected(a, BubbleBounds(0, 120, 100, 220)))
    }
}
