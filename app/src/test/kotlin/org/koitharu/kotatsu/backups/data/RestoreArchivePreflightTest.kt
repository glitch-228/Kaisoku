package org.koitharu.kotatsu.backups.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.backups.domain.BackupSection
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RestoreArchivePreflightTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun folderWrappedOldBackupAndSelectedSectionsRemainReadable() {
        val file = backup("old/index.json" to "[{\"app_id\":\"org.kotatsu\",\"app_version\":1,\"created_at\":123}]",
            "old/settings.json" to "[{\"reader_mode\":1}]", "old/history.json" to "[]")
        val result = RestoreArchivePreflight.inspect(file, setOf(BackupSection.SETTINGS, BackupSection.HISTORY))
        assertEquals(123L, result.date!!.time)
        assertEquals(setOf(BackupSection.INDEX, BackupSection.SETTINGS, BackupSection.HISTORY), result.sections)
    }

    @Test fun truncatedArchiveWithIntactFirstEntryCannotProceed() {
        val file = backup("settings" to "[{}]", "history" to "[]")
        file.writeBytes(file.readBytes().dropLast(22).toByteArray())
        assertThrows(Exception::class.java) { RestoreArchivePreflight.inspect(file, setOf(BackupSection.SETTINGS)) }
    }

    @Test fun checksumMismatchInLaterEntryRejectsTheWholeArchive() {
        val file = temporary.newFile("crc.zip")
        val bytes = "[{}]".toByteArray()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("settings").apply {
                method = ZipEntry.STORED; size = bytes.size.toLong(); compressedSize = size
                crc = CRC32().apply { update(bytes) }.value
            })
            zip.write(bytes); zip.closeEntry()
        }
        val damaged = file.readBytes()
        damaged[30 + "settings".length] = '!'.code.toByte()
        file.writeBytes(damaged)
        assertThrows(Exception::class.java) { RestoreArchivePreflight.inspect(file, setOf(BackupSection.SETTINGS)) }
    }

    @Test fun duplicateLogicalSectionsAndMissingSelectionFailClosed() {
        val duplicate = backup("a/settings" to "[{}]", "b/settings.json" to "[{}]")
        assertThrows(Exception::class.java) { RestoreArchivePreflight.inspect(duplicate) }
        val file = backup("settings" to "[{}]")
        assertThrows(Exception::class.java) { RestoreArchivePreflight.inspect(file, setOf(BackupSection.BOOKMARKS)) }
    }

    @Test fun malformedLaterSelectedRecordFailsBeforeCallerCanBeginRestore() {
        val file = backup("settings" to "[{}]", "history" to "[{}]")
        var beganRestore = false
        assertThrows(Exception::class.java) {
            RestoreArchivePreflight.inspect(file, setOf(BackupSection.SETTINGS, BackupSection.HISTORY))
            beganRestore = true
        }
        assertFalse(beganRestore)
        // Deselecting a malformed section remains supported; ZIP integrity is still checked.
        RestoreArchivePreflight.inspect(file, setOf(BackupSection.SETTINGS))
    }

    @Test fun failedOrCancelledSnapshotCopyRemovesOnlyItsOwnedTemporaryFile() {
        val existing = temporary.newFile("user.zip").also { it.writeText("preserve") }
        val before = temporary.root.listFiles()!!.map { it.name }.toSet()
        var checks = 0
        assertThrows(InterruptedException::class.java) {
            RestoreArchivePreflight.snapshot(ByteArrayInputStream(ByteArray(200_000)), temporary.root) {
                if (++checks > 1) throw InterruptedException()
            }
        }
        assertEquals(before, temporary.root.listFiles()!!.map { it.name }.toSet())
        assertEquals("preserve", existing.readText())
    }

    private fun backup(vararg entries: Pair<String, String>): File = temporary.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip -> entries.forEach { (name, value) ->
            zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry()
        } }
    }
}
