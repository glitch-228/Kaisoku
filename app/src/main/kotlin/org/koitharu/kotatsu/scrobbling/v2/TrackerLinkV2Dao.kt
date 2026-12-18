package org.koitharu.kotatsu.scrobbling.v2

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class SavedTrackerProgress(
    val mangaId: Long,
    val status: String?,
    val progress: String?,
    val volume: String?,
    val unit: String?,
)

@Dao
abstract class TrackerLinkV2Dao {

    // A tombstone or an unconfirmed replacement must never resurrect the older tracker link.
    @Query("""
        SELECT l.manga_id AS mangaId, l.remote_status AS status, l.progress_number AS progress,
               l.progress_volume AS volume, l.progress_unit AS unit
        FROM tracker_links_v2 l JOIN manga m ON m.manga_id = l.manga_id
        WHERE l.provider_key = :provider AND l.account_id = :account AND l.manga_id > :after
          AND l.confirmed = 1 AND l.deleted = 0 AND l.owner_source = m.source
          AND l.edition_url IN (m.url, m.public_url)
          AND NOT EXISTS (SELECT 1 FROM favourites f JOIN favourite_categories c ON c.category_id = f.category_id
              WHERE f.manga_id = m.manga_id AND f.deleted_at = 0 AND c.deleted_at = 0 AND c.show_in_lib = 0)
        UNION ALL
        SELECT s.manga_id AS mangaId, s.status, CAST(s.chapter AS TEXT), NULL, 'chapter'
        FROM scrobblings s JOIN manga m ON m.manga_id = s.manga_id
        WHERE s.scrobbler = :service AND s.account_id = :owner AND s.manga_id > :after
          AND NOT EXISTS (SELECT 1 FROM tracker_links_v2 l WHERE l.provider_key = :provider
              AND l.account_id = :account AND l.manga_id = s.manga_id)
          AND NOT EXISTS (SELECT 1 FROM favourites f JOIN favourite_categories c ON c.category_id = f.category_id
              WHERE f.manga_id = m.manga_id AND f.deleted_at = 0 AND c.deleted_at = 0 AND c.show_in_lib = 0)
        ORDER BY mangaId LIMIT 51
    """)
    abstract suspend fun overview(provider: String, account: String, service: Int?, owner: Long?, after: Long):
        List<SavedTrackerProgress>


    @Query("SELECT * FROM tracker_links_v2 WHERE provider_key = :provider AND account_id = :account AND manga_id = :manga")
    abstract suspend fun find(provider: String, account: String, manga: Long): TrackerLinkV2Entity?

    @Query("SELECT * FROM tracker_links_v2 WHERE provider_key = :provider AND account_id = :account AND deleted = 0 AND confirmed = 1")
    abstract fun observeActive(provider: String, account: String): Flow<List<TrackerLinkV2Entity>>

    @Query("SELECT * FROM tracker_links_v2 WHERE provider_key = :provider AND account_id = :account")
    abstract suspend fun records(provider: String, account: String): List<TrackerLinkV2Entity>

    @Query("SELECT * FROM tracker_links_v2 WHERE provider_key = :provider AND account_id = :account AND media_id = :media AND deleted = 0 AND confirmed = 1")
    abstract suspend fun linksForMedia(provider: String, account: String, media: String): List<TrackerLinkV2Entity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    internal abstract suspend fun upsert(record: TrackerLinkV2Entity)

    @Query("SELECT * FROM tracker_links_v2")
    internal abstract suspend fun dump(): List<TrackerLinkV2Entity>

    @Query("SELECT * FROM tracker_links_v2 WHERE provider_key=:provider AND manga_id=:manga")
    internal abstract suspend fun providerManga(provider: String, manga: Long): List<TrackerLinkV2Entity>

    /** Explicit local compare-and-set; remote replica conflict rules remain owned by the sync layer. */
    @Transaction
    open suspend fun saveIfCurrent(record: TrackerLinkV2Entity, expectedRevision: Long?): Boolean {
        record.reference() // Validate exact external identities before persistence.
        require(record.mangaId != 0L && record.revision > 0)
        val current = find(record.provider, record.accountId, record.mangaId)
        if (current?.revision != expectedRevision) return false
        require(record.revision > (current?.revision ?: 0)) { "Tracker link revision must advance" }
        upsert(record)
        return true
    }

}
