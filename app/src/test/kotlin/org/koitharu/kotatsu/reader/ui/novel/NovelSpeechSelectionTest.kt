package org.koitharu.kotatsu.reader.ui.novel

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class NovelSpeechSelectionTest {
    @Test fun sentenceStartsAtBoundaryInRenderedParagraph() {
        val chapter = "Heading\n\nFirst. Second sentence. Third."
        for (word in listOf("Second", "sentence")) {
            val selection = NovelSpeechSelection("raw", chapter, chapter.indexOf(word))
            assertEquals("Second sentence. Third.", selection.fromSentence(Locale.ENGLISH))
        }
        assertEquals(chapter, NovelSpeechSelection(chapter, chapter, 0).fromSentence(Locale.ENGLISH))
        assertEquals("", NovelSpeechSelection(chapter, chapter, chapter.length).fromSentence(Locale.ENGLISH))
    }

    @Test fun translatedTextAndIllustrationsStayInSync() {
        val chapter = "Первое. Ещё одно [INLINE_IMAGE_0] предложение. Последнее."
        val selection = NovelSpeechSelection("raw", chapter, chapter.indexOf("одно"))
        val text = novelSpeechContent(selection.fromSentence(Locale.forLanguageTag("ru")))
        assertTrue(text.startsWith("Ещё одно"))
        assertTrue(text.endsWith("Последнее."))
        assertFalse(text.contains("IMAGE"))
    }

    @Test fun missingVoicesAndInvalidTuningUseSafeDefaults() {
        val preset = NovelVoicePreset("saved", 1f, 1f)
        assertEquals(0, preset.voiceIndex(listOf("other")))
        assertEquals(2, preset.voiceIndex(listOf("other", "saved")))
        assertEquals(1f, NovelVoicePreset.tuning(Float.NaN), 0f)
        assertEquals(0.5f, NovelVoicePreset.tuning(-1f), 0f)
        assertEquals(2f, NovelVoicePreset.tuning(10f), 0f)
        assertEquals(1.2f, NovelVoicePreset.tuning(1.21f), 0f)
    }
}
