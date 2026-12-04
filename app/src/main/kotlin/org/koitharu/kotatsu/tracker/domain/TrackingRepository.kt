package org.koitharu.kotatsu.tracker.domain

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.parser.NativeSourceRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.mapItems
import org.koitharu.kotatsu.core.util.ext.toInstantOrNull
import org.koitharu.kotatsu.details.domain.ProgressUpdateUseCase
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.ifZero
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.data.toTrackingLogItem
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import org.koitharu.kotatsu.tracker.domain.model.TrackingLogItem
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

private const val NO_ID = 0L
private const val MAX_LOG_SIZE = 120
private const val MAX_STALE_UPDATE_DAYS = 90L

@Reusable
class TrackingRepository @Inject constructor(
    private val db: MangaDatabase,
    private val settings: AppSettings,
    private val progressUpdateUseCase: ProgressUpdateUseCase,
    @ApplicationContext private val context: Context,
    private val mangaRepositoryFactory: MangaRepository.Factory,
) {

    private var isGcCalled = AtomicBoolean(false)

    suspend fun getNewChaptersCount(mangaId: Long): Int {
        return db.getTracksDao().findNewChapters(mangaId)
    }

    suspend fun getNewChaptersCountMap(mangaIds: Collection<Long>): Map<Long, Int> {
        if (mangaIds.isEmpty()) {
            return emptyMap()
        }
        val tracks = db.getTracksDao().findAllByIds(mangaIds.toLongArray())
        return HashMap<Long, Int>(tracks.size).apply {
            for (track in tracks) {
                this[track.mangaId] = track.newChapters
            }
        }
    }

    fun observeNewChaptersCount(mangaId: Long): Flow<Int> {
        return db.getTracksDao().observeNewChapters(mangaId)
    }

    @Deprecated("")
    fun observeUpdatedMangaCount(): Flow<Int> {
        return db.getTracksDao().observeUpdateMangaCount()
            .onStart { gcIfNotCalled() }
    }

    fun observeUnreadUpdatesCount(): Flow<Int> {
        return db.getTrackLogsDao().observeUnreadCount()
    }

    fun observeUpdatedManga(limit: Int, filterOptions: Set<ListFilterOption>, unreadOnly: Boolean = false): Flow<List<MangaTracking>> {
        return db.getTracksDao().observeUpdatedManga(limit, filterOptions, unreadOnly)
            .mapItems {
                MangaTracking(
                    manga = it.manga.toManga(it.tags.toMangaTags(), null),
                    lastChapterId = it.track.lastChapterId,
                    lastCheck = it.track.lastCheckTime.toInstantOrNull(),
                    lastChapterDate = it.track.lastChapterDate.toInstantOrNull(),
                    newChapters = it.track.newChapters,
                )
            }.distinctUntilChanged()
            .onStart { gcIfNotCalled() }
    }

    suspend fun getTracks(
        offset: Int,
        limit: Int,
        minActivityTime: Long,
        staleCheckTime: Long,
    ): List<MangaTracking> {
        val result = ArrayList<MangaTracking>(if (limit == Int.MAX_VALUE) 16 else limit)
        var currentOffset = offset
        while (result.size < limit) {
            val window = db.getTracksDao().findAll(
                offset = currentOffset,
                limit = limit - result.size,
                minActivityTime = minActivityTime,
                staleCheckTime = staleCheckTime,
            )
            if (window.isEmpty()) break
            currentOffset += window.size
            for (item in window) {
                val manga = item.manga.toManga(emptySet(), null)
                if (isUpdateCheckingDisabled(manga)) continue
                result.add(
                    MangaTracking(
                        manga = manga,
                        lastChapterId = item.track.lastChapterId,
                        lastCheck = item.track.lastCheckTime.toInstantOrNull(),
                        lastChapterDate = item.track.lastChapterDate.toInstantOrNull(),
                        newChapters = item.track.newChapters,
                    ),
                )
                if (result.size >= limit) break
            }
        }
        return result
    }

    private fun isUpdateCheckingDisabled(manga: Manga): Boolean {
        val repository = mangaRepositoryFactory.create(manga.source)
        if (repository !is NativeSourceRepository) {
            return false // Non-parser sources (local, etc.) are not disabled
        }

        // Check if parser has DisableUpdateChecking ConfigKey
        val configKeys = repository.getConfigKeys()
        val disableKey = configKeys.filterIsInstance<ConfigKey.DisableUpdateChecking>().firstOrNull()
        return disableKey?.defaultValue == true
    }

    /** Every track with no known chapter for the silence [StaleTrackPolicy] goes by, however long ago. */
    suspend fun getSilentTrackIds(now: Long): Set<Long> {
        return db.getTracksDao().findIdsWithLastChapterBefore(StaleTrackPolicy.maxLastChapterDate(now)).toSet()
    }

    /**
     * Tracks to put through [StaleTrackPolicy]. Everything used here stays in the database while a source is failing:
     * failed checks keep the track's last chapter date and don't touch the stored chapter list.
     */
    suspend fun getStaleTrackCandidates(now: Long, excludeIds: Set<Long>): List<Pair<Manga, StaleTrackPolicy.Track>> {
        val rows = db.getTracksDao().findByLastChapterDate(
            minChapterDate = StaleTrackPolicy.minLastChapterDate(now),
            maxChapterDate = StaleTrackPolicy.maxLastChapterDate(now),
        )
        return rows.mapNotNull { row ->
            val manga = row.manga.toManga(emptySet(), null)
            if (manga.id in excludeIds || isUpdateCheckingDisabled(manga)) {
                return@mapNotNull null
            }
            manga to StaleTrackPolicy.Track(
                mangaId = manga.id,
                state = manga.state,
                lastChapterDate = row.track.lastChapterDate,
                lastLogTime = db.getTrackLogsDao().getLastLogTime(manga.id) ?: 0L,
                lastCheckTime = row.track.lastCheckTime,
                releaseDates = db.getChaptersDao().findUploadDates(manga.id, row.track.lastChapterId, RELEASE_DATES_LIMIT),
            )
        }
    }

    @Deprecated("")
    suspend fun getTrack(manga: Manga): MangaTracking {
        return getTrackOrNull(manga) ?: MangaTracking(
            manga = manga,
            lastChapterId = NO_ID,
            lastCheck = null,
            lastChapterDate = null,
            newChapters = 0,
        )
    }

    suspend fun getTrackOrNull(manga: Manga): MangaTracking? {
        val track = db.getTracksDao().find(manga.id) ?: return null
        return MangaTracking(
            manga = manga,
            lastChapterId = track.lastChapterId,
            lastCheck = track.lastCheckTime.toInstantOrNull(),
            lastChapterDate = track.lastChapterDate.toInstantOrNull(),
            newChapters = track.newChapters,
        )
    }

    @VisibleForTesting
    suspend fun deleteTrack(mangaId: Long) {
        db.getTracksDao().delete(mangaId)
    }

    fun observeTrackingLog(limit: Int, filterOptions: Set<ListFilterOption>, unreadOnly: Boolean = false): Flow<List<TrackingLogItem>> {
        return db.getTrackLogsDao().observeAll(limit, filterOptions, unreadOnly)
            .mapItems { it.toTrackingLogItem() }
            .onStart { gcIfNotCalled() }
    }

    suspend fun getLogsCount() = db.getTrackLogsDao().count()

    suspend fun clearLogs() = db.getTrackLogsDao().clear()

    suspend fun clearCounters() = db.getTracksDao().clearCounters()

    suspend fun markAsRead(trackLogId: Long) = db.getTrackLogsDao().markAsRead(trackLogId)

    /**
     * Deletes a single feed entry and returns it, so the caller can offer to put it back.
     * Returns null if it was already gone.
     */
    suspend fun removeLog(trackLogId: Long): TrackLogEntity? = db.withTransaction {
        val dao = db.getTrackLogsDao()
        dao.find(trackLogId)?.also { dao.delete(trackLogId) }
    }

    /**
     * Reinserts an entry removed by [removeLog]; the entity carries its original id, so it goes back
     * in the same place in the feed rather than to the top.
     */
    suspend fun restoreLog(entity: TrackLogEntity) {
        db.getTrackLogsDao().insert(entity)
    }

    suspend fun gc() = db.withTransaction {
        db.getTracksDao().gc()
        db.getTracksDao().clearStaleCounters(
            System.currentTimeMillis() - TimeUnit.DAYS.toMillis(MAX_STALE_UPDATE_DAYS),
        )
        db.getTrackLogsDao().run {
            gc()
            trim(MAX_LOG_SIZE)
        }
    }

    suspend fun saveUpdates(updates: MangaUpdates) {
        db.withTransaction {
            val track = getOrCreateTrack(updates.manga.id)
            if (updates is MangaUpdates.Success && updates.isValid && updates.isNotEmpty()) {
                val chaptersText = updates.newChapters.joinToString("\n") { x -> x.name }
                // Tracker re-checks an unread title still report its chapters as "new"; skip re-logging
                // (and re-notifying) when the latest log already holds the exact same chapters.
                if (db.getTrackLogsDao().findLast(updates.manga.id)?.chapters == chaptersText) {
                    db.getTracksDao().upsert(track.copy(lastCheckTime = System.currentTimeMillis()))
                    return@withTransaction
                }
                progressUpdateUseCase(updates.manga)
                db.getTrackLogsDao().insert(
                    TrackLogEntity(
                        mangaId = updates.manga.id,
                        chapters = chaptersText,
                        createdAt = System.currentTimeMillis(),
                        isUnread = true,
                    ),
                )
            }
            db.getTracksDao().upsert(track.mergeWith(updates))
        }
    }

    suspend fun clearUpdates(ids: Collection<Long>) {
        when {
            ids.isEmpty() -> return
            ids.size == 1 -> db.getTracksDao().clearCounter(ids.single())
            else -> db.withTransaction {
                for (id in ids) {
                    db.getTracksDao().clearCounter(id)
                }
            }
        }
    }

    suspend fun mergeWith(tracking: MangaTracking) {
        val entity = TrackEntity(
            mangaId = tracking.manga.id,
            lastChapterId = tracking.lastChapterId,
            newChapters = tracking.newChapters,
            lastCheckTime = tracking.lastCheck?.toEpochMilli() ?: 0L,
            lastChapterDate = tracking.lastChapterDate?.toEpochMilli() ?: 0L,
            lastResult = TrackEntity.RESULT_EXTERNAL_MODIFICATION,
            lastError = null,
        )
        db.getTracksDao().upsert(entity)
    }

    suspend fun getCategoriesCount(): IntArray {
        val categories = db.getFavouriteCategoriesDao().findAll()
        return intArrayOf(
            categories.count { it.track },
            categories.size,
        )
    }

    suspend fun updateTracks() = db.withTransaction {
        val dao = db.getTracksDao()
        dao.gc()
        val ids = dao.findAllIds().toMutableSet()
        val size = ids.size
        // history
        if (AppSettings.TRACK_HISTORY in settings.trackSources) {
            val historyIds = db.getHistoryDao().findAllIds()
            for (mangaId in historyIds) {
                if (!ids.remove(mangaId)) {
                    dao.upsert(TrackEntity.create(mangaId))
                }
            }
        }
        // favorites
        if (AppSettings.TRACK_FAVOURITES in settings.trackSources) {
            val favoritesIds = db.getFavouritesDao().findIdsWithTrack()
            for (mangaId in favoritesIds) {
                if (!ids.remove(mangaId)) {
                    dao.upsert(TrackEntity.create(mangaId))
                }
            }
        }
        // remove unused
        for (mangaId in ids) {
            dao.delete(mangaId)
        }
        size - ids.size
    }

    private suspend fun getOrCreateTrack(mangaId: Long): TrackEntity {
        return db.getTracksDao().find(mangaId) ?: TrackEntity.create(mangaId)
    }

    private fun TrackEntity.mergeWith(updates: MangaUpdates): TrackEntity {
        return when (updates) {
            is MangaUpdates.Failure -> TrackEntity(
                mangaId = mangaId,
                lastChapterId = lastChapterId,
                newChapters = newChapters,
                lastCheckTime = System.currentTimeMillis(),
                lastChapterDate = lastChapterDate,
                lastResult = TrackEntity.RESULT_FAILED,
                lastError = updates.error?.toString(),
            )

            is MangaUpdates.Success -> TrackEntity(
                mangaId = mangaId,
                lastChapterId = updates.lastChapterId(),
                newChapters = if (updates.isValid) newChapters + updates.newChapters.size else 0,
                lastCheckTime = System.currentTimeMillis(),
                lastChapterDate = updates.lastChapterDate().ifZero { lastChapterDate },
                lastResult = if (updates.isNotEmpty()) TrackEntity.RESULT_HAS_UPDATE else TrackEntity.RESULT_NO_UPDATE,
                lastError = null,
            )
        }
    }

    private suspend fun gcIfNotCalled() {
        if (isGcCalled.compareAndSet(false, true)) {
            gc()
        }
    }

    private companion object {

        // Enough for the release days StaleTrackPolicy looks at, unless several chapters land on most of them
        const val RELEASE_DATES_LIMIT = 64
    }
}
