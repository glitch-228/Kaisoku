package org.koitharu.kotatsu.list.domain

// The scroll thumb represents the entire filtered library. Extra badges and progress
// only need a small window around the current grid row.
internal const val LIBRARY_BLOCK = 48

internal fun libraryWindow(first: Int, last: Int, size: Int): IntRange {
    if (size <= 0 || first !in 0 until size) return IntRange.EMPTY
    val start = (first / LIBRARY_BLOCK - 1).coerceAtLeast(0) * LIBRARY_BLOCK
    val end = ((last.coerceIn(first, size - 1).toLong() / LIBRARY_BLOCK + 2) * LIBRARY_BLOCK)
        .coerceAtMost(size.toLong()).toInt()
    return start until end
}
