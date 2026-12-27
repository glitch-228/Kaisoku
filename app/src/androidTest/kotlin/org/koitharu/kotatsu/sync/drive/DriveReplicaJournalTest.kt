package org.koitharu.kotatsu.sync.drive

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity

@RunWith(AndroidJUnit4::class)
class DriveReplicaJournalTest {
    @Test fun bookmarkCanBeAddedRemovedAndAddedAgainThroughRoom() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val room = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        try {
            val db = room.openHelper.writableDatabase
            DriveReplicaJournal.install(db, enabled = true)
            room.getMangaDao().upsert(MangaBackup(42, "Fixture", url = "/42", publicUrl = "https://example.test/42",
                coverUrl = "", source = "REMANGA").toEntity())
            val bookmark = BookmarkEntity(42, 84, 100, 2, 0, "https://example.test/page", 123, .5f)
            val dao = room.getBookmarksDao()
            dao.insert(bookmark)
            val first = scalar(db, "SELECT version FROM ${DriveReplicaJournal.CHANGES} WHERE section='bookmarks'")
            dao.delete(bookmark)
            val removed = scalar(db, "SELECT version FROM ${DriveReplicaJournal.CHANGES} WHERE section='bookmarks'")
            assertTrue(removed > first)
            assertEquals(1L, scalar(db, "SELECT deleted FROM ${DriveReplicaJournal.CHANGES} WHERE section='bookmarks'"))
            dao.insert(bookmark)
            assertEquals(bookmark, dao.find(bookmark.pageId))
            assertTrue(scalar(db, "SELECT version FROM ${DriveReplicaJournal.CHANGES} WHERE section='bookmarks'") > removed)
            assertEquals(0L, scalar(db, "SELECT deleted FROM ${DriveReplicaJournal.CHANGES} WHERE section='bookmarks'"))
            assertEquals(1L, scalar(db, "SELECT COUNT(*) FROM ${DriveReplicaJournal.CHANGES} WHERE section='bookmarks'"))
            dao.upsert(listOf(bookmark.copy(scroll = 200)))
            assertEquals(200, dao.find(bookmark.pageId)?.scroll)
        } finally { room.close() }
    }

    @Test fun outerConflictPoliciesCannotDiscardJournalUpdates() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = true)
        insertSource(db)
        var version = scalar(db, "SELECT version FROM ${DriveReplicaJournal.CHANGES} WHERE section='sources'")
        for (policy in listOf("ABORT", "IGNORE", "REPLACE", "FAIL", "ROLLBACK")) {
            db.execSQL("DELETE FROM sources WHERE source='test'")
            db.execSQL("INSERT OR $policy INTO sources(source,enabled,sort_key,added_in,used_at,pinned,cf_state,nsfw_override) VALUES('test',1,0,0,0,0,0,NULL)")
            val current = scalar(db, "SELECT version FROM ${DriveReplicaJournal.CHANGES} WHERE section='sources'")
            assertTrue(current > version)
            assertEquals(0L, scalar(db, "SELECT deleted FROM ${DriveReplicaJournal.CHANGES} WHERE section='sources'"))
            version = current
        }
        assertEquals(1L, count(db))
    }

    @Test fun existingCategoryUidSurvivesStrictReinsert() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = true)
        val sql = "INTO favourite_categories(category_id,created_at,sort_key,title,`order`,track,show_in_lib,deleted_at) VALUES(42,1,1,'Reading','NEWEST',1,1,0)"
        db.execSQL("INSERT OR ABORT $sql")
        val uid = db.query("SELECT uid FROM ${DriveReplicaJournal.CATEGORIES} WHERE category_id=42").use {
            it.moveToFirst(); it.getString(0)
        }
        db.execSQL("DELETE FROM favourite_categories WHERE category_id=42")
        db.execSQL("INSERT OR ABORT $sql")
        assertEquals(uid, db.query("SELECT uid FROM ${DriveReplicaJournal.CATEGORIES} WHERE category_id=42").use {
            it.moveToFirst(); it.getString(0)
        })
        assertEquals(0L, scalar(db, "SELECT deleted FROM ${DriveReplicaJournal.CHANGES} WHERE section='categories'"))
    }

    @Test fun reopeningUpgradesOldTriggersAndPreservesPendingChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "drive-journal-upgrade-${System.nanoTime()}"
        try {
            Room.databaseBuilder(context, MangaDatabase::class.java, name).build().useDatabase { room ->
                val db = room.openHelper.writableDatabase
                DriveReplicaJournal.install(db, enabled = true)
                insertSource(db)
                db.execSQL("DROP TRIGGER kaisoku_drive_sources_insert")
                db.execSQL("""CREATE TRIGGER kaisoku_drive_sources_insert AFTER INSERT ON sources
                    BEGIN
                        UPDATE ${DriveReplicaJournal.STATE} SET clock=clock+1 WHERE id=1;
                        INSERT OR REPLACE INTO ${DriveReplicaJournal.CHANGES}
                            VALUES('sources',NEW.source,(SELECT clock FROM ${DriveReplicaJournal.STATE} WHERE id=1),0);
                    END""")
            }
            Room.databaseBuilder(context, MangaDatabase::class.java, name)
                .addCallback(object : androidx.room.RoomDatabase.Callback() {
                    override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        DriveReplicaJournal.install(db, enabled = true)
                    }
                }).build().useDatabase { room ->
                    val db = room.openHelper.writableDatabase
                    assertEquals(1L, count(db))
                    db.execSQL("DELETE FROM sources WHERE source='test'")
                    db.execSQL("INSERT OR ABORT INTO sources(source,enabled,sort_key,added_in,used_at,pinned,cf_state,nsfw_override) VALUES('test',1,0,0,0,0,0,NULL)")
                    assertEquals(1L, scalar(db, "SELECT COUNT(*) FROM sources"))
                    assertEquals(0L, scalar(db, "SELECT deleted FROM ${DriveReplicaJournal.CHANGES}"))
                    val schema = scalar(db, "PRAGMA schema_version")
                    val clock = scalar(db, "SELECT clock FROM ${DriveReplicaJournal.STATE} WHERE id=1")
                    DriveReplicaJournal.install(db, enabled = true)
                    assertEquals(schema, scalar(db, "PRAGMA schema_version"))
                    assertEquals(clock, scalar(db, "SELECT clock FROM ${DriveReplicaJournal.STATE} WHERE id=1"))
                }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun disabledBackendDoesNotJournalOrdinarySourceOrCategoryWrites() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = false)
        insertSource(db)
        db.execSQL("UPDATE sources SET enabled=1 WHERE source='test'")
        assertEquals(0L, count(db))
        assertEquals(0L, scalar(db, "SELECT clock FROM ${DriveReplicaJournal.STATE}"))
    }

    @Test fun explicitSourceDisableBeforeFirstSyncProducesDeletionEvent() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = true)
        insertSource(db)
        db.execSQL("UPDATE sources SET enabled=1 WHERE source='test'")
        val before = scalar(db, "SELECT version FROM ${DriveReplicaJournal.CHANGES} WHERE section='sources'")
        db.execSQL("UPDATE sources SET enabled=0 WHERE source='test'")
        assertEquals(1L, scalar(db, "SELECT deleted FROM ${DriveReplicaJournal.CHANGES} WHERE section='sources'"))
        assertTrue(scalar(db, "SELECT version FROM ${DriveReplicaJournal.CHANGES} WHERE section='sources'") > before)
    }

    @Test fun ordinarySourceUsageDoesNotGenerateAnotherVersion() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = true)
        insertSource(db)
        val before = scalar(db, "SELECT clock FROM ${DriveReplicaJournal.STATE}")
        db.execSQL("UPDATE sources SET used_at=123 WHERE source='test'")
        assertEquals(before, scalar(db, "SELECT clock FROM ${DriveReplicaJournal.STATE}"))
    }

    @Test fun remoteApplyMuteDoesNotEchoRemoteRowsAsLocalEdits() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = true)
        db.execSQL("UPDATE ${DriveReplicaJournal.STATE} SET muted=1")
        insertSource(db)
        db.execSQL("UPDATE sources SET enabled=1 WHERE source='test'")
        assertEquals(0L, count(db))
        db.execSQL("UPDATE ${DriveReplicaJournal.STATE} SET muted=0")
        db.execSQL("DELETE FROM sources WHERE source='test'")
        assertEquals(1L, count(db))
        assertEquals(1L, scalar(db, "SELECT deleted FROM ${DriveReplicaJournal.CHANGES}"))
    }

    @Test fun newlyCreatedCategoriesRetainTheirUidAcrossRenameAndDelete() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = true)
        db.execSQL("INSERT INTO favourite_categories(created_at,sort_key,title,`order`,track,show_in_lib,deleted_at) VALUES(1,1,'Reading','NEWEST',1,1,0)")
        val uid = db.query("SELECT uid FROM ${DriveReplicaJournal.CATEGORIES}").use { it.moveToFirst(); it.getString(0) }
        db.execSQL("UPDATE favourite_categories SET title='Renamed'")
        db.execSQL("DELETE FROM favourite_categories")
        assertEquals(uid, db.query("SELECT uid FROM ${DriveReplicaJournal.CATEGORIES}").use { it.moveToFirst(); it.getString(0) })
        assertEquals(1L, scalar(db, "SELECT deleted FROM ${DriveReplicaJournal.CHANGES} WHERE section='categories'"))
    }

    @Test fun transactionRollbackRollsBackJournalAndClockTogether() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = true)
        db.beginTransaction()
        try { insertSource(db) } finally { db.endTransaction() }
        assertEquals(0L, count(db))
        assertEquals(0L, scalar(db, "SELECT clock FROM ${DriveReplicaJournal.STATE}"))
    }

    @Test fun observedRemoteClockForcesLaterLocalEditsAboveIt() = withDatabase { db ->
        DriveReplicaJournal.install(db, enabled = true)
        val future = System.currentTimeMillis() * 1000 + 1000000000
        db.execSQL("UPDATE ${DriveReplicaJournal.STATE} SET clock=?", arrayOf(future))
        insertSource(db)
        assertEquals(future + 1, scalar(db, "SELECT clock FROM ${DriveReplicaJournal.STATE}"))
    }

    @Test fun auxiliaryTablesDoNotChangeRoomEntitySchemaOrReopenCompatibility() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "drive-replica-journal-${System.nanoTime()}"
        try {
            Room.databaseBuilder(context, MangaDatabase::class.java, name).build().useDatabase {
                DriveReplicaJournal.install(it.openHelper.writableDatabase, enabled = true)
            }
            Room.databaseBuilder(context, MangaDatabase::class.java, name).build().useDatabase {
                assertEquals(1L, scalar(it.openHelper.writableDatabase, "SELECT COUNT(*) FROM ${DriveReplicaJournal.STATE}"))
            }
        } finally { context.deleteDatabase(name) }
    }

    private fun withDatabase(block: (androidx.sqlite.db.SupportSQLiteDatabase) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build().useDatabase { block(it.openHelper.writableDatabase) }
    }

    private inline fun MangaDatabase.useDatabase(block: (MangaDatabase) -> Unit) {
        try { block(this) } finally { close() }
    }

    private fun insertSource(db: androidx.sqlite.db.SupportSQLiteDatabase) = db.execSQL(
        "INSERT INTO sources(source,enabled,sort_key,added_in,used_at,pinned,cf_state,nsfw_override) VALUES('test',0,0,0,0,0,0,NULL)",
    )
    private fun count(db: androidx.sqlite.db.SupportSQLiteDatabase) = scalar(db, "SELECT COUNT(*) FROM ${DriveReplicaJournal.CHANGES}")
    private fun scalar(db: androidx.sqlite.db.SupportSQLiteDatabase, query: String): Long = db.query(query).use {
        it.moveToFirst(); it.getLong(0)
    }
}
