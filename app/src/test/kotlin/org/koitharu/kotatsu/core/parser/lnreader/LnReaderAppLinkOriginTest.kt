package org.koitharu.kotatsu.core.parser.lnreader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LnReaderAppLinkOriginTest {
    private val site = "https://tl.rulate.ru"

    @Test fun numericIdsAreNotRemappedWhileTheirPublicUrlStaysOnTheSource() = runBlocking {
        val input = checkedNovelAppLinkInput("96797", site)
        assertEquals("96797", input.raw)
        val resolved = checkedNovelAppLinkUrl(input) { "$site/book/$it/" }
        assertEquals("$site/book/96797/", resolved.toString())
        assertEquals("96797", input.raw)
    }

    @Test fun relativeAndEncodedPathIdentitiesKeepTheirExactRawRepresentation() = runBlocking {
        for (path in listOf("/book/96797/?edition=2", "book/96797", "/book/a%2Fb?edition=2")) {
            val input = checkedNovelAppLinkInput(path, site)
            val result = checkedNovelAppLinkUrl(input) { site + (if (it.startsWith('/')) it else "/$it") }
            assertEquals(path, input.raw)
            assertEquals("tl.rulate.ru", result.host)
        }
    }

    @Test fun fullAndNetworkPathUrlsRequireExactPathAndQueryRoundTrips() = runBlocking {
        for (path in listOf("$site/book/96797/?edition=2#reviews", "//tl.rulate.ru/book/96797/?edition=2")) {
            val input = checkedNovelAppLinkInput(path, site)
            assertTrue(input.absolute)
            val result = checkedNovelAppLinkUrl(input) { if (it.startsWith("//")) "https:$it" else it }
            assertEquals("/book/96797/", result.encodedPath)
            assertEquals("edition=2", result.encodedQuery)
            assertEquals(path, input.raw)
        }
    }

    @Test fun literalSourceAuthoritiesPermitEncodedPathsAndQueriesWithoutChangingRawIdentity() = runBlocking {
        for (path in listOf("$site/book/a%2Fb?edition=two%20parts", "$site/book/a%252Fb?edition=2",
            "//tl.rulate.ru/book/a%2Fb?edition=2")) {
            val input = checkedNovelAppLinkInput(path, site)
            val result = checkedNovelAppLinkUrl(input) { if (it.startsWith("//")) "https:$it" else it }
            assertEquals(path, input.raw)
            assertEquals(input.url.encodedPath, result.encodedPath)
            assertEquals(input.url.encodedQuery, result.encodedQuery)
        }
    }

    @Test fun encodedAuthoritiesInsideLiteralAbsoluteUrlsRemainRejected() {
        for (path in listOf("https://%74l.rulate.ru/book/96797/", "https://tl%2Erulate.ru/book/96797/",
            "https://tl.rulate.ru%3A443/book/96797/", "//%74l.rulate.ru/book/96797/",
            "https://%2F%2Ftl.rulate.ru/book/96797/", "https://user%40tl.rulate.ru@tl.rulate.ru/book/96797/")) {
            try {
                checkedNovelAppLinkInput(path, site)
                fail("Expected encoded authority rejection")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun absenceOfResolveUrlFallsBackOnlyToTheCheckedSourceRelativeUrl() = runBlocking {
        var calls = 0
        val result = checkedNovelAppLinkUrl(checkedNovelAppLinkInput("/novel/one?edition=2", site)) { calls++; null }
        assertEquals("$site/novel/one?edition=2", result.toString())
        assertEquals(1, calls)
    }

    @Test fun invalidIngressIsRejectedBeforeAnyResolverOrMetadataCallback() = runBlocking {
        var callbacks = 0
        for (path in listOf("", " ", " 96797", "96797 ", "a".repeat(2049), "96797|||chapter/1",
            "https://elsewhere.invalid/book/96797/", "//elsewhere.invalid/book/96797/",
            "http://tl.rulate.ru/book/96797/", "file:///96797", "data:text/plain,title", "javascript:alert(1)",
            "https:/tl.rulate.ru/book/96797", "https:tl.rulate.ru/book/96797", "https://user:pass@tl.rulate.ru/book/96797/",
            "https://tl.rulate.ru:8443/book/96797/", "\\\\elsewhere.invalid\\book", "%2F%2Felsewhere.invalid/book/1",
            "%252f%252felsewhere.invalid/book/1", "https%3A%2F%2Felsewhere.invalid/book/1",
            "%2F%2Ftl.rulate.ru/book/1", "96797\n", "/book/%0a96797", "/book/%250d96797", "/book/\u007f96797")) {
            try {
                val input = checkedNovelAppLinkInput(path, site)
                checkedNovelAppLinkUrl(input) { callbacks++; site + it }
                fail("Expected invalid input: $path")
            } catch (_: IllegalArgumentException) {
                assertEquals(0, callbacks)
            }
        }
    }

    @Test fun aResolverReturningAnInvalidUrlCannotTriggerTheAbsenceFallback() = runBlocking {
        val input = checkedNovelAppLinkInput("96797", site)
        for (result in listOf("", "  ", "https://elsewhere.invalid/book/96797/", "//elsewhere.invalid/book/96797/",
            "http://tl.rulate.ru/book/96797/", "https://user:pass@tl.rulate.ru/book/96797/",
            "$site/book/96797/\n", "data:text/plain,title", "%2F%2Felsewhere.invalid/book/1")) {
            var calls = 0
            try {
                checkedNovelAppLinkUrl(input) { calls++; result }
                fail("Expected invalid resolver result")
            } catch (_: IllegalArgumentException) {
                assertEquals(1, calls)
            }
        }
    }

    @Test fun fullSourceUrlsCannotResolveToAnotherTitleOrQuery() = runBlocking {
        val input = checkedNovelAppLinkInput("$site/book/96797/?edition=2", site)
        for (result in listOf("$site/book/96798/?edition=2", "$site/book/96797/?edition=3", "$site/book/96797/")) {
            try {
                checkedNovelAppLinkUrl(input) { result }
                fail("Expected exact identity mismatch")
            } catch (_: IllegalArgumentException) {
                assertEquals("$site/book/96797/?edition=2", input.raw)
            }
        }
    }

    @Test fun invalidDeclaredWebsitesCannotValidateAnAppLink() {
        for (website in listOf(null, "http://tl.rulate.ru", "https://user:pass@tl.rulate.ru", "not a website")) {
            try {
                checkedNovelAppLinkInput("96797", website)
                fail("Expected invalid source website")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun unsupportedResolverResultsAndCancellationDoNotBecomeAbsence() = runBlocking {
        val input = checkedNovelAppLinkInput("96797", site)
        val cancellation = CancellationException("cancelled")
        try {
            checkedNovelAppLinkUrl(input) { throw cancellation }
            fail("Expected cancellation")
        } catch (error: CancellationException) {
            assertSame(cancellation, error)
        }
        try {
            checkedNovelAppLinkUrl(input) { error("Unsupported novel link") }
            fail("Expected unsupported result")
        } catch (error: IllegalStateException) {
            assertEquals("Unsupported novel link", error.message)
        }
    }
}
