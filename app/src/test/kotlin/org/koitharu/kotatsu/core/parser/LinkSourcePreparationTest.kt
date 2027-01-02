package org.koitharu.kotatsu.core.parser

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class LinkSourcePreparationTest {
    @Test
    fun consentedInstallEnablesExactlyTheResolvedSourceInOrder() = runTest {
        val events = ArrayList<String>()
        val source = prepareLinkSource(
            isAllowed = { true },
            install = { canCommit -> assertTrue(canCommit()); events += "install:lnreader:rulate-api" },
            resolve = { events += "resolve:lnreader:rulate-api"; "lnreader:rulate-api" },
            enable = { events += "enable:$it" },
        )
        assertEquals("lnreader:rulate-api", source)
        assertEquals(listOf("install:lnreader:rulate-api", "resolve:lnreader:rulate-api", "enable:lnreader:rulate-api"), events)
    }

    @Test
    fun removingTheRepositoryBeforeConfirmationDoesNotStartADownload() = runTest {
        var touched = false
        try {
            prepareLinkSource(isAllowed = { false }, install = { touched = true }, resolve = { touched = true }, enable = { touched = true })
            fail("Expected changed repository")
        } catch (_: IllegalStateException) {
            assertFalse(touched)
        }
    }

    @Test
    fun repositoryRemovalDuringDownloadInvalidatesCommitAndNeverEnables() = runTest {
        var repositoryPresent = true
        var enabled = false
        var resolved = false
        try {
            prepareLinkSource(
                isAllowed = { repositoryPresent },
                install = { canCommit ->
                    assertTrue(canCommit())
                    repositoryPresent = false
                    assertFalse(canCommit())
                },
                resolve = { resolved = true },
                enable = { enabled = true },
            )
            fail("Expected changed repository")
        } catch (_: IllegalStateException) {
            assertFalse(resolved)
            assertFalse(enabled)
        }
    }

    @Test
    fun cancellationInvalidatesAnUncooperativeDownloadCallbackAndDoesNotEnable() = runTest {
        val started = CompletableDeferred<() -> Boolean>()
        val finishDownload = CompletableDeferred<Unit>()
        var enabled = false
        var resolved = false
        val attempt = async {
            prepareLinkSource(isAllowed = { true }, install = { canCommit ->
                started.complete(canCommit)
                withContext(NonCancellable) { finishDownload.await() }
                assertFalse(canCommit())
            }, resolve = { resolved = true }, enable = { enabled = true })
        }
        val commit = started.await()
        assertTrue(commit())
        attempt.cancel()
        assertFalse(commit())
        finishDownload.complete(Unit)
        attempt.cancelAndJoin()
        assertFalse(resolved)
        assertFalse(enabled)
    }

    @Test
    fun aChangedSourcePolicyAfterInstallPreventsEnableAndTargetReplay() = runTest {
        var allowed = true
        var enabled = false
        try {
            prepareLinkSource(isAllowed = { allowed }, install = {}, resolve = {
                allowed = false
                "lnreader:rulate-api"
            }, enable = { enabled = true })
            fail("Expected changed policy")
        } catch (_: IllegalStateException) {
            assertFalse(enabled)
        }
    }

    @Test
    fun installationFailureDoesNotEnableAnotherSourceAsFallback() = runTest {
        var enabled = false
        try {
            prepareLinkSource(isAllowed = { true }, install = { error("signature mismatch") },
                resolve = { "another-source" }, enable = { enabled = true })
            fail("Expected install failure")
        } catch (error: IllegalStateException) {
            assertEquals("signature mismatch", error.message)
            assertFalse(enabled)
        }
    }
}
