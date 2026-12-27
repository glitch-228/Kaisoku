package org.koitharu.kotatsu.sync.drive

import android.accounts.AccountManager
import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.domain.BackupSection
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import javax.inject.Provider
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

enum class SyncBackend {
	NONE,
	KAISOKU_SERVER,
	GOOGLE_DRIVE,
}

enum class DriveContentSection(val backupSections: Set<BackupSection>) {
	LIBRARY(setOf(BackupSection.CATEGORIES, BackupSection.FAVOURITES, BackupSection.FAVORITE_ORDER)),
	HISTORY(setOf(BackupSection.HISTORY)),
	BOOKMARKS(setOf(BackupSection.BOOKMARKS)),
	TRACKING(setOf(BackupSection.TRACKS, BackupSection.SCROBBLING)),
	SETTINGS(
		setOf(
			BackupSection.SETTINGS,
			BackupSection.SETTINGS_READER_GRID,
			BackupSection.SOURCES,
			BackupSection.SAVED_FILTERS,
			BackupSection.MANGA_PREFERENCES,
		),
	),
	STATISTICS(setOf(BackupSection.STATS)),
}

@Singleton
class SyncBackendSettings @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: Provider<MangaDatabase>,
) {

	private val recordingLock = Any()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
	// Only portable preferences may be restored on another installation.
	private val options = context.getSharedPreferences("google_drive_preferences", Context.MODE_PRIVATE)

	init {
		if (!options.contains(KEY_INTERVAL)) options.edit {
			putInt(KEY_INTERVAL, prefs.getInt(KEY_INTERVAL, 360))
			putBoolean(KEY_WIFI_ONLY, prefs.getBoolean(KEY_WIFI_ONLY, false))
			putBoolean(KEY_SYNC_ON_START, prefs.getBoolean(KEY_SYNC_ON_START, true))
			putStringSet(KEY_CONTENT_SECTIONS, prefs.getStringSet(KEY_CONTENT_SECTIONS, null))
		}
	}

	var backend: SyncBackend
		get() = prefs.getString(KEY_BACKEND, null)?.let { runCatching { SyncBackend.valueOf(it) }.getOrNull() }
			?: migrateBackend()
		set(value) {
			prefs.edit {
				if (prefs.getString(KEY_BACKEND, null) != value.name) putString("generation", UUID.randomUUID().toString())
				putString(KEY_BACKEND, value.name)
				if (value == SyncBackend.GOOGLE_DRIVE) remove(KEY_DRIVE_PAUSED)
			}
			updateRecording()
		}

	val isDriveActive: Boolean get() = driveActive(prefs)

	internal var permissionId: String?
		get() = prefs.getString("permission_id", null)
		set(value) = prefs.edit { putString("permission_id", value) }

	internal fun matchesDriveAccount(email: String?, id: String? = null): Boolean =
		permissionId?.let { it == id } ?: (accountEmail?.equals(email, ignoreCase = true) ?: true)

	// Keep the journal partition of an existing email-only account on upgrade.
	internal val journalAccount: String
		get() = prefs.getString("journal_account", null) ?: checkNotNull(accountEmail).lowercase()

	internal fun identify(user: GoogleDriveApi.DriveUser) {
		val id = requireNotNull(user.permissionId).also { require(it.isNotBlank()) }
		val email = requireNotNull(user.emailAddress).also { require(it.isNotBlank()) }
		val partition = "journal_for/$id"
		val journal = prefs.getString(partition, null)
			?: if (accountEmail != null && matchesDriveAccount(email, id)) journalAccount else "drive/$id"
		prefs.edit {
			if (journal != "drive/$id") putString(partition, journal)
			putString("permission_id", id)
			putString("journal_account", journal)
			putString(KEY_ACCOUNT_EMAIL, email)
			putString(KEY_ACCOUNT_NAME, user.displayName)
		}
	}

	internal fun invalidateSelection() = prefs.edit { putString("generation", UUID.randomUUID().toString()) }

	internal var legacyWorkersRetired: Boolean
		get() = prefs.getBoolean("legacy_workers_retired", false)
		set(value) = prefs.edit { putBoolean("legacy_workers_retired", value) }

	internal var diagnostic: String
		get() = prefs.getString("drive_report", null).orEmpty()
		set(value) = prefs.edit { putString("drive_report", value) }

	internal val generation: String
		get() = prefs.getString("generation", "").orEmpty() + "/" + options.getString("selection_id", "").orEmpty()

	internal fun acceptsWork(queuedGeneration: String?): Boolean =
		queuedGeneration == generation || (queuedGeneration == null && generation == "/")

	internal var uploadGeneration: String?
		get() = prefs.getString("upload_generation", null)
		set(value) = prefs.edit { putString("upload_generation", value) }

	fun pauseDrive() {
		if (!isDriveActive) return
		prefs.edit {
			putBoolean(KEY_DRIVE_PAUSED, true)
			putString("generation", UUID.randomUUID().toString())
			remove(KEY_LAST_ERROR)
		}
		updateRecording()
	}

	private fun updateRecording() {
		processLifecycleScope.launch(Dispatchers.IO) {
			val db = database.get().openHelper.writableDatabase
			synchronized(recordingLock) {
				val vault = context.getSharedPreferences("encrypted_vault_sync", Context.MODE_PRIVATE)
				db.execSQL("UPDATE ${DriveReplicaJournal.STATE} SET enabled=? WHERE id=1",
					arrayOf(if (isDriveActive || vault.getBoolean("enabled", false)) 1 else 0))
			}
		}
	}

	var accountEmail: String?
		get() = prefs.getString(KEY_ACCOUNT_EMAIL, null)
		set(value) = prefs.edit { putString(KEY_ACCOUNT_EMAIL, value) }

	var accountName: String?
		get() = prefs.getString(KEY_ACCOUNT_NAME, null)
		set(value) = prefs.edit { putString(KEY_ACCOUNT_NAME, value) }

	@get:Synchronized
	val deviceId: String
		get() = prefs.getString(KEY_DEVICE_ID, null) ?: UUID.randomUUID().toString().also { value ->
			prefs.edit { putString(KEY_DEVICE_ID, value) }
		}

	var intervalMinutes: Int
		get() = options.getInt(KEY_INTERVAL, 360)
		set(value) = options.edit { putInt(KEY_INTERVAL, value) }

	var isWifiOnly: Boolean
		get() = options.getBoolean(KEY_WIFI_ONLY, false)
		set(value) = options.edit { putBoolean(KEY_WIFI_ONLY, value) }

	var isSyncOnStart: Boolean
		get() = options.getBoolean(KEY_SYNC_ON_START, true)
		set(value) = options.edit { putBoolean(KEY_SYNC_ON_START, value) }

	var contentSections: Set<DriveContentSection>
		get() = options.getStringSet(KEY_CONTENT_SECTIONS, null)
			?.mapNotNullTo(hashSetOf()) { runCatching { DriveContentSection.valueOf(it) }.getOrNull() }
			?: DriveContentSection.entries.toSet()
		set(value) {
			if (value == contentSections) return
			options.edit {
				putStringSet(KEY_CONTENT_SECTIONS, value.mapTo(hashSetOf()) { it.name })
				putString("selection_id", UUID.randomUUID().toString())
			}
		}

	val backupSections: Set<BackupSection>
		get() = contentSections.flatMapTo(hashSetOf(), DriveContentSection::backupSections) + BackupSection.INDEX

	var retryAt: Long
		get() = prefs.getLong("drive_retry_at", 0L)
		set(value) = prefs.edit { putLong("drive_retry_at", value) }

	var storageBlocked: Boolean
		// Old builds persisted an indefinite block even for accounts with ample free space.
		get() = prefs.getLong("drive_storage_check_after", 0L) > System.currentTimeMillis()
		set(value) = prefs.edit {
			remove("drive_storage_blocked")
			if (value) putLong("drive_storage_check_after", System.currentTimeMillis() + 6 * 60 * 60_000L)
			else remove("drive_storage_check_after")
		}

	internal fun recordLimit(error: DriveApiException, available: Long? = null, required: Long = 0L) {
		if (error.quotaExceeded) storageBlocked = available != null && available < maxOf(1L, required)
		if (error.retryable || error.reason == DriveApiException.Reason.DAILY) {
			val fallback = when (error.reason) {
				DriveApiException.Reason.RATE -> 60_000L
				DriveApiException.Reason.DAILY -> 3_600_000L
				else -> 0L
			}
			retryAt = maxOf(retryAt, error.retryAt ?: (System.currentTimeMillis() + fallback))
		}
	}

	var lastSyncTimestamp: Long
		get() = prefs.getLong(KEY_LAST_SYNC, 0L)
		set(value) = prefs.edit { putLong(KEY_LAST_SYNC, value) }

	var lastSyncError: String?
		get() = prefs.getString(KEY_LAST_ERROR, null)
		set(value) = prefs.edit { putString(KEY_LAST_ERROR, value) }

	// Keep the allocated ID across lost replies, payload replacement and process death.
	// An observed file in the next listing retires the reservation.
	private fun reservationKey(name: String) = "allocated/" + (permissionId ?: checkNotNull(accountEmail).lowercase()) + "/" + name

	internal fun reservedId(name: String): String? = prefs.getString(reservationKey(name), null)

	internal suspend fun reserveCreate(name: String, allocate: suspend () -> String): String {
		val key = reservationKey(name)
		return prefs.getString(key, null) ?: allocate().also { id ->
			kotlinx.coroutines.withContext(Dispatchers.IO) {
				check(prefs.edit().putString(key, id).commit())
			}
		}
	}

	internal fun observedFile(name: String, id: String) {
		val key = reservationKey(name)
		if (prefs.getString(key, null) == id) prefs.edit { remove(key) }
	}

	var uploadSessionUrl: String?
		get() = prefs.getString(KEY_UPLOAD_SESSION, null)
		set(value) = prefs.edit { putString(KEY_UPLOAD_SESSION, value) }

    var uploadAccount: String?
        get() = prefs.getString("upload_account", null)
        set(value) = prefs.edit { putString("upload_account", value) }

    var uploadFileName: String?
        get() = prefs.getString("upload_file_name", null)
        set(value) = prefs.edit { putString("upload_file_name", value) }

	var uploadFileId: String?
		get() = prefs.getString(KEY_UPLOAD_FILE_ID, null)
		set(value) = prefs.edit { putString(KEY_UPLOAD_FILE_ID, value) }

	var uploadBaseVersion: String?
		get() = prefs.getString(KEY_UPLOAD_BASE_VERSION, null)
		set(value) = prefs.edit { putString(KEY_UPLOAD_BASE_VERSION, value) }

	var uploadPayloadPath: String?
		get() = prefs.getString(KEY_UPLOAD_PATH, null)
		set(value) = prefs.edit { putString(KEY_UPLOAD_PATH, value) }

	var uploadPayloadHash: String?
		get() = prefs.getString(KEY_UPLOAD_HASH, null)
		set(value) = prefs.edit { putString(KEY_UPLOAD_HASH, value) }

	var uploadLength: Long
		get() = prefs.getLong(KEY_UPLOAD_LENGTH, 0L)
		set(value) = prefs.edit { putLong(KEY_UPLOAD_LENGTH, value) }

	var uploadOffset: Long
		get() = prefs.getLong(KEY_UPLOAD_OFFSET, 0L)
		set(value) = prefs.edit { putLong(KEY_UPLOAD_OFFSET, value) }

	var uploadCreatedAt: Long
		get() = prefs.getLong(KEY_UPLOAD_CREATED_AT, 0L)
		set(value) = prefs.edit { putLong(KEY_UPLOAD_CREATED_AT, value) }

	fun clearUploadState(deletePayload: Boolean = true) {
		if (deletePayload) uploadPayloadPath?.let(::File)?.takeIf(File::exists)?.delete()
		prefs.edit {
			remove("upload_generation")
			remove("upload_account")
            remove("upload_file_name")
			remove(KEY_UPLOAD_SESSION)
			remove(KEY_UPLOAD_FILE_ID)
			remove(KEY_UPLOAD_BASE_VERSION)
			remove(KEY_UPLOAD_PATH)
			remove(KEY_UPLOAD_HASH)
			remove(KEY_UPLOAD_LENGTH)
			remove(KEY_UPLOAD_OFFSET)
			remove(KEY_UPLOAD_CREATED_AT)
		}
	}

	private fun migrateBackend(): SyncBackend {
		val accountType = context.getString(R.string.account_type_sync)
		val account = AccountManager.get(context).getAccountsByType(accountType).firstOrNull()
		val wasActive = account != null && ContentResolver.getMasterSyncAutomatically() && (
			ContentResolver.getSyncAutomatically(account, context.getString(R.string.sync_authority_favourites)) ||
				ContentResolver.getSyncAutomatically(account, context.getString(R.string.sync_authority_history))
			)
		val migrated = if (wasActive) {
			SyncBackend.KAISOKU_SERVER
		} else {
			SyncBackend.NONE
		}
		backend = migrated
		return migrated
	}

	companion object {
		private const val KEY_DRIVE_PAUSED = "drive_paused"

		// Existing installations have no pause flag and keep their current behavior.
		internal fun driveActive(prefs: SharedPreferences?): Boolean =
			prefs != null && prefs.getString(KEY_BACKEND, null) == SyncBackend.GOOGLE_DRIVE.name &&
				!prefs.getBoolean(KEY_DRIVE_PAUSED, false)

		const val KEY_BACKEND = "sync_backend"
		const val KEY_DRIVE_AUTHORIZE = "drive_authorize"
		const val KEY_DRIVE_SYNC_NOW = "drive_sync_now"
		const val KEY_DRIVE_DISCONNECT = "drive_disconnect"
		const val KEY_DRIVE_WIFI_ONLY = "drive_wifi_only"
		const val KEY_DRIVE_INTERVAL = "drive_interval"
		const val KEY_DRIVE_SYNC_ON_START = "drive_sync_on_start"
		const val KEY_DRIVE_CONTENT = "drive_content"

		private const val PREFS_NAME = "google_drive_sync"
		private const val KEY_ACCOUNT_EMAIL = "account_email"
		private const val KEY_ACCOUNT_NAME = "account_name"
		private const val KEY_DEVICE_ID = "device_id"
		private const val KEY_INTERVAL = "interval"
		private const val KEY_WIFI_ONLY = "wifi_only"
		private const val KEY_SYNC_ON_START = "sync_on_start"
		private const val KEY_LAST_SYNC = "last_sync"
		private const val KEY_LAST_ERROR = "last_error"
		private const val KEY_UPLOAD_SESSION = "upload_session"
		private const val KEY_UPLOAD_FILE_ID = "upload_file_id"
		private const val KEY_UPLOAD_BASE_VERSION = "upload_base_version"
		private const val KEY_UPLOAD_PATH = "upload_path"
		private const val KEY_UPLOAD_HASH = "upload_hash"
		private const val KEY_UPLOAD_LENGTH = "upload_length"
		private const val KEY_UPLOAD_OFFSET = "upload_offset"
		private const val KEY_UPLOAD_CREATED_AT = "upload_created_at"
		private const val KEY_CONTENT_SECTIONS = "content_sections"
	}
}
