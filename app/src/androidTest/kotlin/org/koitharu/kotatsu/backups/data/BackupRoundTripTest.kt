package org.koitharu.kotatsu.backups.data

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koitharu.kotatsu.backups.data.model.FavouriteBackup
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.backups.data.model.MangaPreferencesBackup
import org.koitharu.kotatsu.backups.data.model.TrackBackup
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport
import org.koitharu.kotatsu.backups.domain.RestorePerformanceTimer
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.filter.data.SavedFiltersRepository
import org.koitharu.kotatsu.reader.data.TapGridSettings
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject

/** Uses only in-memory databases and a unique test cover directory; never restores into the app DB. */
@HiltAndroidTest
class BackupRoundTripTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @Inject lateinit var settings: AppSettings
    @Inject lateinit var tapGrid: TapGridSettings
    @Inject lateinit var sources: MangaSourcesRepository
    @Inject lateinit var filters: SavedFiltersRepository

    @Before fun inject() = hilt.inject()

    @Test fun favouritesRestoreMergesAliasesAndRevivesOnlyMatchingCategories() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val current = MangaBackup(id = 731, title = "Book", url = "/content/book",
            publicUrl = "https://example.org/content/book", coverUrl = "", source = "MANGA_OVH")
        val duplicate = MangaBackup(id = 730, title = "Old book", url = "/manga/book",
            publicUrl = "https://old.example.org/manga/book", coverUrl = "", source = "MANGA_OVH_UPDATES")
        val unrelated = MangaBackup(id = 732, title = "Other book", url = "/content/book",
            publicUrl = "https://example.org/content/book", coverUrl = "", source = "REMANGA")
        Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build().use { db ->
            for (id in 1..4) {
                db.getFavouriteCategoriesDao().upsert(
                    FavouriteCategoryEntity(id, 1, id, "Category $id", "NEWEST",
                        track = false, isVisibleInLibrary = true, deletedAt = 0),
                )
            }
            db.getMangaDao().upsert(current.toEntity())
            db.getMangaDao().upsert(unrelated.toEntity())
            val favourites = db.getFavouritesDao()
            val active = FavouriteEntity(current.id, 1, 0, isPinned = false, createdAt = 10, deletedAt = 0)
            val deleted = active.copy(categoryId = 3, isPinned = true, deletedAt = 20)
            val unrelatedDeleted = deleted.copy(mangaId = unrelated.id)
            favourites.upsert(active)
            favourites.upsert(active.copy(categoryId = 2))
            favourites.upsert(deleted)
            favourites.upsert(unrelatedDeleted)

            val incoming = listOf(
                FavouriteBackup(duplicate.id, 3, createdAt = 5, manga = duplicate),
                FavouriteBackup(duplicate.id, 4, createdAt = 5, deletedAt = 15, manga = duplicate),
            )
            val input = archive(BackupSection.FAVOURITES.entryName, Json.encodeToString(incoming))
            val repository = repository(context, db)
            val restored = ZipInputStream(ByteArrayInputStream(input)).use {
                repository.restoreBackup(it, setOf(BackupSection.FAVOURITES), null)
            }

            assertTrue(restored.failures.toString(), restored.isAllSuccess)
            assertNull(db.getMangaDao().find(duplicate.id))
            assertEquals(current.toEntity(), db.getMangaDao().find(current.id)?.manga)
            assertEquals(deleted.copy(deletedAt = 0), favourites.findForRestore(current.id, 3))
            assertEquals(incoming[1].toEntity().copy(mangaId = current.id), favourites.findForRestore(current.id, 4))
            assertEquals(unrelatedDeleted, favourites.findForRestore(unrelated.id, 3))
        }
    }

    @Test fun favouritesRestoreRetriesFailedBatchAndContinues() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val invalidId = 50L
        val records = (1L..110L).map { id ->
            val manga = MangaBackup(id, "Book $id", url = "/book/$id", publicUrl = "https://example.org/book/$id",
                coverUrl = "", source = "lnreader:fixture")
            FavouriteBackup(id, if (id == invalidId) 2L else 1L, createdAt = 5, manga = manga)
        }
        val input = archive(BackupSection.FAVOURITES.entryName, Json.encodeToString(records))

        for (merge in listOf(false, true)) {
            Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build().use { db ->
                db.getFavouriteCategoriesDao().upsert(
                    FavouriteCategoryEntity(1, 1, 0, "Category", "NEWEST",
                        track = false, isVisibleInLibrary = true, deletedAt = 0),
                )
                val first = records.first()
                db.getMangaDao().upsert(first.manga.toEntity())
                val favourites = db.getFavouritesDao()
                val deleted = first.toEntity().copy(deletedAt = 10)
                favourites.upsert(deleted)
                val repository = repository(context, db)
                val result = ZipInputStream(ByteArrayInputStream(input)).use {
                    repository.restoreBackup(it, setOf(BackupSection.FAVOURITES), null, isMerge = merge)
                }

                assertEquals(records.size + 1, result.size) // Includes the deduplication pass.
                assertEquals(result.failures.toString(), 1, result.failures.size)
                assertTrue(result.failures.toString(), result.failures.single() is SQLiteConstraintException)
                assertEquals(if (merge) deleted else first.toEntity(), favourites.findForRestore(first.mangaId, 1))
                assertNull(db.getMangaDao().find(invalidId))
                for (record in records.drop(1).filter { it.mangaId != invalidId }) {
                    assertEquals(record.toEntity(), favourites.findForRestore(record.mangaId, 1))
                }
            }
        }
    }

    @Test fun favouritesRestoreKeepsDecodedPrefixOfMalformedArchive() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manga = MangaBackup(1, "Book", url = "/book", publicUrl = "https://example.org/book",
            coverUrl = "", source = "lnreader:fixture")
        val favourite = FavouriteBackup(manga.id, 1, createdAt = 5, manga = manga)
        val json = "[${Json.encodeToString(favourite)},null]"
        val input = archive(BackupSection.FAVOURITES.entryName, json)

        Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build().use { db ->
            db.getFavouriteCategoriesDao().upsert(
                FavouriteCategoryEntity(1, 1, 0, "Category", "NEWEST",
                    track = false, isVisibleInLibrary = true, deletedAt = 0),
            )
            val repository = repository(context, db)
            val error = runCatching {
                ZipInputStream(ByteArrayInputStream(input)).use {
                    repository.restoreBackup(it, setOf(BackupSection.FAVOURITES), null)
                }
            }.exceptionOrNull()

            assertTrue(error.toString(), error is SerializationException)
            assertEquals(favourite.toEntity(), db.getFavouritesDao().findForRestore(manga.id, 1))
        }
    }

    @Test fun tracksOnlyOldAndCompactArchivesRestoreIntoIsolatedDatabases() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manga = MangaBackup(id = 731, title = "Fixture", url = "/fixture", publicUrl = "https://example.org/fixture",
            coverUrl = "https://example.org/cover", source = "lnreader:fixture")
        val track = TrackBackup(manga, 57, 4, 1234567, 765432, -1, "Fixture error\n".repeat(500))
        val old = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        for (merge in listOf(false, true)) {
            Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build().use { first ->
                val repository = repository(context, first)
                val input = archive(BackupSection.TRACKS.entryName, old.encodeToString(listOf(track)))
                val restored = repository.restoreBackup(ZipInputStream(ByteArrayInputStream(input)), setOf(BackupSection.TRACKS), null, isMerge = merge)
                assertTrue(restored.failures.toString(), restored.isAllSuccess)
                assertEquals(track.toEntity(), first.getTracksDao().find(manga.id))
                assertNotNull(first.getMangaDao().find(manga.id))
                val output = ByteArrayOutputStream()
                ZipOutputStream(output).use { repository.createBackup(it, null, setOf(BackupSection.INDEX, BackupSection.TRACKS)) }
                ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null && entry.name != BackupSection.TRACKS.entryName) entry = zip.nextEntry
                    assertNotNull(entry)
                    val decoded = old.decodeFromString<List<TrackBackup>>(zip.readBytes().decodeToString())
                    assertEquals(track.toEntity(), decoded.single().toEntity())
                }
                Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build().use { second ->
                    val timer = RestorePerformanceTimer(isMerge = merge)
                    val roundTrip = ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
                        repository(context, second).restoreBackup(
                            zip, setOf(BackupSection.TRACKS), null, isMerge = merge, performanceTimer = timer,
                        )
                    }
                    assertTrue(roundTrip.failures.toString(), roundTrip.isAllSuccess)
                    assertEquals(track.toEntity(), second.getTracksDao().find(manga.id))
                    assertEquals(
                        listOf(
                            RestorePerformanceReport.READ_ARCHIVE,
                            BackupSection.TRACKS.entryName,
                            RestorePerformanceReport.DEDUPLICATE,
                        ),
                        timer.report(RestorePerformanceReport.Outcome.SUCCESS).steps.map { it.id },
                    )
                }
            }
        }
    }

    @Test fun coverAndOverridesRestoreWithoutUsingAppCoverDirectory() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "backup-test-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getExternalFilesDir(type: String?): File = directory
        }
        val manga = MangaBackup(id = 732, title = "Fixture", url = "/other", publicUrl = "https://example.org/other",
            coverUrl = "https://example.org/cover", source = "lnreader:fixture")
        val prefs = MangaPreferencesBackup(manga, 2, .2f, .4f, true, true, true,
            "Override", "file:///old-cover.webp", "AQIDBA==", "webp", "SAFE")
        val old = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        try {
            Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build().use { db ->
                val repository = repository(context, db)
                for (merge in listOf(false, true)) {
                    val input = archive(BackupSection.MANGA_PREFERENCES.entryName, old.encodeToString(listOf(prefs)))
                    val result = repository.restoreBackup(ZipInputStream(ByteArrayInputStream(input)), setOf(BackupSection.MANGA_PREFERENCES), null,
                        isMerge = merge, replaceSections = setOf(BackupSection.MANGA_PREFERENCES))
                    assertTrue(result.failures.toString(), result.isAllSuccess)
                    val actual = db.getPreferencesDao().dump().single()
                    assertEquals(prefs.toEntity(actual.coverUrlOverride), actual)
                    assertArrayEquals(byteArrayOf(1, 2, 3, 4), File(directory, "sync-732.webp").readBytes())
                    val output = ByteArrayOutputStream()
                    ZipOutputStream(output).use { repository.createBackup(it, null, setOf(BackupSection.MANGA_PREFERENCES)) }
                    ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
                        assertEquals(BackupSection.MANGA_PREFERENCES.entryName, zip.nextEntry.name)
                        val exported = old.decodeFromString<List<MangaPreferencesBackup>>(zip.readBytes().decodeToString()).single()
                        assertEquals(old.encodeToString(prefs.withoutCustomCover()), old.encodeToString(exported))
                    }
                    // Export must not remove or change the active custom cover.
                    assertEquals(actual, db.getPreferencesDao().dump().single())
                    assertArrayEquals(byteArrayOf(1, 2, 3, 4), File(directory, "sync-732.webp").readBytes())
                }
            }
        } finally { directory.deleteRecursively() }
    }

    private fun repository(context: Context, db: MangaDatabase) = BackupRepository(context, db, settings, tapGrid, sources, filters)

    private inline fun <T> MangaDatabase.use(block: (MangaDatabase) -> T): T =
        try { block(this) } finally { close() }

    private fun archive(name: String, json: String): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(json.toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()
}
