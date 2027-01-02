package org.koitharu.kotatsu.core.parser.mihon

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.model.TestMangaSource
import org.koitharu.kotatsu.parsers.exception.AuthRequiredException
import java.io.IOException

class MihonChapterRefreshTest {

    @Test
    fun staleChapterRetriesWithFreshMetadataForItsExactIdentity() = runTest {
        val saved = chapter("/same", "old")
        val fresh = chapter("/same", "fresh")
        var loads = 0
        var refreshes = 0
        val result = loadWithMihonChapterRefresh("/same", saved, load = {
            if (++loads == 1) throw HttpException(410)
            assertSame(fresh, it)
            assertEquals("/same", it.url)
            it.memo
        }, refresh = { refreshes++; listOf(chapter("/other", "other"), fresh) })
        assertEquals(JsonPrimitive("fresh"), result["reader"])
        assertEquals(2, loads)
        assertEquals(1, refreshes)
    }

    @Test
    fun healthyPagesDoNotRefreshOrReplaceMetadata() = runTest {
        val original = chapter("/same", "current")
        val result = loadWithMihonChapterRefresh("/same", original, load = { it.memo },
            refresh = { error("Healthy pages must not refresh") })
        assertSame(original.memo, result)
    }

    @Test
    fun missingOrAmbiguousExactIdentityNeverUsesAnotherEdition() = runTest {
        for (candidates in listOf(emptyList(), listOf(chapter("/other", "other")),
            listOf(chapter("/same", "a"), chapter("/same", "b")))) {
            val failure = HttpException(404)
            var loads = 0
            val result = runCatching { loadWithMihonChapterRefresh("/same", chapter("/same", "old"),
                load = { loads++; throw failure }, refresh = { candidates }) }
            assertSame(failure, result.exceptionOrNull())
            assertEquals(1, loads)
        }
    }

    @Test
    fun refreshedFailureIsFinalWithoutASecondRefresh() = runTest {
        var refreshes = 0
        var loads = 0
        val failure = HttpException(404)
        val result = runCatching { loadWithMihonChapterRefresh("/same", chapter("/same", "old"),
            load = { loads++; throw failure }, refresh = { refreshes++; listOf(chapter("/same", "new")) }) }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(2, loads)
        assertEquals(1, refreshes)
    }

    @Test
    fun authenticationRateLimitNetworkAndAbiFailuresDoNotRefresh() = runTest {
        for (failure in listOf(HttpException(401), HttpException(403), HttpException(429), HttpException(500),
            AuthRequiredException(TestMangaSource), IOException("Network unavailable"),
            IOException("Legacy linkage", AbstractMethodError("Fixture")), CancellationException("Cancelled"))) {
            val result = runCatching { loadWithMihonChapterRefresh("/same", chapter("/same", "old"),
                load = { throw failure }, refresh = { error("Must not refresh this failure") }) }
            assertSame(failure, result.exceptionOrNull())
        }
    }

    @Test
    fun cancellationDuringRefreshDoesNotRetryPages() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var loads = 0
        val operation = async {
            loadWithMihonChapterRefresh("/same", chapter("/same", "old"),
                load = { loads++; throw HttpException(404) }, refresh = {
                    started.complete(Unit)
                    release.await()
                    listOf(chapter("/same", "new"))
                })
        }
        started.await()
        operation.cancelAndJoin()
        assertEquals(1, loads)
    }

    private fun chapter(url: String, token: String) = SChapter.create().apply {
        this.url = url
        name = "Same visible name"
        chapter_number = 1f
        scanlator = "Same scanlator"
        memo = JsonObject(mapOf("reader" to JsonPrimitive(token)))
    }
}
