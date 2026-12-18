package org.koitharu.kotatsu.download.ui.dialog

// Keep the maximum selectable even when it falls between steps.
internal fun chapterDownloadCounts(max: Int) = sequence {
    if (max <= 0) return@sequence
    yield(1)
    if (max == 1) return@sequence
    var count = 5
    while (count < max) {
        yield(count)
        count += when {
            count < 20 -> 5
            count < 60 -> 10
            count < 200 -> 20
            count < 500 -> 50
            count < 2_000 -> 100
            count < 10_000 -> 500
            else -> maxOf(1_000, count / 10)
        }.coerceAtMost(max - count)
    }
    yield(max)
}
