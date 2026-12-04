package org.koitharu.kotatsu.core.parser.novel

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class NovelChapterPagesTest {
    @Test fun outOfOrderNetworkCompletionKeepsChapterOrderAndOnlyTwoPagesInFlight() = runBlocking {
        val chapters = mutableListOf(1)
        val requested = mutableListOf<Int>()
        val second = CompletableDeferred<Unit>()
        appendNovelChapterPages(chapters, 5) { page ->
            requested += page
            if (page == 2) second.await()
            if (page == 3) second.complete(Unit)
            if (page == 4) assertEquals(listOf(1, 2, 3), chapters)
            listOf(page)
        }
        assertEquals(listOf(1, 2, 3, 4, 5), chapters)
        assertEquals(listOf(2, 3, 4, 5), requested)
    }

    @Test fun overBudgetAndFailedPagesDoNotStartLaterBatches() = runBlocking {
        val chapters = MutableList(MAX_NOVEL_CHAPTERS) { 1 }
        val requested = mutableListOf<Int>()
        try {
            appendNovelChapterPages(chapters, 10) { page -> requested += page; listOf(page) }
            fail("Oversized TOC")
        } catch (_: IllegalArgumentException) { }
        assertEquals(setOf(2, 3), requested.toSet())
        assertEquals(MAX_NOVEL_CHAPTERS, chapters.size)
        requested.clear()
        try {
            appendNovelChapterPages(mutableListOf(1), 10) { page ->
                requested += page
                if (page == 2) error("Request failed")
                listOf(page)
            }
            fail("Failed TOC")
        } catch (_: IllegalStateException) { }
        assertTrue(requested.all { it in 2..3 })
    }

    @Test fun cancellationReleasesBothRequestsAndOnePageNeedsNoFurtherFetch() = runBlocking {
        var active = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            appendNovelChapterPages(mutableListOf(1), 10) {
                active++
                try { awaitCancellation() } finally { active-- }
            }
        }
        yield()
        assertEquals(2, active)
        job.cancelAndJoin()
        assertEquals(0, active)
        appendNovelChapterPages(mutableListOf(1), 1) { error("No request expected") }
    }
}
