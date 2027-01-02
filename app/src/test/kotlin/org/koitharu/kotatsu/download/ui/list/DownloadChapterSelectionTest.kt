package org.koitharu.kotatsu.download.ui.list

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.download.ui.worker.DownloadSelectionStore
import org.koitharu.kotatsu.download.ui.worker.DownloadSelectionException
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import java.util.UUID

class DownloadChapterSelectionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun missingOrCorruptPayloadDoesNotCrashOrExpandTheDownloadsRow() = runBlocking {
        val store = DownloadSelectionStore(folder.root)
        val owner = UUID.randomUUID()
        val input = task(LongArray(15_000) { it.toLong() }).toData(store, owner)
        folder.root.walkTopDown().first { it.extension == "bin" }.writeBytes(byteArrayOf(1))
        assertEquals(emptySet<Long>(), downloadChapterSelection { DownloadTask.fromData(input, store, owner) })
        store.delete(owner)
        assertEquals(emptySet<Long>(), downloadChapterSelection { DownloadTask.fromData(input, store, owner) })
    }

    @Test fun onlyAnActualWholeTitleRequestShowsAllChapters() = runBlocking {
        assertNull(downloadChapterSelection { task(null) })
        assertEquals(emptySet<Long>(), downloadChapterSelection { null })
        assertEquals(emptySet<Long>(), downloadChapterSelection { task(longArrayOf()) })
        assertEquals(setOf(7L, 9L), downloadChapterSelection { task(longArrayOf(7, 9)) })
    }

    @Test fun aMissingInlineSelectionIsAlsoUnavailableToTheListObserver() = runBlocking {
        val damaged = androidx.work.Data.Builder().putLong("manga_id", 1)
            .putBoolean("explicit_chapters", true).build()
        assertEquals(emptySet<Long>(), downloadChapterSelection { DownloadTask(damaged) })
    }

    @Test fun cancellationStillCancelsTheObserver() = runBlocking {
        try {
            downloadChapterSelection { throw CancellationException("cancelled") }
            fail("cancellation swallowed")
        } catch (_: CancellationException) {
            // Expected: closing the screen cancels its database/selection work.
        }
    }

    @Test fun aCancelledDiskReadCannotResumeTheObserverWithAnEmptySelection() = runBlocking {
        var resumed = false
        val child = launch {
            downloadChapterSelection {
                currentCoroutineContext().cancel()
                throw DownloadSelectionException()
            }
            resumed = true
        }
        child.join()
        assertTrue(child.isCancelled)
        assertFalse(resumed)
    }

    private fun task(ids: LongArray?) = DownloadTask(
        mangaId = 1, isPaused = false, isSilent = false, chaptersIds = ids,
        destination = null, format = null, allowMeteredNetwork = false,
    )
}
