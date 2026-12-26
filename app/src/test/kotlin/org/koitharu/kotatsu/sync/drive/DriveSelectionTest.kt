package org.koitharu.kotatsu.sync.drive

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class DriveSelectionTest {
    @Test fun onlyOwnConfirmedPausedValuesSurvive() {
        val history = DriveReplicaRecord("history", "1", 1, "phone", JsonPrimitive("old"))
        val deleted = DriveReplicaRecord("history", "2", 3, "phone")
        val removed = DriveReplicaRecord("settings", "old", 2, "phone", JsonPrimitive(true))
        val old = DriveReplica(device = "phone", sections = setOf("history", "settings"),
            records = listOf(history, deleted, removed))
        val other = old.copy(device = "tablet", records = listOf(history.copy(version = 4)))
        val current = DriveReplica(device = "phone", sections = setOf("settings"), records = emptyList())
        val result = DriveReplicaMerge.preservePaused(current, listOf(old, other))
        assertEquals(listOf(history, deleted), result.records)
        assertEquals(old.sections, result.sections)
        assertEquals(result, DriveReplicaMerge.preservePaused(current, listOf(result)))
        assertSame(current, DriveReplicaMerge.preservePaused(current, listOf(other)))
    }

    @Test fun oversizedCoverIsDistinguishableFromReplicaOverflow() {
        with(DriveReplicaCodec) {
            assertEquals(4, ByteArray(4).inputStream().readBounded(4).size)
            assertThrows(DrivePreferencesSizeException::class.java) {
                ByteArray(5).inputStream().readBounded(4) { throw DrivePreferencesSizeException() }
            }
        }
    }

    @Test fun writerAcceptsOnlyReadableSizes() {
        val limit = 128L * 1024 * 1024
        DriveReplicaCodec.checkSize(limit)
        assertThrows(DriveReplicaSizeException::class.java) { DriveReplicaCodec.checkSize(limit + 1) }
    }
}
