package org.koitharu.kotatsu.stats.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koitharu.kotatsu.stats.domain.RecapAccumulator
import org.koitharu.kotatsu.stats.domain.ReadingRecap
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.stats.domain.StatsPeriod
import org.koitharu.kotatsu.stats.domain.StatsRecord
import java.util.NavigableMap
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject

class StatsRepository @Inject constructor(
	private val settings: AppSettings,
	private val db: MangaDatabase,
) {

    suspend fun getReadingRecap(year: Int): ReadingRecap {
        // Bounded read batches must not hold Room's write transaction for the whole library.
        val accumulator = RecapAccumulator(year)
        var afterManga = Long.MIN_VALUE
        var afterTime = Long.MIN_VALUE
        while (true) {
            currentCoroutineContext().ensureActive()
            val rows = db.getStatsDao().recapSessions(accumulator.boundaries.first(), accumulator.boundaries.last(),
                afterManga, afterTime)
            if (rows.isEmpty()) break
            rows.forEach { accumulator.add(it.mangaId, it.title, it.startedAt, it.duration, it.pages) }
            val last = rows.last()
            afterManga = last.mangaId
            afterTime = last.startedAt
        }
        return accumulator.finish()
    }

    suspend fun firstRecordedSession(): Long? = db.getStatsDao().firstRecordedSession()

	suspend fun getReadingStats(
		period: StatsPeriod,
		categories: Set<Long>,
		byGenre: Boolean = false,
	): List<StatsRecord> {
		val fromDate = if (period == StatsPeriod.ALL) {
			0L
		} else {
			System.currentTimeMillis() - TimeUnit.DAYS.toMillis(period.days.toLong())
		}
		if (byGenre) {
			val stats = db.getStatsDao().getTagDurationStats(fromDate, null, categories)
			val total = stats.values.sum()
			val result = ArrayList<StatsRecord>(stats.size)
			var other = StatsRecord(manga = null, tagName = null, duration = 0)
			for ((tagName, duration) in stats) {
				val percent = duration.toDouble() / total
				if (percent < 0.05) {
					other = other.copy(duration = other.duration + duration)
				} else {
					result += StatsRecord(
						manga = null,
						tagName = tagName,
						duration = duration,
					)
				}
			}
			if (other.duration != 0L) {
				result += other
			}
			return result
		}
		val stats = db.getStatsDao().getDurationStats(fromDate, null, categories)
		val result = ArrayList<StatsRecord>(stats.size)
		var other = StatsRecord(manga = null, tagName = null, duration = 0)
		val total = stats.values.sum()
		for ((mangaEntity, duration) in stats) {
			val manga = mangaEntity.toManga(emptySet(), null)
			val percent = duration.toDouble() / total
			if (percent < 0.05) {
				other = other.copy(
					duration = other.duration + duration,
					titleCount = other.titleCount + if (duration > 0) 1 else 0,
				)
			} else {
				result += StatsRecord(
					manga = manga,
					duration = duration,
				)
			}
		}
		if (other.duration != 0L) {
			result += other
		}
		return result
	}

	suspend fun getTimePerPage(mangaId: Long): Long = db.withTransaction {
		val dao = db.getStatsDao()
		val pages = dao.getReadPagesCount(mangaId)
		val time = if (pages >= 10) {
			dao.getAverageTimePerPage(mangaId)
		} else {
			dao.getAverageTimePerPage()
		}
		time
	}

	suspend fun getTotalPagesRead(mangaId: Long): Int {
		return db.getStatsDao().getReadPagesCount(mangaId)
	}

	suspend fun getMangaTimeline(mangaId: Long): NavigableMap<Long, Int> {
		val entities = db.getStatsDao().findAll(mangaId)
		val map = TreeMap<Long, Int>()
		for (e in entities) {
			map[e.startedAt] = e.pages
		}
		return map
	}

	suspend fun clearStats() {
		db.getStatsDao().clear()
	}

	fun observeHasStats(mangaId: Long): Flow<Boolean> = settings.observeAsFlow(AppSettings.KEY_STATS_ENABLED) {
		isStatsEnabled
	}.flatMapLatest { isEnabled ->
		if (isEnabled) {
			db.getStatsDao().observeRowCount(mangaId).map { it > 0 }
		} else {
			flowOf(false)
		}
	}.distinctUntilChanged()
}
