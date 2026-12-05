package org.koitharu.kotatsu.core.network.webview

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CookiePersistenceTest {
    @Test fun lifecycleRequestsAreAsynchronousAndCoalesced() = runTest {
        var writes = 0
        val persistence = CookiePersistence(backgroundScope) { writes++ }
        repeat(100) { persistence.request() }
        assertEquals(0, writes)
        runCurrent()
        assertEquals(1, writes)
        persistence.request()
        runCurrent()
        assertEquals(2, writes)
    }

    @Test fun aWriteRequestedDuringPersistenceIsNotLost() = runTest {
        var writes = 0
        lateinit var persistence: CookiePersistence
        persistence = CookiePersistence(backgroundScope) {
            if (++writes == 1) persistence.request()
        }
        persistence.request()
        runCurrent()
        assertEquals(2, writes)
    }

    @Test fun persistenceFailureDoesNotStrandLaterRequests() = runTest {
        var writes = 0
        val persistence = CookiePersistence(backgroundScope) {
            if (++writes == 1) error("test disk failure")
        }
        persistence.request()
        runCurrent()
        persistence.request()
        runCurrent()
        assertEquals(2, writes)
    }
}
