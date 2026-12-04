package org.koitharu.kotatsu.reader.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HiddenPageScannerTest {
    @get:Rule val folder = TemporaryFolder()
    private fun store() = HiddenPagesStore(File(folder.root, "hidden.json"))
    private fun content(hash: String = "same") = HiddenPageContent(hash, 100, null)

    @Test fun ruleRemovalAndSettingsChangesRecheckKnownFiles() = runTest {
        val store = store()
        var enabled = true
        val policy = MutableSharedFlow<Unit>()
        val scanner = HiddenPageScanner(store, backgroundScope, { enabled }, policy) { _, _ -> content() }
        runCurrent()
        assertFalse(scanner.check(1, "cached-chapter-1"))
        assertFalse(scanner.check(2, "cached-chapter-2"))
        assertTrue(scanner.hide(1, "cached-chapter-1", "Title"))
        runCurrent()
        assertEquals(setOf(1L, 2L), scanner.ids.value)
        enabled = false; policy.emit(Unit); runCurrent()
        assertTrue(scanner.ids.value.isEmpty())
        enabled = true; policy.emit(Unit); runCurrent()
        assertEquals(setOf(1L, 2L), scanner.ids.value)
        store.remove(listOf("same")); runCurrent()
        assertTrue(scanner.ids.value.isEmpty())
    }

    @Test fun anOldExactRuleUpgradesOnlyFromItsOriginalFile() = runTest {
        val store = store()
        store.add(HiddenPage("original", 100, 10, "Title"))
        val samples = ByteArray(HiddenPageFingerprint.SAMPLE_BYTES) { (it % 251).toByte() }
        val visual = HiddenPageFingerprint(1, .75, samples)
        val scanner = HiddenPageScanner(store, backgroundScope, { true }, MutableSharedFlow()) { value, _ ->
            HiddenPageContent(if (value == "original-file") "original" else "resized", 100, visual)
        }
        runCurrent()
        assertFalse(scanner.check(2, "resized-file"))
        assertNull(store.all().single().fingerprint)
        scanner.check(1, "original-file"); runCurrent()
        assertNotNull(store.all().single().fingerprint)
        assertEquals(setOf(1L, 2L), scanner.ids.value)
        assertArrayEquals(samples, HiddenPagesStore(File(folder.root, "hidden.json")).all().single().fingerprint!!.samples)
    }

    @Test fun clearingRulesDuringAReadRejectsTheOldResult() = runTest {
        val store = store()
        store.add(HiddenPage("same", 100, 10, "T"))
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val scanner = HiddenPageScanner(store, backgroundScope, { true }, MutableSharedFlow()) { _, _ ->
            entered.complete(Unit); release.await(); content()
        }
        runCurrent()
        val check = async { scanner.check(1, "cached") }
        entered.await()
        store.clear(); runCurrent(); release.complete(Unit)
        assertFalse(check.await())
        runCurrent()
        assertTrue(scanner.ids.value.isEmpty())
    }

    @Test fun oneUnreadableFileDoesNotStopObservingLaterRules() = runTest {
        val store = store()
        val scanner = HiddenPageScanner(store, backgroundScope, { true }, MutableSharedFlow()) { value, _ ->
            if (value == "missing") throw java.io.IOException("gone") else content()
        }
        runCurrent()
        scanner.check(1, "missing"); scanner.check(2, "available")
        store.add(HiddenPage("same", 100, 10, "T")); runCurrent()
        assertEquals(setOf(2L), scanner.ids.value)
        store.clear(); runCurrent()
        assertTrue(scanner.ids.value.isEmpty())
    }

    @Test fun addingAnotherRuleDoesNotTemporarilyReinsertAlreadyHiddenPages() = runTest {
        val store = store()
        store.add(HiddenPage("same", 100, 10, "T"))
        val scanner = HiddenPageScanner(store, backgroundScope, { true }, MutableSharedFlow()) { _, _ -> content() }
        runCurrent(); assertTrue(scanner.check(1, "cached"))
        val seen = mutableListOf<Set<Long>>()
        val observer = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            scanner.ids.collect { seen += it }
        }
        store.add(HiddenPage("other", 100, 11, "Other")); runCurrent()
        assertTrue(seen.all { 1L in it })
        observer.cancel()
    }

    @Test fun aKnownExactFileNeverNeedsVisualDecoding() = runTest {
        val store = store()
        val visual = HiddenPageFingerprint(1, .75, ByteArray(HiddenPageFingerprint.SAMPLE_BYTES))
        store.add(HiddenPage("same", 100, 10, "T", visual))
        val scanner = HiddenPageScanner(store, backgroundScope, { true }, MutableSharedFlow()) { _, needVisual ->
            assertFalse("Exact-match fast path decoded a bitmap", needVisual)
            content()
        }
        runCurrent()
        assertTrue(scanner.check(1, "cached"))
    }

    @Test fun aFailedSaveDoesNotPublishOrRememberTheRule() {
        val directory = folder.newFolder("not-a-file")
        val store = HiddenPagesStore(directory)
        assertTrue(store.isEmpty())
        assertThrows(java.io.IOException::class.java) { store.add(HiddenPage("same", 100, 10, "T")) }
        assertTrue(store.isEmpty())
        assertEquals(0L, store.revision.value)
    }
}
