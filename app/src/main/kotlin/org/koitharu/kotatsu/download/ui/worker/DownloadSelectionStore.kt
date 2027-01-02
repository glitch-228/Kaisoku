package org.koitharu.kotatsu.download.ui.worker

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Durable, immutable input owned by one WorkManager request, outside Android's portable backups. */
internal class DownloadSelectionStore(private val directory: File) {
    data class Reference(val owner: UUID, val count: Int, val sha256: String)

    fun save(owner: UUID, ids: LongArray): Reference = synchronized(lock) {
        if (ids.isEmpty() || ids.size > MAX_IDS) throw DownloadSelectionException()
        val digest = MessageDigest.getInstance("SHA-256")
        DataOutputStream(DigestOutputStream(DiscardOutput, digest)).use { encode(it, owner, ids) }
        val reference = Reference(owner, ids.size, digest.digest().hex())
        val target = file(owner)
        if (target.exists()) {
            decode(reference, owner, ids)
            return@synchronized reference
        }
        val parent = target.parentFile!!
        if ((!parent.isDirectory && !parent.mkdirs()) || Files.isSymbolicLink(parent.toPath())) {
            throw DownloadSelectionException()
        }
        val pending = File.createTempFile("$owner.", ".pending", parent)
        try {
            FileOutputStream(pending).use { raw ->
                val output = DataOutputStream(BufferedOutputStream(raw))
                encode(output, owner, ids)
                output.flush()
                raw.fd.sync()
            }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            pending.delete()
        }
        reference
    }

    fun read(reference: Reference, owner: UUID): LongArray =
        decode(reference, owner, null) ?: throw DownloadSelectionException()

    private fun decode(reference: Reference, owner: UUID, expected: LongArray?): LongArray? {
        if (reference.owner != owner || reference.count !in 1..MAX_IDS ||
            !reference.sha256.matches(Regex("[0-9a-f]{64}"))) throw DownloadSelectionException()
        val target = file(owner)
        if (!Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            target.length() != HEADER_BYTES + reference.count.toLong() * Long.SIZE_BYTES) {
            throw DownloadSelectionException()
        }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val result = if (expected == null) LongArray(reference.count) else null
            DataInputStream(DigestInputStream(BufferedInputStream(FileInputStream(target)), digest)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != FORMAT ||
                    UUID(input.readLong(), input.readLong()) != owner || input.readInt() != reference.count) {
                    throw DownloadSelectionException()
                }
                repeat(reference.count) { index ->
                    if (index and 1023 == 0) checkInterrupted()
                    val value = input.readLong()
                    if (expected != null && value != expected[index]) throw DownloadSelectionException()
                    result?.set(index, value)
                }
                if (input.read() != -1) throw DownloadSelectionException()
            }
            if (digest.digest().hex() != reference.sha256) throw DownloadSelectionException()
            return result
        } catch (e: DownloadSelectionException) {
            throw e
        } catch (e: IOException) {
            throw DownloadSelectionException(e)
        }
    }

    fun delete(owner: UUID) = synchronized(lock) {
        file(owner).delete()
        Unit
    }

    /** One bounded shard, only aged files with no retained work record; no periodic background job. */
    fun prune(live: Set<UUID>, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val prefix = (cleanupShard.getAndIncrement() and 255).toString(16).padStart(2, '0')
        pruneShard(prefix, live, now)
    }

    internal fun pruneShard(prefix: String, live: Set<UUID>, now: Long) {
        if (!prefix.matches(Regex("[0-9a-f]{2}"))) return
        val shard = File(directory, prefix)
        if (!shard.isDirectory || Files.isSymbolicLink(shard.toPath())) return
        Files.newDirectoryStream(shard.toPath()).use { entries ->
            var scanned = 0
            for (path in entries) {
                checkInterrupted()
                if (++scanned > MAX_CLEANUP_SCAN) break
                val name = path.fileName.toString()
                if (name.length < 40 || !(name.endsWith(".bin") || name.endsWith(".pending"))) continue
                val owner = runCatching { UUID.fromString(name.take(36)) }.getOrNull() ?: continue
                if (owner.toString().take(2) != prefix || owner in live) continue
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue
                val modified = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()
                if (modified > now || now - modified < ORPHAN_GRACE_MILLIS) continue
                Files.deleteIfExists(path)
            }
        }
    }

    private fun file(owner: UUID): File {
        val name = owner.toString()
        return File(File(directory, name.take(2)), "$name.bin")
    }

    private fun encode(output: DataOutputStream, owner: UUID, ids: LongArray) {
        output.writeInt(MAGIC)
        output.writeInt(FORMAT)
        output.writeLong(owner.mostSignificantBits)
        output.writeLong(owner.leastSignificantBits)
        output.writeInt(ids.size)
        for (index in ids.indices) {
            if (index and 1023 == 0) checkInterrupted()
            output.writeLong(ids[index])
        }
        output.flush()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    private object DiscardOutput : OutputStream() {
        override fun write(value: Int) = Unit
        override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
    }

    companion object {
        private val lock = Any()
        private val cleanupShard = AtomicInteger()
        private const val MAGIC = 0x4B53454C
        private const val FORMAT = 1
        private const val HEADER_BYTES = 28L
        internal const val MAX_IDS = 1_000_000
        private const val MAX_CLEANUP_SCAN = 1024
        internal const val ORPHAN_GRACE_MILLIS = 24 * 60 * 60 * 1000L
    }
}

internal class DownloadSelectionException(cause: Throwable? = null) :
    IOException("The saved chapter selection is unavailable; select the chapters again", cause)
