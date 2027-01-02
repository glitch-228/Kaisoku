package org.koitharu.kotatsu.download.ui.worker

import androidx.work.Data
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.UUID

class DownloadSelectionStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val owner = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
    private val ids = LongArray(15_000) { index -> index.toLong() * 37 - 800_000 }

    @Test fun largeSelectionFitsWorkDataAndSurvivesAStoreRestart() {
        val directory = folder.newFolder()
        val input = task().toData(DownloadSelectionStore(directory), owner)
        assertNull(input.getLongArray("chapters"))
        val restored = DownloadTask.fromData(input, DownloadSelectionStore(directory), owner)
        assertArrayEquals(ids, restored.chaptersIds)
        assertTrue(restored.isSilent)
        assertFalse(restored.allowMeteredNetwork)
        assertThrows(DownloadSelectionException::class.java) { DownloadTask(input) }
    }

    @Test fun missingPayloadFailsClosedInsteadOfSelectingTheWholeTitle() {
        val store = DownloadSelectionStore(folder.newFolder())
        val input = task().toData(store, owner)
        store.delete(owner)
        assertThrows(DownloadSelectionException::class.java) { DownloadTask.fromData(input, store, owner) }
    }

    @Test fun checksumAndLengthFailuresAreRejected() {
        val directory = folder.newFolder()
        val store = DownloadSelectionStore(directory)
        val reference = store.save(owner, ids)
        val file = payload(directory)
        RandomAccessFile(file, "rw").use { raw ->
            raw.seek(raw.length() - 1)
            val value = raw.readByte()
            raw.seek(raw.length() - 1)
            raw.writeByte(value.toInt() xor 1)
        }
        assertThrows(DownloadSelectionException::class.java) { store.read(reference, owner) }
        RandomAccessFile(file, "rw").use { it.setLength(28) }
        assertThrows(DownloadSelectionException::class.java) { store.read(reference, owner) }
    }

    @Test fun anotherWorkIdCannotReadTheSelection() {
        val store = DownloadSelectionStore(folder.newFolder())
        val reference = store.save(owner, ids)
        assertThrows(DownloadSelectionException::class.java) { store.read(reference, UUID.randomUUID()) }
    }

    @Test fun repeatedSerializationReusesOnlyIdenticalImmutablePayloads() {
        val directory = folder.newFolder()
        val store = DownloadSelectionStore(directory)
        val original = store.save(owner, ids)
        val file = payload(directory)
        assertTrue(file.setLastModified(1000))
        assertEquals(original, store.save(owner, ids.copyOf()))
        assertEquals(1000L, file.lastModified())
        val different = ids.copyOf().apply { this[100] = 123 }
        assertThrows(DownloadSelectionException::class.java) { store.save(owner, different) }
        assertArrayEquals(ids, store.read(original, owner))
    }

    @Test fun retryGetsIndependentOwnershipBeforeTheOldRecordIsDeleted() {
        val store = DownloadSelectionStore(folder.newFolder())
        val oldInput = task().toData(store, owner)
        val nextOwner = UUID.randomUUID()
        val retry = DownloadTask.fromData(oldInput, store, owner).forRetry()
        val nextInput = retry.toData(store, nextOwner)
        store.delete(owner)
        assertArrayEquals(ids, DownloadTask.fromData(nextInput, store, nextOwner).chaptersIds)
        assertThrows(DownloadSelectionException::class.java) { DownloadTask.fromData(nextInput, store, owner) }
    }

    @Test fun meteringUpdateDoesNotNeedToCopyOrReadThePayload() {
        val store = DownloadSelectionStore(folder.newFolder())
        val original = task().toData(store, owner)
        store.delete(owner)
        val changed = DownloadTask.updateMeteredInput(original, true, store, owner)
        assertTrue(changed.getBoolean("metered", false))
        assertEquals(original.getString("selection_owner"), changed.getString("selection_owner"))
        assertThrows(DownloadSelectionException::class.java) { DownloadTask.fromData(changed, store, owner) }
    }

    @Test fun malformedReferenceCannotFallBackToAnInlineOrAllChapterRequest() {
        val store = DownloadSelectionStore(folder.newFolder())
        val original = task().toData(store, owner)
        for (invalid in listOf(
            Data.Builder().putAll(original).putInt("selection_count", Int.MAX_VALUE).build(),
            Data.Builder().putAll(original).putString("selection_sha256", "invalid").build(),
            Data.Builder().putAll(original).putBoolean("explicit_chapters", false).build(),
            Data.Builder().putAll(original).putLongArray("chapters", longArrayOf(1)).build(),
        )) assertThrows(DownloadSelectionException::class.java) { DownloadTask.fromData(invalid, store, owner) }
    }

    @Test fun interruptedEncodingDoesNotPublishAPartialSelection() {
        val directory = folder.newFolder()
        val store = DownloadSelectionStore(directory)
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { store.save(owner, ids) }
        } finally {
            Thread.interrupted()
        }
        assertFalse(payload(directory).exists())
    }

    @Test fun cleanupKeepsRetainedWorkAndNewEnqueuesButRemovesAgedOrphans() {
        val directory = folder.newFolder()
        val store = DownloadSelectionStore(directory)
        val reference = store.save(owner, ids)
        val file = payload(directory)
        assertTrue(file.setLastModified(1000))
        val now = 1000 + DownloadSelectionStore.ORPHAN_GRACE_MILLIS + 1
        store.pruneShard("00", setOf(owner), now)
        assertArrayEquals(ids, store.read(reference, owner))
        store.pruneShard("00", emptySet(), 1001)
        assertTrue(file.isFile)
        val abandoned = File(file.parentFile, "$owner.interrupted.pending").apply {
            writeBytes(byteArrayOf(1, 2))
            setLastModified(1000)
        }
        store.pruneShard("00", emptySet(), now)
        assertFalse(file.exists())
        assertFalse(abandoned.exists())
    }

    @Test fun legacyAndExplicitEmptyInputsKeepTheirExistingMeanings() {
        val store = DownloadSelectionStore(folder.newFolder())
        val legacy = Data.Builder().putLong("manga_id", 2).putLongArray("chapters", longArrayOf()).build()
        assertNull(DownloadTask.fromData(legacy, store, owner).chaptersIds)
        val empty = DownloadTask(2, false, false, longArrayOf(), null, null, true).toData(store, owner)
        assertArrayEquals(longArrayOf(), DownloadTask.fromData(empty, store, owner).chaptersIds)
    }

    private fun task() = DownloadTask(42, true, true, ids, null, null, false)
    private fun payload(directory: File) = File(File(directory, owner.toString().take(2)), "$owner.bin")
}
