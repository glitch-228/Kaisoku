package org.koitharu.kotatsu.stats.domain

import java.util.Calendar
import java.util.TimeZone

data class RecapTitle(val id: Long, val title: String, val duration: Long)
data class ReadingRecap(
    val year: Int,
    val duration: Long,
    val pages: Long,
    val titles: Int,
    val monthlyDuration: List<Long>,
    val topTitles: List<RecapTitle>,
)

/** Uses existing recorded sessions; no estimates of completed books or inferred personalities. */
internal class RecapAccumulator(val year: Int, zone: TimeZone = TimeZone.getDefault()) {
    val boundaries = LongArray(13) { month ->
        Calendar.getInstance(zone).apply {
            clear()
            set(year, Calendar.JANUARY + month, 1, 0, 0, 0)
        }.timeInMillis
    }
    private val months = LongArray(12)
    private val titles = HashMap<Long, RecapTitle>()
    private var pages = 0L
    private var duration = 0L

    fun add(id: Long, title: String, startedAt: Long, elapsed: Long, pageCount: Int) {
        if (elapsed < 0 || startedAt < 0 || startedAt >= boundaries.last()) return
        val end = if (elapsed > Long.MAX_VALUE - startedAt) Long.MAX_VALUE else startedAt + elapsed
        val start = maxOf(startedAt, boundaries.first())
        val stop = minOf(end, boundaries.last())
        if (stop < start || (stop == start && startedAt !in boundaries.first() until boundaries.last())) return
        val clipped = (stop - start).coerceAtLeast(0)
        if (clipped == 0L && pageCount <= 0) return
        duration += clipped
        // Pages belong to the recorded start; splitting or proportional estimates would invent reading credit.
        if (startedAt >= boundaries.first()) pages += pageCount.coerceAtLeast(0)
        val old = titles[id]
        titles[id] = RecapTitle(id, title, (old?.duration ?: 0) + clipped)
        for (month in months.indices) {
            months[month] += (minOf(stop, boundaries[month + 1]) - maxOf(start, boundaries[month])).coerceAtLeast(0)
        }
    }

    fun finish(): ReadingRecap = ReadingRecap(year, duration, pages, titles.size, months.toList(),
        titles.values.sortedWith(compareByDescending<RecapTitle> { it.duration }.thenBy { it.id }).take(10))
}

internal data class Milestone(val current: Long, val reached: Long, val next: Long)

internal fun Long.milestone(unit: Long): Milestone {
    require(unit > 0)
    val current = coerceAtLeast(0)
    var base = unit
    while (base <= Long.MAX_VALUE / 10 && current >= base * 10) base *= 10
    val thresholds = listOf(1, 2, 5, 10).map { if (base > Long.MAX_VALUE / it) Long.MAX_VALUE else base * it }
    return Milestone(current, thresholds.lastOrNull { it <= current } ?: 0,
        thresholds.firstOrNull { it > current } ?: Long.MAX_VALUE)
}
