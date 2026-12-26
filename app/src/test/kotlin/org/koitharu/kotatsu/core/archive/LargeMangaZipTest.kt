package org.koitharu.kotatsu.core.archive

import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

class LargeMangaZipTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun indexAfterFourGiBIsReadable() {
        val file = folder.newFile("large.cbz")
        val offset = 1L shl 32
        val name = "index.json".toByteArray()
        val data = """{"title":"Test"}""".toByteArray()
        val crc = CRC32().apply { update(data) }.value.toInt()
        val bytes = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        with(bytes) {
            fun entryFields() {
                putShort(45).putShort(0).putShort(0).putInt(0)
                putInt(crc).putInt(data.size).putInt(data.size).putShort(name.size.toShort())
            }
            putInt(0x04034b50)
            entryFields()
            putShort(0).put(name).put(data)
            val directory = position()
            putInt(0x02014b50).putShort(45)
            entryFields()
            putShort(12).putShort(0).putShort(0).putShort(0).putInt(0).putInt(-1).put(name)
            putShort(1).putShort(8).putLong(offset)
            val end = position()
            putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putLong(0)
            putLong(1).putLong(1).putLong((end - directory).toLong()).putLong(offset + directory)
            putInt(0x07064b50).putInt(0).putLong(offset + end).putInt(1)
            putInt(0x06054b50).putInt(0).putShort(1).putShort(1).putInt(end - directory).putInt(-1).putShort(0)
        }
        // Sparse file, no multi-gigabyte fixture or allocation.
        RandomAccessFile(file, "rw").use {
            it.seek(offset)
            it.write(bytes.array(), 0, bytes.position())
        }
        FileSystem.SYSTEM.openMangaZip(file.toOkioPath()) {
            ArchiveRepository(ArchiveSessionManager(), ArchiveEntryStore(folder.newFolder()))
        }.use { fs ->
            assertEquals(data.decodeToString(), fs.read("/index.json".toPath()) { readUtf8() })
        }
    }
}
