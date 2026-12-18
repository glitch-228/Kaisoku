package org.koitharu.kotatsu.stats.data

import androidx.room.Dao
import androidx.room.MapColumn
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import kotlin.collections.forEach

@Dao
abstract class StatsDao {

    // Keyset pagination bounds memory without rescanning an ever-growing OFFSET. Hidden/adult titles
    // and deleted history are excluded before their data can enter either the recap or its share card.
    @Query("""
        SELECT s.manga_id, m.title, s.started_at, s.duration, s.pages
        FROM stats s JOIN manga m ON m.manga_id = s.manga_id
        JOIN history h ON h.manga_id = s.manga_id
        WHERE h.deleted_at = 0 AND m.nsfw = 0 AND COALESCE(m.content_rating, '') != 'ADULT'
          AND s.started_at < :until AND s.duration >= 0
          AND (s.started_at >= :since OR s.duration > :since - s.started_at)
          AND (s.manga_id > :afterManga OR (s.manga_id = :afterManga AND s.started_at > :afterTime))
          AND NOT EXISTS (SELECT 1 FROM favourites f JOIN favourite_categories c ON c.category_id = f.category_id
              WHERE f.manga_id = s.manga_id AND f.deleted_at = 0 AND c.deleted_at = 0 AND c.show_in_lib = 0)
        ORDER BY s.manga_id, s.started_at LIMIT 500
    """)
    abstract suspend fun recapSessions(since: Long, until: Long, afterManga: Long, afterTime: Long): List<RecapSession>

    @Query("""
        SELECT MIN(s.started_at) FROM stats s JOIN manga m ON m.manga_id = s.manga_id
        JOIN history h ON h.manga_id = s.manga_id WHERE h.deleted_at = 0 AND m.nsfw = 0
          AND COALESCE(m.content_rating, '') != 'ADULT'
          AND NOT EXISTS (SELECT 1 FROM favourites f JOIN favourite_categories c ON c.category_id = f.category_id
              WHERE f.manga_id = s.manga_id AND f.deleted_at = 0 AND c.deleted_at = 0 AND c.show_in_lib = 0)
    """)
    abstract suspend fun firstRecordedSession(): Long?

	@Query("SELECT * FROM stats WHERE manga_id = :mangaId ORDER BY started_at")
	abstract suspend fun findAll(mangaId: Long): List<StatsEntity>

	@Query("SELECT IFNULL(SUM(pages),0) FROM stats WHERE manga_id = :mangaId")
	abstract suspend fun getReadPagesCount(mangaId: Long): Int

	@Query("SELECT IFNULL(SUM(duration)/SUM(pages), 0) FROM stats WHERE manga_id = :mangaId")
	abstract suspend fun getAverageTimePerPage(mangaId: Long): Long

	@Query("SELECT IFNULL(SUM(duration)/SUM(pages), 0) FROM stats")
	abstract suspend fun getAverageTimePerPage(): Long

	@Query("DELETE FROM stats")
	abstract suspend fun clear()

	@Query("SELECT COUNT(*) FROM stats WHERE manga_id = :mangaId")
	abstract fun observeRowCount(mangaId: Long): Flow<Int>

	@Upsert
	abstract suspend fun upsert(entity: StatsEntity)

	/** Preserve sessions even when the source/edition identity merge deliberately retains the old title. */
	@Transaction
	open suspend fun move(oldMangaId: Long, newMangaId: Long) {
		if (oldMangaId == newMangaId) return
		mergeOverlappingSessions(oldMangaId, newMangaId)
		copySessions(oldMangaId, newMangaId)
		deleteSessions(oldMangaId)
	}

	// Equal timestamps can be a replicated session: summing would manufacture reading credit.
	@Query("""
		UPDATE stats SET
			duration = MAX(duration, COALESCE((SELECT s.duration FROM stats s
				WHERE s.manga_id = :oldMangaId AND s.started_at = stats.started_at), duration)),
			pages = MAX(pages, COALESCE((SELECT s.pages FROM stats s
				WHERE s.manga_id = :oldMangaId AND s.started_at = stats.started_at), pages))
		WHERE manga_id = :newMangaId
	""")
	protected abstract suspend fun mergeOverlappingSessions(oldMangaId: Long, newMangaId: Long)

	@Query("""
		INSERT OR IGNORE INTO stats(manga_id, started_at, duration, pages)
		SELECT :newMangaId, started_at, duration, pages FROM stats WHERE manga_id = :oldMangaId
	""")
	protected abstract suspend fun copySessions(oldMangaId: Long, newMangaId: Long)

	@Query("DELETE FROM stats WHERE manga_id = :mangaId")
	protected abstract suspend fun deleteSessions(mangaId: Long)

	suspend fun getDurationStats(
		fromDate: Long,
		isNsfw: Boolean?,
		favouriteCategories: Set<Long>
	): Map<MangaEntity, Long> {
		val conditions = ArrayList<String>()
		conditions.add("(SELECT deleted_at FROM history WHERE history.manga_id = stats.manga_id) = 0")
		conditions.add("stats.started_at >= $fromDate")
		if (favouriteCategories.isNotEmpty()) {
			val ids = favouriteCategories.joinToString(",")
			conditions.add("stats.manga_id IN (SELECT manga_id FROM favourites WHERE category_id IN ($ids))")
		}
		if (isNsfw != null) {
			val flag = if (isNsfw) 1 else 0
			conditions.add("manga.nsfw = $flag")
		}
		val where = conditions.joinToString(separator = " AND ")
		val query = SimpleSQLiteQuery(
			"SELECT manga.*, SUM(duration) AS d FROM stats LEFT JOIN manga ON manga.manga_id = stats.manga_id WHERE $where GROUP BY manga.manga_id ORDER BY d DESC",
		)
		return getDurationStatsImpl(query)
	}

	@RawQuery
	protected abstract suspend fun getDurationStatsImpl(
		query: SupportSQLiteQuery
	): Map<@MapColumn("manga") MangaEntity, @MapColumn("d") Long>

	suspend fun getTagDurationStats(
		fromDate: Long,
		isNsfw: Boolean?,
		favouriteCategories: Set<Long>
	): Map<String, Long> {
		val conditions = ArrayList<String>()
		conditions.add("(SELECT deleted_at FROM history WHERE history.manga_id = stats.manga_id) = 0")
		conditions.add("stats.started_at >= $fromDate")
		if (favouriteCategories.isNotEmpty()) {
			val ids = favouriteCategories.joinToString(",")
			conditions.add("stats.manga_id IN (SELECT manga_id FROM favourites WHERE category_id IN ($ids))")
		}
		if (isNsfw != null) {
			val flag = if (isNsfw) 1 else 0
			conditions.add("manga.nsfw = $flag")
		}
		val where = conditions.joinToString(separator = " AND ")
		val query = SimpleSQLiteQuery(
			"SELECT tags.title AS tag_name, SUM(stats.duration) AS d " +
				"FROM stats " +
				"LEFT JOIN manga ON manga.manga_id = stats.manga_id " +
				"LEFT JOIN manga_tags ON manga_tags.manga_id = manga.manga_id " +
				"LEFT JOIN tags ON tags.tag_id = manga_tags.tag_id " +
				"WHERE $where AND tags.title IS NOT NULL " +
				"GROUP BY tags.tag_id ORDER BY d DESC",
		)
		return getTagDurationStatsImpl(query)
	}

	@RawQuery
	protected abstract suspend fun getTagDurationStatsImpl(
		query: SupportSQLiteQuery
	): Map<@MapColumn("tag_name") String, @MapColumn("d") Long>

	@Query("SELECT * FROM stats ORDER BY started_at LIMIT :limit OFFSET :offset")
	protected abstract suspend fun findAll(offset: Int, limit: Int): List<StatsEntity>
	fun dumpEnabled(): Flow<StatsEntity> = flow {
		val window = 10
		var offset = 0
		while (currentCoroutineContext().isActive) {
			val list = findAll(offset, window)
			if (list.isEmpty()) {
				break
			}
			offset += window
			list.forEach { emit(it) }
		}
	}
}
