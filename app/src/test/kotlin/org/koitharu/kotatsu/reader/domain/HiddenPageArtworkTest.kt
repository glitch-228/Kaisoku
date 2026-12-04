package org.koitharu.kotatsu.reader.domain

import org.junit.Assert.*
import org.junit.Test

class HiddenPageArtworkTest {
    private fun art(w: Int = 288, h: Int = 384, seed: Int = 3): IntArray = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val r = (40 + (x * seed / 13 + y / 17) % 140)
        val g = (60 + (x / 23 + y * seed / 11) % 130)
        val b = (50 + (x / 7 + y / 19) % 150)
        if (x in w / 5..w * 4 / 5 && y % (h / 9) in 0..h / 45) 0xffeeeeee.toInt()
        else 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    private fun signature(p: IntArray, w: Int = 288, h: Int = 384) =
        requireNotNull(HiddenPageArtwork.fingerprint(w, h, p))

    @Test fun resizingAndMildColourChangesKeepTheSameArtwork() {
        val original = art()
        val resized = IntArray(144 * 192) { i -> original[(i / 144 * 2) * 288 + i % 144 * 2] }
        assertTrue(HiddenPageArtwork.matches(signature(original), signature(resized, 144, 192)))
        val brighter = original.map { c ->
            0xff000000.toInt() or (((c shr 16 and 255) + 4).coerceAtMost(255) shl 16) or
                (((c shr 8 and 255) + 4).coerceAtMost(255) shl 8) or ((c and 255) + 4).coerceAtMost(255)
        }.toIntArray()
        assertTrue(HiddenPageArtwork.matches(signature(original), signature(brighter)))
    }

    @Test fun smallCompressionNoiseAndNarrowUniformBordersMatch() {
        val original = art()
        val noisy = original.mapIndexed { i, c ->
            val d = i % 5 - 2
            0xff000000.toInt() or (((c shr 16 and 255) + d).coerceIn(0, 255) shl 16) or
                (((c shr 8 and 255) + d).coerceIn(0, 255) shl 8) or ((c and 255) + d).coerceIn(0, 255)
        }.toIntArray()
        assertTrue(HiddenPageArtwork.matches(signature(original), signature(noisy)))
        val bordered = IntArray(296 * 394) { i ->
            val x = i % 296 - 4; val y = i / 296 - 5
            if (x in 0 until 288 && y in 0 until 384) original[y * 288 + x] else -1
        }
        assertTrue(HiddenPageArtwork.matches(signature(original), signature(bordered, 296, 394)))
    }

    @Test fun changedLetteringAndPanelsStayVisible() {
        val original = art()
        val lettering = original.copyOf()
        for (y in 120..135) for (x in 80..110) lettering[y * 288 + x] = if (x % 8 < 3) -1 else 0xff101010.toInt()
        assertFalse(HiddenPageArtwork.matches(signature(original), signature(lettering)))
        val panel = original.copyOf()
        for (y in 200..270) for (x in 40..180) panel[y * 288 + x] = original[(383 - y) * 288 + 287 - x]
        assertFalse(HiddenPageArtwork.matches(signature(original), signature(panel)))
        assertFalse(HiddenPageArtwork.matches(signature(original), signature(art(seed = 7))))
    }

    @Test fun blankSparseAndInvalidEvidenceCannotFuzzyMatch() {
        assertNull(HiddenPageArtwork.fingerprint(128, 192, IntArray(128 * 192) { -1 }))
        val sparse = IntArray(128 * 192) { -1 }
        for (x in 30..80) sparse[60 * 128 + x] = 0xff000000.toInt()
        assertNull(HiddenPageArtwork.fingerprint(128, 192, sparse))
        val transparent = art().also { it[0] = it[0] and 0x00ffffff }
        assertNull(HiddenPageArtwork.fingerprint(288, 384, transparent))
        val good = signature(art())
        assertFalse(HiddenPageArtwork.matches(good, good.copy(version = 999)))
        assertFalse(HiddenPageArtwork.matches(good, good.copy(aspect = Double.NaN)))
        assertFalse(HiddenPageArtwork.matches(good, good.copy(samples = byteArrayOf())))
    }
}
