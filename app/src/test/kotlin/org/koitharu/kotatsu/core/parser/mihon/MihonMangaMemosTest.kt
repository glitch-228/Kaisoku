package org.koitharu.kotatsu.core.parser.mihon

import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MihonMangaMemosTest {
    @Test
    fun catalogueMemoSurvivesConversionWithoutAnotherSearchOrIdentityChange() = runTest {
        val original = manga("25", "/manga/martial-peak/")
        val cache = MihonMangaMemos { error("Warm cache must not search") }
        cache.remember(original)
        val seed = manga("25")
        cache.restore(seed)
        assertEquals("25", seed.url)
        assertSame(original.memo, seed.memo)
    }

    @Test
    fun coldNumericTitleRecoversOnlyItsExactSourceIdentity() = runTest {
        var calls = 0
        val original = manga("25", "/manga/martial-peak/")
        val cache = MihonMangaMemos {
            calls++
            assertEquals("Same title", it)
            listOf(manga("26", "/different-edition/"), original)
        }
        val seed = manga("25")
        cache.restore(seed)
        cache.restore(manga("25"))
        assertEquals(1, calls)
        assertEquals("25", seed.url)
        assertEquals(original.memo, seed.memo)
    }

    @Test
    fun matchingNamesAndConflictingExactMatchesCannotSupplyMemo() = runTest {
        for (candidates in listOf(
            listOf(manga("26", "/wrong/")),
            listOf(manga("25", "/one/"), manga("25", "/another/")),
        )) {
            val cache = MihonMangaMemos { candidates }
            val seed = manga("25")
            cache.restore(seed)
            assertTrue(seed.memo.isEmpty())
            assertEquals("25", seed.url)
        }
    }

    @Test
    fun pathKeysAndAlreadyPopulatedSeedsNeedNoRecoverySearch() = runTest {
        val cache = MihonMangaMemos { error("Must not search") }
        val path = manga("/manga/work/")
        cache.restore(path)
        val populated = manga("25", "/manga/work/")
        cache.restore(populated)
        val again = manga("25")
        cache.restore(again)
        assertEquals(populated.memo, again.memo)
    }

    @Test
    fun unsuccessfulRecoveryIsBoundedByCooldownAndFreshDiscoveryCanResolveIt() = runTest {
        var time = 0L
        var calls = 0
        val cache = MihonMangaMemos(now = { time }) { calls++; emptyList() }
        repeat(3) { cache.restore(manga("25")) }
        assertEquals(1, calls)
        time = 60_000
        cache.restore(manga("25"))
        assertEquals(2, calls)
        val fresh = manga("25", "/fresh/")
        cache.remember(fresh)
        val seed = manga("25")
        cache.restore(seed)
        assertEquals(fresh.memo, seed.memo)
        assertEquals(2, calls)
    }

    @Test
    fun recoveryFailureDoesNotChangeSeedButCancellationStillPropagates() = runTest {
        for (failure in listOf(IOException("Offline"), AbstractMethodError("Optional search"))) {
            val cache = MihonMangaMemos { throw failure }
            val seed = manga("25")
            cache.restore(seed)
            assertTrue(seed.memo.isEmpty())
            assertEquals("25", seed.url)
        }
        val cancellation = CancellationException("Title changed")
        val cache = MihonMangaMemos { throw cancellation }
        assertSame(cancellation, runCatching { cache.restore(manga("25")) }.exceptionOrNull())
        val fatal = AssertionError("Fatal fixture")
        val fatalCache = MihonMangaMemos { throw fatal }
        assertSame(fatal, runCatching { fatalCache.restore(manga("25")) }.exceptionOrNull())
    }

    @Test
    fun lruAndMemoSizeAreBoundedAndEmptyUpdatesDoNotEraseUsefulMemo() = runTest {
        var calls = 0
        val cache = MihonMangaMemos(maxEntries = 2, maxMemoChars = 64) { calls++; emptyList() }
        cache.remember(manga("25", "/one/"))
        cache.remember(manga("26", "/two/"))
        cache.restore(manga("25"))
        cache.remember(manga("27", "/three/"))
        cache.restore(manga("26"))
        assertEquals(1, calls)
        cache.remember(manga("28", "x".repeat(100)))
        cache.restore(manga("28"))
        assertEquals(2, calls)
        cache.remember(manga("29", "/keep/"))
        cache.remember(manga("29"))
        val seed = manga("29")
        cache.restore(seed)
        assertEquals(JsonPrimitive("/keep/"), seed.memo["path"])
        assertEquals(2, calls)
    }

    @Test
    fun totalMemoBudgetAndOversizedRecoveryPagesCannotRetainUnboundedMetadata() = runTest {
        var calls = 0
        val cache = MihonMangaMemos(maxEntries = 10, maxMemoChars = 24, maxTotalMemoChars = 40) {
            calls++
            List(501) { manga("25", "/one/") }
        }
        cache.remember(manga("25", "/one/"))
        cache.remember(manga("26", "/two/"))
        cache.remember(manga("27", "/three/"))
        val evicted = manga("25")
        cache.restore(evicted)
        assertEquals(1, calls)
        assertTrue(evicted.memo.isEmpty())
    }

    @Test
    fun cancelledRecoveryDoesNotSuppressTheNextAttempt() = runTest {
        var calls = 0
        val cache = MihonMangaMemos {
            if (++calls == 1) throw CancellationException("Navigation changed")
            listOf(manga("25", "/work/"))
        }
        assertTrue(runCatching { cache.restore(manga("25")) }.exceptionOrNull() is CancellationException)
        val seed = manga("25")
        cache.restore(seed)
        assertEquals(2, calls)
        assertTrue(seed.memo.isNotEmpty())
    }

    @Test
    fun freshCatalogueContextWinsOverAnOlderInflightRecovery() = runTest {
        lateinit var cache: MihonMangaMemos
        val fresh = manga("25", "/fresh/")
        cache = MihonMangaMemos {
            cache.remember(fresh)
            listOf(manga("25", "/old/"))
        }
        val seed = manga("25")
        cache.restore(seed)
        assertEquals(fresh.memo, seed.memo)
    }

    private fun manga(url: String, path: String? = null) = SManga.create().apply {
        this.url = url
        title = "Same title"
        if (path != null) memo = JsonObject(mapOf("path" to JsonPrimitive(path)))
    }
}
