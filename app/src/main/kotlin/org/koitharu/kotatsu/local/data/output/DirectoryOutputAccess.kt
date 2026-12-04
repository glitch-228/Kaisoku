package org.koitharu.kotatsu.local.data.output

import java.io.Closeable
import java.io.File

/** A stale downloader index must never overwrite a destructive chapter edit. */
internal object DirectoryOutputAccess {
    private class State(var open: Int = 0, var deleting: Boolean = false)
    private val lock = Any()
    private val roots = HashMap<String, State>()

    fun <T> open(root: File, create: () -> T): Entry<T> {
        val key = root.canonicalPath
        return synchronized(lock) {
            check(roots[key]?.deleting != true) { "Chapter deletion is in progress; try the download again afterward" }
            val value = create()
            val state = roots.getOrPut(key) { State() }
            state.open++
            Entry(key, value)
        }
    }

    class Entry<T> internal constructor(private val key: String, val value: T) : Closeable {
        @Volatile private var closed = false

        fun checkOpen() = check(!closed) { "The chapter output is closed" }

        suspend fun <R> deleting(block: suspend () -> R): R {
            synchronized(lock) {
                checkOpen()
                val state = checkNotNull(roots[key])
                check(state.open == 1 && !state.deleting) { "Finish or cancel downloads before deleting chapters" }
                state.deleting = true
            }
            try { return block() }
            finally {
                synchronized(lock) {
                    roots[key]?.let { state ->
                        state.deleting = false
                        if (state.open == 0) roots.remove(key)
                    }
                }
            }
        }

        override fun close() = synchronized(lock) {
            if (!closed) {
                closed = true
                val state = checkNotNull(roots[key])
                if (--state.open == 0 && !state.deleting) roots.remove(key)
            }
        }
    }
}
