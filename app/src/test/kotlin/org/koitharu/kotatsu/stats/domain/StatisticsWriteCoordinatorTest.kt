package org.koitharu.kotatsu.stats.domain

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class StatisticsWriteCoordinatorTest {
    @Test fun migrationWaitsForTheRegisteredTitleWithoutCancellingItsFinalWrite() = runBlocking {
        val writes = StatisticsWriteCoordinator()
        val commit = Job()
        writes.register(1, commit)
        val migration = async(start = CoroutineStart.UNDISPATCHED) { writes.awaitPending(1) }
        assertFalse(migration.isCompleted)
        writes.awaitPending(2)
        assertTrue(commit.isActive)
        commit.complete()
        migration.await()
    }

    @Test fun cancellingMigrationDoesNotCancelAnAlreadyQueuedStatisticsWrite() = runBlocking {
        val writes = StatisticsWriteCoordinator()
        val commit = Job()
        writes.register(1, commit)
        val migration = async(start = CoroutineStart.UNDISPATCHED) { writes.awaitPending(1) }
        migration.cancelAndJoin()
        assertTrue(commit.isActive)
        commit.complete()
        writes.awaitPending(1)
    }

    @Test fun completedJobsAreImmediatelyReleasedRatherThanAccumulatingPerPage() = runBlocking {
        val writes = StatisticsWriteCoordinator()
        repeat(1_000) { index ->
            val commit = Job()
            writes.register(index.toLong(), commit)
            commit.complete()
        }
        writes.register(1, Job().apply { complete() })
        writes.awaitPending(1)
        val field = writes.javaClass.getDeclaredField("pending").apply { isAccessible = true }
        assertTrue((field.get(writes) as Map<*, *>).isEmpty())
    }
}
