package org.koitharu.kotatsu.sync.drive

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriveDownloadCacheTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun requiresMatchingAccountSelectionVersionAndBytes() {
        val root = folder.newFolder()
        val cache = DriveDownloadCache(root, 8)
        val data = folder.newFile().apply { writeText("hello") }
        val file = GoogleDriveApi.DriveFile("id", version = "1", size = "5", md5Checksum = data.md5())
        val cached = cache.retainVerified("one/history", file, data)
        assertEquals(cached, DriveDownloadCache(root).find("one/history", file))
        assertNull(cache.find("two/history", file))
        assertNull(cache.find("one/library", file))
        assertNull(cache.find("one/history", file.copy(version = "2")))
        assertNull(cache.find("one/history", file.copy(md5Checksum = null)))
        cached.writeText("other")
        assertNull(cache.find("one/history", file))
        val next = folder.newFile().apply { writeText("hello") }
        val second = cache.retainVerified("one/history", file.copy(version = "2"), next)
        assertFalse(cached.exists())
        assertTrue(second.exists())
        cache.clear()
        assertFalse(second.exists())
    }
}
