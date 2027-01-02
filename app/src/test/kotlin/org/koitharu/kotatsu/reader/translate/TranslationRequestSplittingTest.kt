package org.koitharu.kotatsu.reader.translate

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TranslationRequestSplittingTest {
    @Test fun automaticRetainsTheExistingTextPlan() {
        val text = "Long paragraph. ".repeat(900)
        assertEquals(NovelTextTranslation.parts(text), TranslationRequestSplitting.textParts(text, 0))
    }

    @Test fun chosenCountsAreLosslessAndDoNotSendLocalImageReferences() {
        val text = "  First paragraph.\n\n" + "слово 😀 ".repeat(700) + "\nLast paragraph.  "
        for (count in 1..20) {
            val parts = TranslationRequestSplitting.textParts(text, count)
            assertEquals(count, parts.count { it.translate })
            assertEquals(text, parts.joinToString("") { it.text })
            assertTrue(parts.all { it.text.isNotEmpty() && !it.text.last().isHighSurrogate() && !it.text.first().isLowSurrogate() })
        }
        val withImage = "First.\n📷 [图片: zip:/private/book.cbz!/1.jpg]\nSecond."
        for (count in listOf(1, 2, 8)) {
            val parts = TranslationRequestSplitting.textParts(withImage, count)
            assertEquals(withImage, parts.joinToString("") { it.text })
            assertTrue(parts.filter { it.translate }.none { "zip:" in it.text || "📷" in it.text })
            assertTrue(parts.count { it.translate } >= 2)
        }
    }

    @Test fun shortUnicodeInputAndHardProviderLimitsRemainBounded() {
        assertEquals(1, TranslationRequestSplitting.textParts("😀", 20).count { it.translate })
        assertEquals(0, TranslationRequestSplitting.textParts(" \n", 20).count { it.translate })
        assertEquals(2, TranslationRequestSplitting.textParts("😀x", 20).count { it.translate })
        assertEquals(1, TranslationRequestSplitting.textParts("e\u0301", 20).count { it.translate })
        val accented = TranslationRequestSplitting.textParts("e\u0301x", 20)
        assertEquals("e\u0301x", accented.joinToString("") { it.text })
        assertEquals(listOf("e\u0301", "x"), accented.filter { it.translate }.map { it.text })
        assertEquals(20, TranslationRequestSplitting.textParts("abcdef ".repeat(40), Int.MAX_VALUE).count { it.translate })
        val huge = "word ".repeat(30_000)
        for (google in listOf(false, true)) {
            val parts = TranslationRequestSplitting.textParts(huge, 1, google)
            assertEquals(huge, parts.joinToString("") { it.text })
            assertTrue(parts.count { it.translate } > 1)
            assertTrue(parts.filter { it.translate }.all { it.text.length <= if (google) 5000 else 64_000 })
        }
    }

    @Test fun manualGoogleTextPlanSendsOneOrSeveralRequestsInOriginalOrder() = runTest {
        val text = "First paragraph.\n\nSecond paragraph.\n\nLast paragraph."
        for (count in listOf(1, 2, 5)) {
            val expected = TranslationRequestSplitting.textParts(text, count, google = true)
            val calls = mutableListOf<String>()
            val progress = mutableListOf<Pair<Int, Int>>()
            val result = NovelTextTranslation.translateGoogle(text, { done, total -> progress += done to total }, count) {
                calls += it
                delay(if (calls.size == 1) 30 else 1)
                "[$it]"
            }
            assertEquals(count, calls.size)
            assertEquals(expected.filter { it.translate }.map { it.text }.toSet(), calls.toSet())
            assertEquals(expected.joinToString("") { if (it.translate) "[${it.text}]" else it.text }, result)
            assertEquals((0..count).map { it to count }, progress)
        }
    }

    @Test fun imagePlansCoverEveryPixelAndAllowASingleWholePage() {
        for (height in listOf(1, 2, 101, 8000, 100_000)) {
            for (count in 1..20) {
                val tiles = TranslationRequestSplitting.imageTiles(height, 7, count, .06f)
                assertEquals(minOf(count, height), tiles.size)
                assertEquals(0, tiles.first().y0)
                assertEquals(height, tiles.last().y1)
                assertTrue(tiles.all { it.y0 >= 0 && it.y1 <= height && it.y1 > it.y0 })
                assertTrue(tiles.zipWithNext().all { (left, right) -> right.y0 <= left.y1 })
            }
            assertEquals(listOf(TranslationRequestSplitting.Tile(0, height)),
                TranslationRequestSplitting.imageTiles(height, 7, 1, .06f))
        }
        assertEquals(7, TranslationRequestSplitting.imageTiles(8000, 7, 0, .06f).size)
    }

    @Test fun manualTallUploadsKeepAspectRatioAndMemoryBounds() {
        for ((width, height) in listOf(1000 to 1400, 4000 to 100_000, Int.MAX_VALUE to Int.MAX_VALUE, 1 to 100_000)) {
            val size = TranslationRequestSplitting.imageSize(width, height, 1080)
            assertTrue(size.width in 1..1080)
            assertTrue(size.height in 1..8192)
            assertTrue(size.width.toLong() * size.height <= 8_388_608)
        }
        assertEquals(TranslationRequestSplitting.ImageSize(1000, 1400),
            TranslationRequestSplitting.imageSize(1000, 1400, 1080))
    }

    @Test fun failedWholeChapterDoesNotSilentlyFanOutIntoHundredsOfRecoveryRequests() = runTest {
        val text = "这是必须完整翻译的很长的小说正文。".repeat(2000)
        var calls = 0
        try {
            NovelTextTranslation.translateValidatedPart(text, "zh", "ru") {
                calls++
                text
            }
            fail("Copied chapter was accepted")
        } catch (_: TranslateException.UntranslatedText) {
            assertEquals(1, calls)
        }
    }
}
