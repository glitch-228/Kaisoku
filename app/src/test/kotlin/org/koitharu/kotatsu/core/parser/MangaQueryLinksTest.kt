package org.koitharu.kotatsu.core.parser

import org.junit.Assert.*
import org.junit.Test

class MangaQueryLinksTest {

    @Test
    fun extractsEmbeddedAndBareLinksWithoutDroppingFunctionalParameters() {
        val links = QueryLinkExtractor.extract(
            "Read this: <https://source.invalid/title/42?edition=es&part=2%2B3#reader> or source.invalid/title/43?lang=ja",
        )
        assertEquals(2, links.size)
        assertEquals("https://source.invalid/title/42?edition=es&part=2%2B3#reader", links[0].toString())
        assertEquals("https://source.invalid/title/43?lang=ja", links[1].toString())
    }

    @Test
    fun removesSentenceWrappersButKeepsBalancedUrlParentheses() {
        val links = QueryLinkExtractor.extract(
            "(https://source.invalid/title/one). https://source.invalid/title/(two)",
        )
        assertEquals(listOf("https://source.invalid/title/one", "https://source.invalid/title/(two)"),
            links.map { it.toString() })
    }

    @Test
    fun deduplicatesCanonicalLinksAndBoundsSubmittedWork() {
        val query = "https://SOURCE.invalid/title/1 https://source.invalid/title/1 " +
            (2..12).joinToString(" ") { "source.invalid/title/$it" }
        assertEquals(4, QueryLinkExtractor.extract(query).size)
        assertTrue(QueryLinkExtractor.extract("https://source.invalid/" + "x".repeat(2050)).isEmpty())
        val tooLong = "https://source.invalid/title/1 " + "x".repeat(8192)
        assertTrue(QueryLinkExtractor.containsLink(tooLong))
        assertTrue(QueryLinkExtractor.extract(tooLong).isEmpty())
    }

    @Test
    fun rejectsCredentialsAndDoesNotInterpretEmailOrPlainTitleAsBareUrl() {
        assertTrue(QueryLinkExtractor.extract("https://user:password@source.invalid/title/1").isEmpty())
        assertTrue(QueryLinkExtractor.containsLink("https://user:password@source.invalid/title/1"))
        assertTrue(QueryLinkExtractor.extract("name@source.invalid/title/1").isEmpty())
        assertFalse(QueryLinkExtractor.containsLink("A title without a link"))
        assertTrue(QueryLinkExtractor.extract("https://source.invalid/").isEmpty())
    }
}
