package org.koitharu.kotatsu.sync.drive

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Owned by the serialized sync. Only keep complete files with a matching Drive checksum. */
internal class DriveDownloadCache(
    private val directory: File,
    private val maxBytes: Long = 64L * 1024 * 1024,
) {
    private val files = linkedMapOf<String, Long>()
    private var bytes = 0L

    init {
        directory.listFiles()?.sortedBy(File::lastModified)?.forEach { add(it) }
    }

    private fun add(file: File) {
        val length = file.length()
        bytes += length - (files.put(file.name, length) ?: 0L)
        val iterator = files.iterator()
        while (iterator.hasNext() && (bytes > maxBytes || files.size > 64)) {
            val entry = iterator.next()
            File(directory, entry.key).delete()
            bytes -= entry.value
            iterator.remove()
        }
    }

    private fun path(scope: String, remote: GoogleDriveApi.DriveFile): File? {
        if (remote.version.isNullOrEmpty() || remote.md5Checksum.isNullOrEmpty() ||
            (remote.size?.toLongOrNull() ?: 0L) !in 1L..maxBytes) return null
        val key = listOf(scope, remote.id, remote.version, remote.md5Checksum).joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(directory, digest.joinToString("") { "%02x".format(it) })
    }

    fun find(scope: String, remote: GoogleDriveApi.DriveFile): File? {
        val file = path(scope, remote) ?: return null
        if (!file.isFile || file.length() != remote.size?.toLongOrNull()) return null
        return try {
            file.takeIf { it.md5() == remote.md5Checksum }
        } catch (_: IOException) {
            null
        }
    }

    fun retainVerified(scope: String, remote: GoogleDriveApi.DriveFile, downloaded: File): File {
        val target = path(scope, remote) ?: return downloaded
        directory.mkdirs()
        if (!downloaded.renameTo(target)) return downloaded
        add(target)
        return target
    }

    fun clear() {
        directory.listFiles()?.forEach { it.delete() }
        files.clear()
        bytes = 0L
    }
}

internal fun File.md5(): String {
	val digest = MessageDigest.getInstance("MD5")
	inputStream().use { input ->
		val buffer = ByteArray(64 * 1024)
		while (true) {
			val count = input.read(buffer)
			if (count < 0) break
			digest.update(buffer, 0, count)
		}
	}
	return digest.digest().joinToString("") { "%02x".format(it) }
}
