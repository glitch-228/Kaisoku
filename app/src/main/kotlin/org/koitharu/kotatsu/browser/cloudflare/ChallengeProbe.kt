package org.koitharu.kotatsu.browser.cloudflare

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Navigation may discard evaluateJavascript's callback; never strand the resolver on that page. */
internal suspend fun awaitChallengeProbe(evaluate: ((String?) -> Unit) -> Unit): String =
    withTimeoutOrNull(2_000L) {
        suspendCancellableCoroutine { continuation ->
            evaluate { raw ->
                if (continuation.isActive) continuation.resume(raw?.removeSurrounding("\"") ?: "wait")
            }
        }
    } ?: "wait"
