package eu.kanade.tachiyomi.source.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SMangaDefaultsTest {
    @Test
    fun sourceLinksWithoutTitlesCanBeReadAndCopied() {
        val manga = SManga.create().apply { url = "/title/123" }
        assertEquals("", manga.title)
        assertEquals("", manga.copy().title)
        manga.title = "Resolved title"
        assertEquals("Resolved title", manga.copy().title)
    }
}
