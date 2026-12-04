package org.koitharu.kotatsu.reader.domain

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.koitharu.kotatsu.core.archive.ArchiveImageUris
import org.koitharu.kotatsu.core.image.ReaderImageInput
import org.koitharu.kotatsu.core.util.ext.isZipUri
import okio.source
import okio.buffer
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** No bitmap is retained. A source-generation key, rather than a URI, owns each small cached signature. */
internal class HiddenPageFiles(private val context: Context) {
    private data class Cached(val content: HiddenPageContent, val visualChecked: Boolean)
    private val cache = object : LinkedHashMap<String, Cached>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 256
    }

    suspend fun read(value: String, includeVisual: Boolean = true): HiddenPageContent? = runInterruptible(Dispatchers.IO) {
        val uri = Uri.parse(value)
        if (ArchiveImageUris.isSensitive(context, uri)) return@runInterruptible null
        val key = generation(uri)
        val cached = key?.let { synchronized(cache) { cache[it] } }
        if (cached != null && (!includeVisual || cached.visualChecked)) return@runInterruptible cached.content
        try {
            val input = ReaderImageInput(context, uri)
            val exact = cached?.content ?: run {
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                input.read { stream ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        interrupted()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (count == 0 || size + count > 128L * 1024 * 1024) {
                            throw IOException("Hidden-page input exceeds scan limit")
                        }
                        digest.update(buffer, 0, count)
                        size += count
                    }
                }
                HiddenPageContent(digest.digest().joinToString("") { "%02x".format(it) }, size, null)
            }
            // Provider streams with no reliable generation stay exact-only; separate opens cannot prove one snapshot.
            val visual = if (includeVisual && key != null) fingerprint(input) else exact.fingerprint
            interrupted()
            if (key != null && generation(uri) != key) return@runInterruptible null
            exact.copy(fingerprint = visual).also {
                if (key != null) synchronized(cache) { cache[key] = Cached(it, includeVisual || cached?.visualChecked == true) }
            }
        } catch (e: IOException) {
            interrupted()
            null
        }
    }

    fun invalidate() = synchronized(cache) { cache.clear() }

    private fun fingerprint(input: ReaderImageInput): HiddenPageFingerprint? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        input.read { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outMimeType !in setOf("image/jpeg", "image/png", "image/webp")) return null
        if (bounds.outMimeType == "image/png" && input.read { stream ->
                val source = stream.source().buffer()
                source.skip(8)
                var inspected = 8L
                val animatedOrUnknown = true
                repeat(128) {
                    if (inspected > 65536 || !source.request(8)) return@read true
                    val size = source.readInt().toLong() and 0xffffffffL
                    val type = source.readUtf8(4)
                    if (type == "acTL") return@read true
                    if (type == "IDAT" || type == "IEND") return@read false
                    if (size > 65536 - inspected) return@read true
                    source.skip(size + 4)
                    inspected += size + 12
                }
                animatedOrUnknown
            }) return null
        if (bounds.outMimeType == "image/webp" && input.read {
                AnimatedImageDetector.isAnimated(it.source().buffer(), isWebpSupported = true)
            }) return null
        var sample = 1
        while (bounds.outWidth.toLong() / sample > 384 || bounds.outHeight.toLong() / sample > 384) {
            sample *= 2
        }
        if (bounds.outWidth / sample < 48 || bounds.outHeight / sample < 48) return null
        val bitmap = input.read {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                inSampleSize = sample
                inScaled = false
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            })
        } ?: return null
        try {
            if (bitmap.width > 384 || bitmap.height > 384) return null
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            interrupted()
            return HiddenPageArtwork.fingerprint(bitmap.width, bitmap.height, pixels)
        } finally {
            bitmap.recycle()
        }
    }

    private fun generation(uri: Uri): String? {
        return try {
            fun fileKey(file: File): String {
                val a = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                return "${file.canonicalPath}:${a.fileKey()}:${a.size()}:${a.lastModifiedTime().to(TimeUnit.NANOSECONDS)}"
            }
            when {
                uri.isZipUri() -> {
                    val file = File(uri.schemeSpecificPart)
                    ZipFile(file).use { zip ->
                        val entry = zip.getEntry(uri.fragment) ?: return null
                        "${fileKey(file)}:${entry.name}:${entry.size}:${entry.crc}"
                    }
                }
                uri.scheme == "file" -> fileKey(File(uri.path ?: return null))
                else -> null // A provider URI has no reliable content generation; don't reuse it across checks.
            }
        } catch (_: IOException) { null }
    }

    private fun interrupted() {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Hidden-page scan cancelled")
    }
}
