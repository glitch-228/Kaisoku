package org.koitharu.kotatsu.browser.cloudflare

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ChallengeProbeTest {
    @Test fun droppedNavigationCallbackTimesOutAndNextPageCanComplete() = runTest {
        var old: ((String?) -> Unit)? = null
        assertEquals("wait", awaitChallengeProbe { old = it })
        old?.invoke("\"ok\"") // A late callback must not resume a completed continuation.
        assertEquals("ok", awaitChallengeProbe { it("\"ok\"") })
    }

    @Test fun pendingChallengeIsNotTreatedAsCompletion() = runTest {
        for (state in listOf("wait", "anubis", "error")) {
            assertEquals(state, awaitChallengeProbe { it("\"$state\"") })
        }
        assertEquals("wait", awaitChallengeProbe { it(null) })
    }

    @Test fun closingTheActivityCancelsThePendingProbe() = runTest {
        var callback: ((String?) -> Unit)? = null
        val probe = async { awaitChallengeProbe { callback = it } }
        runCurrent()
        probe.cancel()
        probe.join()
        callback?.invoke("\"ok\"")
        assertTrue(probe.isCancelled)
    }
}
