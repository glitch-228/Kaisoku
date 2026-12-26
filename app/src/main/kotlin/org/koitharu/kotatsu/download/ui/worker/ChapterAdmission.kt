package org.koitharu.kotatsu.download.ui.worker

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable

/** Parallel page producers share one chapter slot, including after a pause or challenge. */
internal class ChapterAdmission(private val acquire: suspend () -> Closeable) {
    private val lock = Mutex()
    private var held: Closeable? = null
    private var active = false

    suspend fun begin() = lock.withLock {
        check(!active)
        held = acquire()
        active = true
    }

    suspend fun release() = lock.withLock {
        held?.close()
        held = null
    }

    suspend fun resume() = lock.withLock {
        if (active && held == null) held = acquire()
    }

    fun finish() {
        // Called only after structured child jobs have terminated, including cancellation.
        held?.close()
        held = null
        active = false
    }
}
