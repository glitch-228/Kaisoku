package org.koitharu.kotatsu.core.parser.lnreader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.parser.MangaLinkResolver

class LnReaderLinkPathsTest {
    private val site = "https://tl.rulate.ru"

    @Test
    fun rulateWebsiteLinksRecoverOnlyThePluginConfirmedNumericIdentity() = runBlocking {
        for (suffix in listOf("", "/", "/#reviews")) {
            val path = novelPathForLink("$site/book/96797$suffix".toHttpUrl(), site) {
                "$site/book/$it/"
            }
            assertEquals("96797", path)
        }
    }

    @Test
    fun doesNotGuessNumericIdsWhenTheSourceDoesNotProduceTheExactLink() = runBlocking {
        assertNull(novelPathForLink("$site/book/96797/".toHttpUrl(), site) {
            "$site/novel/$it/"
        })
        assertNull(novelPathForLink("$site/book/96797/".toHttpUrl(), site) { null })
    }

    @Test
    fun queryBasedTitleIdentityIsPreserved() = runBlocking {
        val result = novelPathForLink("https://novels.invalid/novel.php?id=97".toHttpUrl(), "https://novels.invalid") {
            if (it.startsWith("/")) "https://novels.invalid$it" else null
        }
        assertEquals("/novel.php?id=97", result)
        assertNull(novelPathForLink("$site/book/96797/?id=123".toHttpUrl(), site) { "$site/book/96797/" })
    }

    @Test
    fun rulateBookQueriesDoNotChangeItsPublishedNumericPathIdentity() = runBlocking {
        assertEquals("96797", novelPathForLink("$site/book/96797/?utm_source=share#reviews".toHttpUrl(), site,
            "Rulate-api") { "$site/book/$it/" })
        assertNull(novelPathForLink("$site/book/not-a-number/?id=123".toHttpUrl(), site,
            "rulate-api") { "$site/book/not-a-number/" })
    }

    @Test
    fun explicitBareWebsiteTextUsesTheExistingExtractorWithoutInventingWwwAliases() = runBlocking {
        val bare = MangaLinkResolver.extractSearchLinks("tl.rulate.ru/book/96797/").single()
        assertEquals("96797", novelPathForLink(bare, site, "rulate-api") { "$site/book/$it/" })
        val www = MangaLinkResolver.extractSearchLinks("www.tl.rulate.ru/book/96797/").single()
        assertNull(novelPathForLink(www, site, "rulate-api") { "$site/book/$it/" })
    }

    @Test
    fun absolutePathsStayAbsoluteWhenThatIsThePluginContract() = runBlocking {
        val link = "$site/book/96797/".toHttpUrl()
        assertEquals(link.toString(), novelPathForLink(link, site) { it })
    }

    @Test
    fun rejectsOtherOriginsCredentialsAndNonHttpsBeforeInvokingAnyPlugin() = runBlocking {
        var calls = 0
        for (url in listOf("https://rulate.ru/book/96797/", "https://evil.tl.rulate.ru/book/96797/",
            "https://tl.rulate.ru.evil.invalid/book/96797/", "http://tl.rulate.ru/book/96797/",
            "https://tl.rulate.ru:8443/book/96797/", "https://user:pass@tl.rulate.ru/book/96797/", "$site/")) {
            assertNull(url, novelPathForLink(url.toHttpUrl(), site) { calls++; it })
        }
        assertEquals(0, calls)
    }

    @Test
    fun rejectsOffsiteOrDifferentTitlePluginResults() = runBlocking {
        for (result in listOf("https://other.invalid/book/96797/", "$site/book/96798/",
            "$site/book/96797/?edition=2", "http://tl.rulate.ru/book/96797/")) {
            assertNull(result, novelPathForLink("$site/book/96797/".toHttpUrl(), site) { result })
        }
    }

    @Test
    fun cancellationIsNeverConvertedIntoAnUnsupportedLink() = runBlocking {
        try {
            novelPathForLink("$site/book/96797/".toHttpUrl(), site) { throw CancellationException("cancelled") }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            // The caller cancels the exact pending attempt instead of trying another source.
        }
    }

    @Test
    fun onlyTheExplicitReportedLegacyRulateSpellingCanOfferTheCurrentOfficialSource() {
        assertTrue(isKnownRulateSourceReplacement("lnreader:Rulate-api", "lnreader:rulate-api", site))
        for ((from, to, website) in listOf(
            Triple("lnreader:RULATE-API", "lnreader:rulate-api", site),
            Triple("lnreader:SomeTitle", "lnreader:rulate-api", site),
            Triple("lnreader:Rulate-api", "lnreader:rulate", site),
            Triple("lnreader:Rulate-api", "lnreader:rulate-api", "https://rulate.ru"),
            Triple("lnreader:Rulate-api", "lnreader:rulate-api", "https://evil.tl.rulate.ru"),
        )) assertFalse(isKnownRulateSourceReplacement(from, to, website))
    }
}
