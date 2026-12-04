package org.koitharu.kotatsu.core.image

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal interface JxlCodec {
    fun bounds(bytes: ByteArray): IntArray?
    fun bitmap(bytes: ByteArray, bitmapBudget: Long, nativeBudget: Long): Bitmap?
}

/** First-frame decoder. Originals and page coordinates are retained; decoded bytes never enter disk caches here. */
internal object JxlDecoder {
    private val library by lazy { System.loadLibrary("jxldec") }

    private external fun decode(bytes: ByteArray, bitmapBudget: Long, nativeBudget: Long): Bitmap?
    private external fun decodeBounds(bytes: ByteArray): IntArray?

    private object NativeCodec : JxlCodec {
        override fun bounds(bytes: ByteArray): IntArray? { library; return decodeBounds(bytes) }
        override fun bitmap(bytes: ByteArray, bitmapBudget: Long, nativeBudget: Long): Bitmap? =
            decode(bytes, bitmapBudget, nativeBudget)
    }

    fun read(input: InputStream, lowRam: Boolean = false, codec: JxlCodec = NativeCodec): ReaderCompatibilityBitmap =
        ReaderDecodeResources.withAllocationPermit {
            ReaderDecodeLimits.checkInterrupted()
            val capacity = ReaderDecodeResources.budget.capacity
            val encodedLimit = Integer.highestOneBit(minOf(8L * 1024 * 1024, capacity / 16).toInt())
            val encodedReservation = ReaderDecodeResources.reserve(encodedLimit.toLong() * 2)
            var encoded: ByteArray? = null
            try {
                encoded = readBounded(input, encodedLimit)
                val size = try {
                    ReaderDecodeResources.reserve(8L * 1024 * 1024).use { codec.bounds(encoded) }
                } catch (error: LinkageError) {
                    throw IOException("JPEG XL decoder is unavailable on this device", error)
                } ?: throw IOException("Invalid JPEG XL header")
                val bitmapBytes = checkedBitmapBytes(size[0], size[1], capacity, lowRam)
                // Retain pixels/crop capacity; the native workspace exists only during decoding.
                val reservation = ReaderDecodeResources.reserve(bitmapBytes * 2)
                var bitmap: Bitmap? = null
                var retained = false
                try {
                    val nativeBytes = minOf((if (lowRam) 24L else 48L) * 1024 * 1024,
                        ReaderDecodeResources.budget.available)
                    if (nativeBytes < 8L * 1024 * 1024) throw IOException("Insufficient JPEG XL workspace budget")
                    ReaderDecodeResources.reserve(nativeBytes).use {
                        bitmap = try { codec.bitmap(encoded, bitmapBytes, nativeBytes) } catch (error: LinkageError) {
                            throw IOException("JPEG XL decoder is unavailable on this device", error)
                        }
                    }
                    ReaderDecodeLimits.checkInterrupted()
                    val decoded = bitmap ?: throw IOException("JPEG XL decoding failed or exceeded its memory budget")
                    if (decoded.width != size[0] || decoded.height != size[1]) {
                        throw IOException("JPEG XL decoder changed the page dimensions")
                    }
                    retained = true
                    ReaderCompatibilityBitmap(decoded, reservation)
                } finally {
                    if (!retained) {
                        bitmap?.recycle()
                        reservation.close()
                    }
                }
            } finally {
                encoded?.fill(0)
                encodedReservation.close()
            }
        }

    internal fun checkedBitmapBytes(width: Int, height: Int, capacity: Long, lowRam: Boolean): Long {
        val bytes = width.toLong() * height * 4
        val limit = minOf(if (lowRam) 8L * 1024 * 1024 else 16L * 1024 * 1024, capacity / 4)
        if (width !in 1..32_768 || height !in 1..32_768 || bytes !in 1..limit) {
            throw IOException("JPEG XL image exceeds the reader pixel budget")
        }
        return bytes
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val transfer = ByteArray(8192)
        val output = object : ByteArrayOutputStream() {
            fun clear() { buf.fill(0); reset() }
        }
        try {
            while (true) {
                ReaderDecodeLimits.checkInterrupted()
                val count = input.read(transfer, 0, minOf(transfer.size, limit - output.size() + 1))
                if (count < 0) break
                if (count == 0) throw IOException("JPEG XL input made no progress")
                if (output.size() + count > limit) throw IOException("JPEG XL input exceeds the encoded-byte budget")
                output.write(transfer, 0, count)
            }
            return output.toByteArray()
        } finally {
            transfer.fill(0)
            output.clear()
        }
    }
}
