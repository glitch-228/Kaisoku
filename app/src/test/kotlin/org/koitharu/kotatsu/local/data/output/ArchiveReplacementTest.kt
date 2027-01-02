package org.koitharu.kotatsu.local.data.output

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ArchiveReplacementTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun replacementKeepsAnOpenReaderOnThePreviousCompleteArchive() {
        val destination = folder.newFile("manga.cbz").apply { writeBytes(archive("old")) }
        val candidate = folder.newFile("manga.cbz.tmp").apply { writeBytes(archive("new")) }
        ZipFile(destination).use { existingReader ->
            ArchiveReplacement.replace(candidate, destination)
            assertEquals("old", read(existingReader))
            assertEquals("new", read(destination))
        }
        assertFalse(candidate.exists())
    }

    @Test fun firstDownloadBecomesACompleteArchive() {
        val destination = File(folder.root, "manga.cbz")
        val candidate = folder.newFile("manga.cbz.tmp").apply { writeBytes(archive("first")) }
        ArchiveReplacement.replace(candidate, destination)
        assertEquals("first", read(destination))
        assertFalse(candidate.exists())
    }

    @Test fun missingCandidateFailsWithoutRemovingExistingArchive() {
        val original = archive("old")
        val destination = folder.newFile("manga.cbz").apply { writeBytes(original) }
        val candidate = File(folder.root, "manga.cbz.tmp")
        assertThrows(IOException::class.java) { ArchiveReplacement.replace(candidate, destination) }
        assertArrayEquals(original, destination.readBytes())
        assertEquals("old", read(destination))
    }

    @Test fun rejectedDestinationKeepsCandidateAndExistingContents() {
        val destination = folder.newFolder("manga.cbz")
        val original = File(destination, "existing.cbz").apply { writeBytes(archive("old")) }
        val candidateBytes = archive("new")
        val candidate = folder.newFile("manga.cbz.tmp").apply { writeBytes(candidateBytes) }
        assertThrows(IOException::class.java) { ArchiveReplacement.replace(candidate, destination) }
        assertEquals("old", read(original))
        assertArrayEquals(candidateBytes, candidate.readBytes())
    }

    @Test fun interruptedWriteCanRestartWithoutDamagingThePreviousArchive() {
        val original = archive("old")
        val destination = folder.newFile("manga.cbz").apply { writeBytes(original) }
        val replacement = archive("new")
        val candidate = folder.newFile("manga.cbz.tmp").apply {
            writeBytes(replacement.copyOf(replacement.size / 2))
        }
        // A new process still sees the complete original until a finished replacement is committed.
        assertArrayEquals(original, destination.readBytes())
        assertEquals("old", read(destination))
        candidate.writeBytes(replacement)
        ArchiveReplacement.replace(candidate, destination)
        assertEquals("new", read(destination))
        assertFalse(candidate.exists())
    }

    private fun archive(text: String): ByteArray = java.io.ByteArrayOutputStream().use { bytes ->
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("page.txt"))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        bytes.toByteArray()
    }

    private fun read(file: File): String = ZipFile(file).use(::read)

    private fun read(zip: ZipFile): String = zip.getInputStream(zip.getEntry("page.txt")).bufferedReader().use { it.readText() }
}
