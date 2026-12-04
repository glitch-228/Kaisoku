package org.koitharu.kotatsu.local.data.output

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DirectoryOutputAccessTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun anOpenWriterPreventsDestructiveEditsEvenThroughACanonicalAlias() = runBlocking {
        val root = temporary.newFolder()
        DirectoryOutputAccess.open(root) { "writer" }.use { writer ->
            DirectoryOutputAccess.open(File(root, ".")) { "deleter" }.use { deletion ->
                try { deletion.deleting { fail("Must not mutate files") }; fail("Open downloader") }
                catch (_: IllegalStateException) { }
                writer.close()
                writer.close()
                assertEquals("deleted", deletion.deleting { "deleted" })
            }
        }
        DirectoryOutputAccess.open(root) { 1 }.use { assertEquals(1, it.deleting { it.value }) }
    }

    @Test fun newWritersAreRejectedDuringDeletionAndCancellationReleasesTheExclusion() = runBlocking {
        val root = temporary.newFolder()
        DirectoryOutputAccess.open(root) { 1 }.use { deletion ->
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                deletion.deleting { awaitCancellation() }
            }
            var creationRan = false
            try { DirectoryOutputAccess.open(root) { creationRan = true }; fail("Deletion is active") }
            catch (_: IllegalStateException) { }
            assertFalse(creationRan)
            DirectoryOutputAccess.open(temporary.newFolder()) { 2 }.use { assertEquals(2, it.value) }
            job.cancelAndJoin()
            DirectoryOutputAccess.open(root) { 3 }.use { assertEquals(3, it.value) }
        }
    }

    @Test fun failedConstructionAndRepeatedCloseDoNotLeaveRegistrations() = runBlocking {
        val root = temporary.newFolder()
        try { DirectoryOutputAccess.open<Int>(root) { error("Fixture construction failed") }; fail() }
        catch (_: IllegalStateException) { }
        val entry = DirectoryOutputAccess.open(root) { 1 }
        assertEquals(1, entry.deleting { entry.value })
        entry.close()
        entry.close()
        try { entry.checkOpen(); fail("Closed entry") } catch (_: IllegalStateException) { }
        DirectoryOutputAccess.open(root) { 2 }.use { assertEquals(2, it.deleting { it.value }) }
    }

    @Test fun closingAnEntryDoesNotReleaseItsStillRunningDestructiveSection() = runBlocking {
        val root = temporary.newFolder()
        val entry = DirectoryOutputAccess.open(root) { 1 }
        entry.deleting {
            entry.close()
            try { DirectoryOutputAccess.open(root) { 2 }; fail("The deletion still owns this root") }
            catch (_: IllegalStateException) { }
        }
        DirectoryOutputAccess.open(root) { 3 }.use { assertEquals(3, it.deleting { it.value }) }
    }
}
