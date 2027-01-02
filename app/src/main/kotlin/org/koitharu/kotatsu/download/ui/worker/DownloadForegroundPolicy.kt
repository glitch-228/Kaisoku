package org.koitharu.kotatsu.download.ui.worker

import kotlinx.coroutines.CancellationException

internal object DownloadForegroundPolicy {
    /** Three total attempts; never turn cancellation or a permanent permission failure into a retry loop. */
    fun canRetry(error: Throwable, sdk: Int, attempt: Int): Boolean {
        if (sdk < 31 || attempt >= 2 || attempt < 0) return false
        var current: Throwable? = error
        var refused = false
        val seen = HashSet<Throwable>()
        repeat(16) {
            val cause = current ?: return refused
            if (!seen.add(cause)) return refused
            if (cause is CancellationException || cause is SecurityException) return false
            if (isStartRefusal(cause)) refused = true
            current = cause.cause
        }
        return false
    }

    private fun isStartRefusal(error: Throwable): Boolean {
        // Do not resolve an Android12-only class when the worker is loaded on an older device.
        var type: Class<*>? = error.javaClass
        repeat(8) {
            val current = type ?: return false
            if (current.name == "android.app.ForegroundServiceStartNotAllowedException") return true
            type = current.superclass
        }
        return false
    }
}
