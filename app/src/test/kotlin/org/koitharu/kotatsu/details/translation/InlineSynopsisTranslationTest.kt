package org.koitharu.kotatsu.details.translation

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.reader.translate.TextTranslationConfig
import org.koitharu.kotatsu.reader.translate.TranslateProvider

class InlineSynopsisTranslationTest {
    private class Cache : SynopsisTranslationCache {
        val values = mutableMapOf<String, String>()
        var operations = 0
        override fun read(key: String): String? { operations++; return values[key] }
        override fun write(key: String, text: String) { operations++; values[key] = text }
    }
    private fun config(target: String = "ru") = TextTranslationConfig(
        TranslateProvider.OPENAI_COMPATIBLE, "model", "auto", target,
        "https://example.test/translate", "secret-key", "X-Auth: private-value", 1,
    )

    @Test fun bindingAndRecreationAreReadOnlyAndTapTranslatesInPlaceThenRestoresWithoutMoreRequests() = runTest {
        val cache = Cache()
        val inputs = mutableListOf<String>()
        val service = SynopsisTranslationService(cache, { text, _, _ -> inputs += text; "Перевод" }, StandardTestDispatcher(testScheduler))
        val owner = InlineSynopsisTranslation(service, backgroundScope) { config() }
        owner.bind("source:edition", "原文 مرحبا")
        runCurrent()
        assertEquals(0, inputs.size)
        assertEquals(0, cache.operations)
        assertNull(owner.state.value.translation)
        owner.tap(true)
        runCurrent()
        assertEquals(listOf("原文 مرحبا"), inputs)
        assertEquals("Перевод", owner.state.value.translation)
        owner.bind("source:edition", "原文 مرحبا") // Activity recreation reuses the retained owner.
        runCurrent()
        assertEquals("Перевод", owner.state.value.translation)
        owner.tap(true); runCurrent()
        assertNull(owner.state.value.translation)
        assertTrue(owner.state.value.hasResult)
        owner.tap(true); runCurrent()
        assertEquals("Перевод", owner.state.value.translation)
        assertEquals(1, inputs.size)
        assertTrue(cache.values.values.all { it == "Перевод" }) // No presentation marker in persistent content.
    }

    @Test fun tapDuringLoadingCancelsAndNextTapCanRetry() = runTest {
        var cancelled = false
        var wait = true
        val service = SynopsisTranslationService(Cache(), { _, _, progress ->
            if (wait) {
                progress(1, 4)
                try { awaitCancellation() } finally { cancelled = true }
            }
            "Complete"
        }, StandardTestDispatcher(testScheduler))
        val owner = InlineSynopsisTranslation(service, backgroundScope) { config() }
        owner.bind("one", "source")
        owner.tap(true); runCurrent()
        assertTrue(owner.state.value.loading)
        assertEquals(1, owner.state.value.completedParts)
        owner.tap(true); runCurrent()
        assertTrue(cancelled)
        assertFalse(owner.state.value.loading)
        assertNull(owner.state.value.translation)
        wait = false
        owner.tap(true); runCurrent()
        assertEquals("Complete", owner.state.value.translation)
    }

    @Test fun sourceAndDescriptionChangesRetireOldResultsAndDoNotAutomaticallyTranslate() = runTest {
        var calls = 0
        val service = SynopsisTranslationService(Cache(), { _, _, _ -> calls++; "translated" }, StandardTestDispatcher(testScheduler))
        val owner = InlineSynopsisTranslation(service, backgroundScope) { config() }
        owner.bind("one", "first")
        owner.tap(true); runCurrent()
        owner.bind("two", "first"); runCurrent()
        assertNull(owner.state.value.translation)
        assertEquals(1, calls)
        owner.tap(true); runCurrent()
        owner.bind("two", "changed"); runCurrent()
        assertNull(owner.state.value.translation)
        assertEquals(1, calls) // Exact text cache reused, no new provider call for the other source.
    }

    @Test fun settingsChangesInvalidateResultsWithoutSendingAnythingUntilExplicitTap() = runTest {
        var target = "ru"
        var calls = 0
        val service = SynopsisTranslationService(Cache(), { _, configuration, _ -> calls++; configuration.targetLanguage }, StandardTestDispatcher(testScheduler))
        val owner = InlineSynopsisTranslation(service, backgroundScope) { config(target) }
        owner.bind("one", "source"); owner.tap(true); runCurrent()
        assertEquals("ru", owner.state.value.translation)
        target = "ar"
        owner.refreshConfiguration(); runCurrent()
        assertNull(owner.state.value.translation)
        assertEquals(1, calls)
        owner.tap(true); runCurrent()
        assertEquals("ar", owner.state.value.translation)
        assertEquals(2, calls)
    }

    @Test fun failuresKeepOriginalAndExposeRedactedCopyableDiagnostics() = runTest {
        val service = SynopsisTranslationService(Cache(), { _, _, _ ->
            throw IOException("secret-key private-value failed")
        }, StandardTestDispatcher(testScheduler))
        val owner = InlineSynopsisTranslation(service, backgroundScope) { config() }
        owner.bind("one", "Original"); owner.tap(true); runCurrent()
        assertNull(owner.state.value.translation)
        assertFalse(owner.state.value.loading)
        assertNotNull(owner.state.value.error)
        assertFalse(owner.state.value.error!!.contains("secret-key"))
        assertFalse(owner.state.value.error!!.contains("private-value"))
    }

    @Test fun sensitiveSessionsBypassCacheAndLockErasesEverythingIncludingLateResults() = runTest {
        val cache = Cache()
        val release = CompletableDeferred<String>()
        val service = SynopsisTranslationService(cache, { _, _, _ -> release.await() }, StandardTestDispatcher(testScheduler))
        val owner = InlineSynopsisTranslation(service, backgroundScope) { config() }
        owner.bind("encrypted", "Private text"); owner.tap(false); runCurrent()
        assertTrue(owner.state.value.sensitive)
        assertTrue(owner.state.value.loading)
        owner.close()
        release.complete("private result")
        runCurrent()
        assertNull(owner.state.value.translation)
        assertNull(owner.state.value.error)
        assertFalse(owner.state.value.loading)
        assertEquals(0, cache.operations)
        owner.tap(false); runCurrent()
        assertNull(owner.state.value.translation)
    }
    @Test fun crossThreadArchiveLockCannotBeOverwrittenByAQueuedResult() = runTest {
        repeat(32) {
            val cache = Cache()
            val release = CompletableDeferred<String>()
            val service = SynopsisTranslationService(cache, { _, _, _ -> release.await() }, StandardTestDispatcher(testScheduler))
            val owner = InlineSynopsisTranslation(service, backgroundScope) { config() }
            owner.bind("encrypted-$it", "Private text")
            owner.tap(false); runCurrent()
            val closer = kotlin.concurrent.thread(isDaemon = true) { owner.close() }
            release.complete("Private result")
            runCurrent()
            closer.join(2_000)
            assertFalse("Archive close must not wait on the UI dispatcher", closer.isAlive)
            runCurrent()
            assertNull(owner.state.value.translation)
            assertNull(owner.state.value.error)
            assertFalse(owner.state.value.loading)
            assertEquals(0, cache.operations)
        }
    }

}
