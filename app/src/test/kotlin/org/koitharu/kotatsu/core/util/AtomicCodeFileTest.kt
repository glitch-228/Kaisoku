package org.koitharu.kotatsu.core.util

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class AtomicCodeFileTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun replacementPreservesAnAlreadyOpenedPreviousGeneration() {
        val target = folder.newFile("source.jar").apply { writeText("previous"); setReadOnly() }
        target.inputStream().use { previous ->
            AtomicCodeFile.replace(target, ByteArrayInputStream("next".toByteArray()), 32)
            assertEquals("previous", previous.readBytes().toString(Charsets.UTF_8))
            assertEquals("next", target.readText())
        }
        assertEquals(listOf("source.jar"), folder.root.list()!!.toList())
    }
    @Test fun interruptedOversizedAndRejectedDownloadsNeverEraseInstalledCode() {
        val target = folder.newFile("source.jar").apply { writeText("previous"); setReadOnly() }
        assertThrows(IOException::class.java) { AtomicCodeFile.replace(target, ByteArrayInputStream(ByteArray(33)), 32) }
        assertEquals("previous", target.readText())
        assertThrows(IllegalStateException::class.java) {
            AtomicCodeFile.replace(target, ByteArrayInputStream(byteArrayOf(1)), 32) { error("Rejected package") }
        }
        val interrupted = object : InputStream() {
            override fun read(): Int = throw IOException("connection reset")
        }
        assertThrows(IOException::class.java) { AtomicCodeFile.replace(target, interrupted, 32) }
        assertEquals("previous", target.readText())
        assertEquals(listOf("source.jar"), folder.root.list()!!.toList())
    }
}
