package org.koitharu.kotatsu.reader.domain

import kotlin.math.max
import kotlin.math.min

/** Conservative optional margin detection over a bounded, already sampled page. */
internal object BorderCropDetector {
    const val MAX_PIXELS = 1_048_576
    const val MAX_DIMENSION = 2048

    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

    fun sampleSize(width: Int, height: Int, minimum: Int = 1): Int {
        require(width > 0 && height > 0)
        var sample = Integer.highestOneBit(minimum.coerceAtLeast(1))
        while (sample < minimum || ((width.toLong() + sample - 1) / sample) * ((height.toLong() + sample - 1) / sample) > MAX_PIXELS ||
            (max(width, height).toLong() + sample - 1) / sample > MAX_DIMENSION) {
            sample *= 2
        }
        return sample
    }

    fun detect(pixels: IntArray, width: Int, height: Int): Bounds? {
        if (width < 16 || height < 16 || pixels.size != width * height || pixels.size > MAX_PIXELS) return null
        val corners = intArrayOf(pixels[0], pixels[width - 1], pixels[(height - 1) * width], pixels.last())
        val white = corners.all { isBorder(it, dark = false) }
        val dark = corners.all { isBorder(it, dark = true) }
        if (!white && !dark) return null
        var left = width
        var right = -1
        var top = height
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (!isBorder(pixels[y * width + x], dark)) {
                    left = min(left, x)
                    right = max(right, x)
                    top = min(top, y)
                    bottom = max(bottom, y)
                }
            }
        }
        // Uniform pages and tiny marks are not safe evidence for removing most of a page.
        if (right < left || bottom < top || right - left < width / 5 || bottom - top < height / 5) return null
        left = (left - 2).coerceIn(0, width / 4)
        top = (top - 2).coerceIn(0, height / 4)
        right = (right + 3).coerceIn(width - width / 4, width)
        bottom = (bottom + 3).coerceIn(height - height / 4, height)
        return Bounds(left, top, right, bottom).takeUnless {
            it.left == 0 && it.top == 0 && it.right == width && it.bottom == height
        }
    }

    private fun isBorder(color: Int, dark: Boolean): Boolean {
        if (color ushr 24 != 255) return false
        val r = color ushr 16 and 255
        val g = color ushr 8 and 255
        val b = color and 255
        val high = max(r, max(g, b))
        val low = min(r, min(g, b))
        return high - low <= 16 && if (dark) high <= 24 else low >= 231
    }
}
