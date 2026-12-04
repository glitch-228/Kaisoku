package org.koitharu.kotatsu.reader.domain

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A small, complete-page signature. It is never a crop, a display bitmap, or an image to write back. */
data class HiddenPageFingerprint(val version: Int, val aspect: Double, val samples: ByteArray) {
    fun isValid(): Boolean = version == VERSION && aspect.isFinite() && aspect > 0 && samples.size == SAMPLE_BYTES

    companion object {
        const val VERSION = 1
        const val GRID = 96
        const val SAMPLE_BYTES = GRID * GRID * 3
    }
}

/**
 * Conservative whole-artwork comparison, inspired by Redo's independent brightness/shape verification.
 * A coarse match is only a rejection filter: local changes must pass a second, much finer comparison.
 * Cover hashing deliberately isn't used: matching one panel or a common layout must not hide a page.
 */
object HiddenPageArtwork {
    private const val GRID = HiddenPageFingerprint.GRID

    fun fingerprint(width: Int, height: Int, pixels: IntArray): HiddenPageFingerprint? {
        require(width > 0 && height > 0 && pixels.size.toLong() == width.toLong() * height)
        interrupted()
        // Alpha compositing depends on the reader background; RGB alone cannot prove identical artwork.
        if (pixels.any { it ushr 24 != 255 }) return null
        // At most 3% at either edge, and only a uniform rim. Never search for a panel or trim inner whitespace.
        fun uniform(left: Int, top: Int, right: Int, bottom: Int): Boolean {
            var loR = 255; var loG = 255; var loB = 255
            var hiR = 0; var hiG = 0; var hiB = 0
            for (y in top until bottom) for (x in left until right) {
                val c = pixels[y * width + x]
                val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
                loR = minOf(loR, r); hiR = maxOf(hiR, r)
                loG = minOf(loG, g); hiG = maxOf(hiG, g)
                loB = minOf(loB, b); hiB = maxOf(hiB, b)
                if (hiR - loR > 10 || hiG - loG > 10 || hiB - loB > 10) return false
            }
            return true
        }
        var left = 0; var top = 0; var right = width; var bottom = height
        val rimX = width * 3 / 100; val rimY = height * 3 / 100
        while (top < rimY && uniform(left, top, right, top + 1)) top++
        while (height - bottom < rimY && uniform(left, bottom - 1, right, bottom)) bottom--
        while (left < rimX && uniform(left, top, left + 1, bottom)) left++
        while (width - right < rimX && uniform(right - 1, top, right, bottom)) right--
        val data = ByteArray(HiddenPageFingerprint.SAMPLE_BYTES)
        var mean = 0.0
        // Area means make resizing stable, unlike nearest-neighbor point samples of thin lettering.
        for (gy in 0 until GRID) {
            interrupted()
            val y0 = top + gy.toDouble() * (bottom - top) / GRID
            val y1 = top + (gy + 1.0) * (bottom - top) / GRID
            for (gx in 0 until GRID) {
                val x0 = left + gx.toDouble() * (right - left) / GRID
                val x1 = left + (gx + 1.0) * (right - left) / GRID
                var r = 0.0; var g = 0.0; var b = 0.0
                for (y in y0.toInt()..minOf(bottom - 1, kotlin.math.ceil(y1).toInt() - 1)) {
                    val wy = minOf(y + 1.0, y1) - maxOf(y.toDouble(), y0)
                    for (x in x0.toInt()..minOf(right - 1, kotlin.math.ceil(x1).toInt() - 1)) {
                        val weight = wy * (minOf(x + 1.0, x1) - maxOf(x.toDouble(), x0))
                        val c = pixels[y * width + x]
                        r += (c shr 16 and 255) * weight
                        g += (c shr 8 and 255) * weight
                        b += (c and 255) * weight
                    }
                }
                val area = (x1 - x0) * (y1 - y0)
                val luma = ((299 * r + 587 * g + 114 * b) / (1000 * area)).roundToInt().coerceIn(0, 255)
                val i = (gy * GRID + gx) * 3
                data[i] = luma.toByte()
                data[i + 1] = ((r - g) / area / 2 + 128).roundToInt().coerceIn(0, 255).toByte()
                data[i + 2] = ((b - g) / area / 2 + 128).roundToInt().coerceIn(0, 255).toByte()
                mean += luma
            }
        }
        mean /= GRID * GRID
        var variance = 0.0; var edges = 0
        for (y in 0 until GRID) for (x in 0 until GRID) {
            val i = (y * GRID + x) * 3
            val v = data[i].toInt() and 255
            variance += (v - mean) * (v - mean)
            if (x > 0 && abs(v - (data[i - 3].toInt() and 255)) > 20) edges++
            if (y > 0 && abs(v - (data[i - GRID * 3].toInt() and 255)) > 20) edges++
        }
        // Blank fills and tiny amounts of lettering have too little distinguishing information.
        if (sqrt(variance / (GRID * GRID)) < 18 || edges < GRID * GRID / 25) return null
        return HiddenPageFingerprint(HiddenPageFingerprint.VERSION, (right - left).toDouble() / (bottom - top), data)
    }

    fun matches(a: HiddenPageFingerprint, b: HiddenPageFingerprint): Boolean {
        if (!a.isValid() || !b.isValid() || abs(a.aspect / b.aspect - 1) > 0.035) return false
        val aa = a.samples; val bb = b.samples
        var shift = 0.0
        for (i in aa.indices step 3) shift += (bb[i].toInt() and 255) - (aa[i].toInt() and 255)
        shift /= GRID * GRID
        if (abs(shift) > 12) return false
        var coarseTotal = 0.0
        // Independent local verification prevents a similar page layout or changed text from passing.
        for (ty in 0 until GRID step 8) {
            interrupted()
            for (tx in 0 until GRID step 8) {
                var sumA = 0; var sumB = 0; var difference = 0.0; var far = 0; var chroma = 0
                for (y in ty until ty + 8) for (x in tx until tx + 8) {
                    val i = (y * GRID + x) * 3
                    val va = aa[i].toInt() and 255; val vb = bb[i].toInt() and 255
                    sumA += va; sumB += vb
                    val delta = abs(vb - va - shift)
                    difference += delta
                    if (delta > 32) far++
                    chroma += abs((aa[i + 1].toInt() and 255) - (bb[i + 1].toInt() and 255))
                    chroma += abs((aa[i + 2].toInt() and 255) - (bb[i + 2].toInt() and 255))
                }
                val coarse = abs((sumB - sumA) / 64.0 - shift)
                if (coarse > 10 || difference / 64 > 12 || far > 8 || chroma > 64 * 14) return false
                coarseTotal += coarse
            }
        }
        return coarseTotal / 144 <= 3.5
    }

    private fun interrupted() {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Hidden-page matching cancelled")
    }
}
