package org.koitharu.kotatsu.sync.drive

import android.content.Context
import android.text.format.Formatter
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.sync.extended.drive.ExtendedDriveRepository
import org.koitharu.kotatsu.sync.extended.drive.ExtendedDriveStatus
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import javax.inject.Inject
import javax.inject.Singleton

sealed interface DriveSyncResult {
	data object Success : DriveSyncResult
	data object SignInRequired : DriveSyncResult
	data class Error(val message: String?, val retryable: Boolean) : DriveSyncResult
}

data class DriveSyncProgress(val stage: Stage, val transferred: Long = 0L, val total: Long = 0L) {
	enum class Stage { IDLE, AUTHORIZING, DOWNLOADING, MERGING, PREPARING, UPLOADING }
}

@Singleton
class GoogleDriveSyncRepository @Inject constructor(
	@ApplicationContext private val context: Context,
	private val settings: SyncBackendSettings,
	private val auth: GoogleDriveAuth,
	private val api: GoogleDriveApi,
    private val replicaStore: DriveReplicaStore,
    private val extended: ExtendedDriveRepository,
) {

	private val mutex = Mutex()
	// Scoped to the account resolved by the current serialized sync.
	private var availableBytes: Long? = null
	private var generation = ""
	private var cacheScope = ""
	private lateinit var stats: DriveRunStats
	private val downloads by lazy { DriveDownloadCache(File(context.cacheDir, "drive-snapshots")) }
	private val mutableProgress = MutableStateFlow(DriveSyncProgress(DriveSyncProgress.Stage.IDLE))
	val progress = mutableProgress.asStateFlow()

	suspend fun selectedUser(token: DriveAuthorization.Token): GoogleDriveApi.DriveUser {
		val user = api.getAbout(token.value).user
		check(user != null && !user.emailAddress.isNullOrBlank() && !user.permissionId.isNullOrBlank()) {
			context.getString(R.string.drive_authorization_required)
		}
		return user
	}

	// Wait for cancelled work (including any in-flight database transaction) before
	// replacing the account. Only local transfer staging files belong to this session.
	suspend fun useAccount(user: GoogleDriveApi.DriveUser) = withContext(Dispatchers.IO) {
		mutex.withLock {
			val email = requireNotNull(user.emailAddress).also { require(it.isNotBlank()) }
			if (!settings.matchesDriveAccount(email, user.permissionId)) {
				settings.clearUploadState()
				context.getSharedPreferences(DOWNLOAD_PREFS, Context.MODE_PRIVATE)
					.getString(KEY_DOWNLOAD_PATH, null)?.let { File(it).delete() }
				clearDownloadState()
				downloads.clear()
				settings.diagnostic = ""
				settings.lastSyncTimestamp = 0L
				settings.retryAt = 0L
				settings.storageBlocked = false
			}
			settings.lastSyncError = null
			settings.invalidateSelection()
			settings.identify(user)
		}
	}

    suspend fun storageQuota(): GoogleDriveApi.StorageQuota? = withContext(Dispatchers.IO) {
        val token = auth.authorize(accountEmail = settings.accountEmail) as? DriveAuthorization.Token
            ?: throw DriveAuthorizationRequiredException()
        val about = api.getAbout(token.value)
        val user = checkNotNull(about.user)
        check(settings.matchesDriveAccount(user.emailAddress, user.permissionId))
        about.storageQuota
    }

    suspend fun sync(automatic: Boolean, queuedGeneration: String, resume: Boolean): DriveSyncResult =
        run(queuedGeneration, automatic, resume) {
            (auth.authorize(accountEmail = settings.accountEmail) as? DriveAuthorization.Token)?.value
        }

    internal suspend fun run(queuedGeneration: String, automatic: Boolean, resume: Boolean,
        tokenProvider: suspend () -> String?): DriveSyncResult = withContext(Dispatchers.IO) {
        serialized(queuedGeneration, automatic, resume, tokenProvider)
    }

    private suspend fun serialized(queuedGeneration: String, automatic: Boolean, resume: Boolean,
        tokenProvider: suspend () -> String?): DriveSyncResult = mutex.withLock {
        generation = settings.generation
        if (!settings.acceptsWork(queuedGeneration) || !settings.isDriveActive) return DriveSyncResult.Success
        if (automatic && (settings.intervalMinutes <= 0 || settings.storageBlocked)) return DriveSyncResult.Success
        if (settings.retryAt > System.currentTimeMillis()) return DriveSyncResult.Error(settings.lastSyncError, true)
        stats = DriveRunStats(::checkSelection)
        var completed = false
        try {
            val config = extended.storage.configuration()
            val extra = config.enabled && (!automatic || config.automatic)
            if (resume && (!extra || !extended.storage.store.hasPending(config))) return DriveSyncResult.Success
            if (settings.contentSections.isEmpty() && !extra) return DriveSyncResult.Success
            availableBytes = null
            mutableProgress.value = DriveSyncProgress(DriveSyncProgress.Stage.AUTHORIZING)
            val result = withContext(stats.context()) {
                runSyncWithTokenRetry(tokenProvider, automatic, resume, extra)
            }
            completed = result == DriveSyncResult.Success
			if (result is DriveSyncResult.Success) {
				requireDriveEnabled()
				settings.storageBlocked = false
				settings.lastSyncTimestamp = System.currentTimeMillis()
				settings.lastSyncError = null
			}
			result
		} catch (e: CancellationException) {
			throw e
		} catch (e: DriveReplicaSizeException) {
			val message = context.getString(R.string.drive_replica_too_large)
			settings.lastSyncError = message
			DriveSyncResult.Error(message, retryable = false)
		} catch (e: DriveSchemaException) {
			settings.lastSyncError = e.message
			DriveSyncResult.Error(e.message, retryable = false)
		} catch (e: DriveApiException) {
			stats.lastFailure = e
			val size = if (e.operation == "extended") stats.failedUploadSize else settings.uploadLength
			val message = when {
				e.quotaExceeded -> {
					val free = availableBytes
					if (free != null && free > 0 && (size <= 0 || free >= size)) {
						context.getString(R.string.drive_upload_refused)
					} else if (free != null && size > 0) context.getString(
						R.string.drive_quota_details,
						Formatter.formatShortFileSize(context, free),
						Formatter.formatShortFileSize(context, size),
					) else context.getString(R.string.drive_quota_error)
				}
				else -> context.getString(e.messageId, e.code)
			}
			// A refused resumable session is not reusable, even after space is freed.
			checkSelection()
			settings.recordLimit(e, availableBytes, size)
			if (stats.basic == "incomplete" && !e.retryable && (e.code == 403 || e.quotaExceeded || e.code == 413 || e.code == 409)) settings.clearUploadState()
			settings.lastSyncError = message
			DriveSyncResult.Error(message, retryable = e.retryable || e.code == 409)
		} catch (e: ApiException) {
			val message = when {
				DriveAuthorizationErrorPolicy.isApiConsoleSetupError(e.statusCode, e.message) -> {
					val identity = auth.getClientIdentity()
					"Google Drive OAuth client is not configured for ${identity.asPlainText().replace('\n', ' ')}"
				}
				e.statusCode == CommonStatusCodes.API_NOT_CONNECTED ->
					"Google Identity Authorization API is unavailable; update or enable Google Play services"
				else -> "Google Drive authorization failed (${e.statusCode})"
			}
			settings.lastSyncError = message
			DriveSyncResult.Error(
				message,
				retryable = e.statusCode == CommonStatusCodes.NETWORK_ERROR ||
					e.statusCode == CommonStatusCodes.CONNECTION_SUSPENDED_DURING_CALL,
			)
		} catch (e: Exception) {
			val diskFull = e is java.io.IOException && e.message?.contains("ENOSPC") == true
			val message = context.getString(if (diskFull) R.string.drive_local_space else R.string.drive_sync_failed)
			settings.lastSyncError = message
			DriveSyncResult.Error(message, retryable = !diskFull && e is java.io.IOException)
		} finally {
			if (generation == settings.generation && settings.isDriveActive &&
				mutableProgress.value.stage != DriveSyncProgress.Stage.IDLE) {
				settings.diagnostic = stats.report(if (completed) "OK" else "incomplete", settings.retryAt)
			}
			mutableProgress.value = DriveSyncProgress(DriveSyncProgress.Stage.IDLE)
		}
	}

    private suspend fun runSyncWithTokenRetry(
        tokenProvider: suspend () -> String?, automatic: Boolean, resume: Boolean, extra: Boolean,
    ): DriveSyncResult {
        repeat(2) { attempt ->
            requireDriveEnabled()
            val token = tokenProvider() ?: return signInRequired()
            try {
                val about = api.getAbout(token)
                availableBytes = about.storageQuota?.availableBytes()
                requireDriveEnabled()
                val user = about.user ?: return signInRequired()
                val owner = user.permissionId?.takeIf(String::isNotBlank) ?: return signInRequired()
                if (user.emailAddress.isNullOrBlank() || !settings.matchesDriveAccount(user.emailAddress, owner)) {
                    settings.lastSyncError = context.getString(R.string.drive_account_mismatch)
                    return DriveSyncResult.SignInRequired
                }
                settings.identify(user)
                var sizeError: Int? = null
                if (!resume && settings.contentSections.isNotEmpty()) {
                    stats.basic = "incomplete"
                    val sections = settings.backupSections
                    try {
                        exchange(token, settings.journalAccount, owner, sections)
                        stats.basic = "OK"
                    } catch (_: DrivePreferencesSizeException) {
                        // Only retry a failed local merge. Keep the last published Settings records frozen.
                        requireDriveEnabled()
                        val rest = sections - DriveContentSection.SETTINGS.backupSections
                        if (rest.any { it != BackupSection.INDEX }) {
                            exchange(token, settings.journalAccount, owner, rest)
                            stats.basic = "partial"
                        }
                        sizeError = R.string.drive_preferences_limit
                    } catch (_: DriveReplicaSizeException) {
                        sizeError = R.string.drive_replica_too_large
                    }
                }
                if (extra) {
                    requireDriveEnabled()
                    if (extended.storage.configuration().permissionId != owner) return signInRequired()
                    mutableProgress.value = DriveSyncProgress(DriveSyncProgress.Stage.MERGING)
                    val result = extended.run(token, owner, automatic, resume, availableBytes, ::checkSelection)
                    stats.additional = result.lanes.entries.joinToString("\n") { it.key + "=" + it.value.name }
                    stats.lastFailure?.let { throw it }
                    if (result.status != ExtendedDriveStatus.SUCCESS) {
                        val failed = result.lanes.values + result.status
                        val message = context.getString(when {
                            ExtendedDriveStatus.RECOVERY_REQUIRED in failed -> R.string.extended_drive_recovery
                            ExtendedDriveStatus.NETWORK_ERROR in failed -> R.string.extended_drive_network
                            ExtendedDriveStatus.STORAGE_ERROR in failed -> R.string.extended_drive_storage
                            else -> R.string.extended_drive_review
                        })
                        settings.lastSyncError = message
                        return DriveSyncResult.Error(message, ExtendedDriveStatus.NETWORK_ERROR in failed)
                    }
                }
                if (sizeError != null) {
                    requireDriveEnabled()
                    val message = context.getString(sizeError)
                    settings.lastSyncError = message
                    return DriveSyncResult.Error(message, false)
                }
                return DriveSyncResult.Success
            } catch (e: DriveApiException) {
                if (e.code != 401 || attempt != 0) throw e
                auth.clearRejectedToken(token)
                stats.lastFailure = null
            }
        }
        return signInRequired()
    }

    private fun signInRequired(): DriveSyncResult {
        settings.lastSyncError = context.getString(R.string.drive_authorization_required)
        return DriveSyncResult.SignInRequired
    }

    private suspend fun exchange(
        token: String, account: String, owner: String, selected: Set<BackupSection>, remoteRefreshAttempt: Int = 0,
    ) {
        requireDriveEnabled()
        val sectionScope = selected.map { it.name }.sorted().joinToString(",")
        cacheScope = "$owner/$sectionScope"
        var remoteFiles = api.listSyncFiles(token).sortedBy { it.modifiedTime }
        // Do not replay a session rejected by an earlier release or a payload without a session.
        if (settings.uploadPayloadPath != null && (settings.uploadSessionUrl == null ||
                settings.lastSyncError?.contains("storageQuotaExceeded") == true)) {
            settings.clearUploadState()
        }
        if (settings.uploadSessionUrl != null) {
            if (settings.uploadGeneration != generation || settings.uploadAccount != account ||
                settings.uploadFileId == null && remoteFiles.any { it.name == settings.uploadFileName }
            ) settings.clearUploadState()
            else try {
                resumeUploadIfValid(token, remoteFiles.find { it.id == settings.uploadFileId })
            } catch (error: DriveApiException) {
                if (!error.quotaExceeded || !DriveTransferPolicy.canRecover(availableBytes, settings.uploadLength)) throw error
                // Discard the refused session and rebuild from the latest listing and local state.
                settings.clearUploadState()
            }
            remoteFiles = api.listSyncFiles(token).sortedBy { it.modifiedTime }
            // A resumed payload can predate local edits: continue and capture the current state.
        }
        val replicas = mutableListOf<DriveReplica>()
        val legacy = mutableListOf<DriveReplicaStore.Legacy>()
        val temporary = mutableListOf<File>()
        var ownFile: GoogleDriveApi.DriveFile? = null
        var ownHash: String? = null
        var bridgeHash: String? = null
        var compatibility: GoogleDriveApi.DriveFile? = null
        requireDriveEnabled()
        val migrationScope = "$account/$sectionScope"
        stats.cloudBytes = remoteFiles.sumOf { it.size?.toLongOrNull() ?: 0L }
        stats.duplicates = 0
        suspend fun snapshotFor(remote: GoogleDriveApi.DriveFile): File = withContext(Dispatchers.IO) {
            requireDriveEnabled()
            downloads.find(cacheScope, remote)?.let { return@withContext it }
            val fresh = download(token, remote)
            clearDownloadState()
            downloads.retainVerified(cacheScope, remote, fresh).also { if (it == fresh) temporary.add(it) }
        }
        try {
            for (remote in remoteFiles.filter { it.name != GoogleDriveApi.SYNC_FILE_NAME }) {
                val snapshot = snapshotFor(remote)
                val replica = DriveReplicaCodec.read(snapshot)
                check(remote.name == GoogleDriveApi.replicaName(replica.device)) { "Google Drive replica identity mismatch" }
                replicas += replica
                if (replica.device == settings.deviceId) {
                    settings.observedFile(checkNotNull(remote.name), remote.id)
                    if (ownFile != null) stats.duplicates++
                    ownFile = remote
                    ownHash = DriveSnapshotCodec.sha256(snapshot)
                }
            }
            for (remote in remoteFiles.filter { it.name == GoogleDriveApi.SYNC_FILE_NAME }) {
                val snapshot = snapshotFor(remote)
                val backup = tempFile("drive-legacy", ".zip").also(temporary::add)
                val metadata = DriveSnapshotCodec.read(snapshot, backup)
                if (metadata.deviceId == settings.deviceId && metadata.replicaBridge) {
                    settings.observedFile(GoogleDriveApi.SYNC_FILE_NAME, remote.id)
                    if (compatibility != null) stats.duplicates++
                    compatibility = remote
                    bridgeHash = metadata.replicaHash
                }
                val hasReplica = metadata.replicaBridge && replicas.any { it.device == metadata.deviceId }
                if (!hasReplica && !replicaStore.hasLegacyVersion(migrationScope, remote.id, remote.version.orEmpty())) {
                    legacy += DriveReplicaStore.Legacy(remote.id, remote.version.orEmpty(), backup, metadata)
                }
            }
            mutableProgress.value = DriveSyncProgress(DriveSyncProgress.Stage.MERGING)
            requireDriveEnabled()
            val merged = replicaStore.merge(account, settings.deviceId, selected, replicas, legacy, beforeMerge = ::checkSelection)
            val frozen = DriveReplicaMerge.preservePaused(merged, replicas)
            val replica = frozen.copy(sections = frozen.sections.toSortedSet(),
                records = frozen.records.sortedWith(compareBy({ it.section }, { it.key })),
                legacyVersions = frozen.legacyVersions.toSortedMap())
            mutableProgress.value = DriveSyncProgress(DriveSyncProgress.Stage.PREPARING)
            requireDriveEnabled()
            val payload = tempFile("drive-replica", ".json.gz").also(temporary::add)
            DriveReplicaCodec.write(payload, replica)
            val hash = DriveSnapshotCodec.sha256(payload)
            if (ownHash != hash || bridgeHash != hash) {
                val latest = api.listSyncFiles(token)
                if (latest.associate { it.id to it.version } != remoteFiles.associate { it.id to it.version }) {
                    if (remoteRefreshAttempt < 1) return exchange(token, account, owner, selected, remoteRefreshAttempt + 1)
                    throw DriveApiException(409, "Drive listing changed")
                }
            }
            if (ownHash != hash) {
                startUpload(token, ownFile, payload, account, GoogleDriveApi.replicaName(settings.deviceId), hash)
            }
            replicaStore.acknowledgeLegacy(migrationScope, replica)
            // A failed bridge upload must be repaired even if the primary replica is current.
            if (bridgeHash == hash) return
            requireDriveEnabled()
            // A schema-1 bridge lets older clients read newer data. New clients ignore bridges when the matching
            // authoritative replica exists. If an old client edits one, its ordinary writer removes the marker.
            val backup = tempFile("drive-compatibility", ".zip").also(temporary::add)
            replicaStore.writeCompatibilityBackup(backup, replica)
            val bridge = tempFile("drive-bridge", ".json").also(temporary::add)
            DriveSnapshotCodec.write(bridge, backup, settings.deviceId,
                sourceSettings = replicaStore.replicaSourceSettings(replica), replicaBridge = true, replicaHash = hash)
            startUpload(token, compatibility, bridge, account, GoogleDriveApi.SYNC_FILE_NAME)
        } finally {
            val pending = settings.uploadPayloadPath
            temporary.forEach { if (it.absolutePath != pending) it.delete() }
        }
    }

	private suspend fun requireDriveEnabled() {
		currentCoroutineContext().ensureActive()
		checkSelection()
	}

	private fun checkSelection() {
		if (!settings.isDriveActive || settings.generation != generation) {
			throw CancellationException("Drive settings changed")
		}
	}

	private suspend fun startUpload(
        token: String, remote: GoogleDriveApi.DriveFile?, payload: File, account: String, fileName: String,
        hash: String = DriveSnapshotCodec.sha256(payload),
    ) {
        requireDriveEnabled()
		settings.clearUploadState(deletePayload = true)
		settings.uploadPayloadPath = payload.absolutePath
		settings.uploadGeneration = generation
        settings.uploadAccount = account
        settings.uploadFileName = fileName
		settings.uploadPayloadHash = hash
		settings.uploadLength = payload.length()
		settings.uploadOffset = 0L
		settings.uploadFileId = remote?.id
		settings.uploadBaseVersion = remote?.version
		settings.uploadCreatedAt = System.currentTimeMillis()
		val createId = if (remote == null) settings.reserveCreate(fileName) { api.generateId(token) } else null
		requireDriveEnabled()
		try {
			settings.uploadSessionUrl = api.beginResumableUpload(token, remote?.id, payload.length(), fileName, createId)
			uploadPendingPayload(token)
		} catch (error: DriveApiException) {
			if (error.operation != "upload" || !error.quotaExceeded ||
				!DriveTransferPolicy.canRecover(availableBytes, payload.length())) throw error
			requireDriveEnabled()
			settings.uploadSessionUrl = null
			settings.uploadOffset = 0L
			// A refused session may have committed. Verify the reserved ID before retrying the same bytes.
			val id = remote?.id ?: checkNotNull(createId)
			val actual = try {
				api.getFile(token, id)
			} catch (e: DriveApiException) {
				if (remote != null || e.code != 404) throw e
				null
			}
			if (actual != null && actual.id == id && actual.name == fileName && actual.size?.toLongOrNull() == payload.length() &&
				actual.md5Checksum == payload.md5()) {
				downloads.retainVerified(cacheScope, actual, payload)
				settings.clearUploadState()
				return
			}
			if (actual != null && (remote == null || actual.id != id || actual.name != fileName ||
					actual.version == null || actual.version != remote.version)) {
				throw DriveApiException(409, "Drive file changed")
			}
			requireDriveEnabled()
			if (payload.length() <= DriveTransferPolicy.DIRECT_LIMIT) {
				mutableProgress.value = DriveSyncProgress(DriveSyncProgress.Stage.UPLOADING, 0, payload.length())
				api.uploadDirect(token, remote?.id, payload, fileName, createId)
				confirmUpload(token, payload)
				settings.clearUploadState()
			} else {
				settings.uploadSessionUrl = api.beginResumableUpload(token, remote?.id, payload.length(),
					fileName, createId, declareLength = false)
				uploadPendingPayload(token)
			}
		}
	}

	private suspend fun resumeUploadIfValid(token: String, remote: GoogleDriveApi.DriveFile?): Boolean {
		val payload = settings.uploadPayloadPath?.let(::File) ?: return false
		val age = System.currentTimeMillis() - settings.uploadCreatedAt
		val validPayload = payload.isFile && payload.length() == settings.uploadLength &&
			DriveSnapshotCodec.sha256(payload) == settings.uploadPayloadHash
		if (!validPayload || age !in 0 until SESSION_LIFETIME_MS) {
			settings.clearUploadState()
			return false
		}
		if (settings.uploadFileId != null &&
			(remote?.id != settings.uploadFileId || remote?.version != settings.uploadBaseVersion)
		) {
			settings.clearUploadState()
			return false
		}
		val session = settings.uploadSessionUrl ?: return false
		requireDriveEnabled()
		val state = try {
			api.queryUpload(token, session, payload.length())
		} catch (e: DriveApiException) {
			if (e.code != 404 && e.code != 410) throw e
			// A lost completion response can look like an expired session. Re-list
			// and merge before deciding whether a new file is needed.
			settings.clearUploadState()
			return false
		}
		if (state.complete) {
			confirmUpload(token, payload)
			settings.clearUploadState()
			return true
		}
		settings.uploadOffset = state.nextOffset
		uploadPendingPayload(token)
		return true
	}

	private suspend fun uploadPendingPayload(token: String) {
		val payload = File(checkNotNull(settings.uploadPayloadPath))
		val total = payload.length()
		RandomAccessFile(payload, "r").use { input ->
			var offset = settings.uploadOffset.coerceIn(0L, total)
			var session = checkNotNull(settings.uploadSessionUrl)
			var restartedSession = false
			while (offset < total) {
				requireDriveEnabled()
				mutableProgress.value = DriveSyncProgress(DriveSyncProgress.Stage.UPLOADING, offset, total)
				input.seek(offset)
				val bytes = ByteArray(minOf(UPLOAD_CHUNK_SIZE.toLong(), total - offset).toInt())
				input.readFully(bytes)
				val response = try {
					api.uploadChunk(token, checkNotNull(settings.uploadFileName), session, bytes, offset, total)
				} catch (e: DriveApiException) {
					if ((e.code != 404 && e.code != 410) || restartedSession) throw e
					requireDriveEnabled()
					if (settings.uploadFileId == null) {
						settings.clearUploadState()
						throw java.io.IOException("Drive upload expired before confirmation")
					}
					session = api.beginResumableUpload(token, settings.uploadFileId, total,
                        settings.uploadFileName ?: GoogleDriveApi.SYNC_FILE_NAME)
					settings.uploadSessionUrl = session
					settings.uploadCreatedAt = System.currentTimeMillis()
					offset = 0L
					settings.uploadOffset = offset
					restartedSession = true
					continue
				}
				if (response.complete) {
					offset = total
				} else {
					check(response.nextOffset in (offset + 1)..total) { "Google Drive did not acknowledge upload progress" }
					offset = response.nextOffset
				}
				settings.uploadOffset = offset
			}
		}
		confirmUpload(token, payload)
		settings.clearUploadState()
	}

	private suspend fun confirmUpload(token: String, payload: File) {
		requireDriveEnabled()
		val name = checkNotNull(settings.uploadFileName)
		val id = settings.uploadFileId ?: checkNotNull(settings.reservedId(name))
		val file = api.getFile(token, id)
		check(file.id == id && file.name == name && file.size?.toLongOrNull() == payload.length() &&
			file.md5Checksum == payload.md5()) { "Drive did not confirm the upload" }
		downloads.retainVerified(cacheScope, file, payload)
	}

	private suspend fun download(token: String, remote: GoogleDriveApi.DriveFile): File = withContext(Dispatchers.IO) {
		val existingPath = context.getSharedPreferences(DOWNLOAD_PREFS, Context.MODE_PRIVATE)
			.getString(KEY_DOWNLOAD_PATH, null)
		var file = existingPath?.let(::File)
		val storedVersion = context.getSharedPreferences(DOWNLOAD_PREFS, Context.MODE_PRIVATE)
			.getString(KEY_DOWNLOAD_VERSION, null)
		val storedFileId = context.getSharedPreferences(DOWNLOAD_PREFS, Context.MODE_PRIVATE)
			.getString(KEY_DOWNLOAD_FILE_ID, null)
		if (file?.isFile != true || storedVersion != remote.version || storedFileId != remote.id) {
			file?.delete()
			file = tempFile("drive-download", ".json")
			context.getSharedPreferences(DOWNLOAD_PREFS, Context.MODE_PRIVATE).edit()
				.putString(KEY_DOWNLOAD_PATH, file.absolutePath)
				.putString(KEY_DOWNLOAD_VERSION, remote.version)
				.putString(KEY_DOWNLOAD_FILE_ID, remote.id)
				.apply()
		}
		var offset = file.length()
		val response = try {
			api.openDownload(token, remote.id, offset)
		} catch (e: DriveApiException) {
			if (offset <= 0L || e.code != 416) throw e
			file.outputStream().use { }
			offset = 0L
			api.openDownload(token, remote.id, offset)
		}
		response.use {
			if (offset > 0 && it.code == 206) {
				val returnedStart = DriveTransferPolicy.contentRangeStart(it.header("Content-Range"))
				check(returnedStart == offset) { "Google Drive returned an invalid download range" }
			}
			if (offset > 0 && it.code != 206) {
				file.outputStream().use { }
				offset = 0L
			}
			FileOutputStream(file, offset > 0).use { output ->
				val body = it.body.byteStream()
				val buffer = ByteArray(64 * 1024)
				while (true) {
					currentCoroutineContext().ensureActive()
					val count = body.read(buffer)
					if (count < 0) break
					output.write(buffer, 0, count)
					stats.downloaded += count
					offset += count
					mutableProgress.value = DriveSyncProgress(
						DriveSyncProgress.Stage.DOWNLOADING,
						offset,
						remote.size?.toLongOrNull() ?: 0L,
					)
				}
			}
		}
		remote.size?.toLongOrNull()?.let { check(file.length() == it) { "Google Drive download size mismatch" } }
		remote.md5Checksum?.let { check(file.md5() == it) { "Google Drive download checksum mismatch" } }
		val current = api.getFile(token, remote.id)
		check(current.version == remote.version) { "Google Drive sync data changed during download" }
		file
	}

	private fun clearDownloadState() {
		context.getSharedPreferences(DOWNLOAD_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
	}

	private fun tempFile(prefix: String, suffix: String): File =
		File.createTempFile(prefix, suffix, File(context.noBackupFilesDir, "drive-sync").apply { mkdirs() })

	companion object {
		private const val UPLOAD_CHUNK_SIZE = 1024 * 1024
		private const val SESSION_LIFETIME_MS = 7L * 24 * 60 * 60 * 1000
		private const val DOWNLOAD_PREFS = "google_drive_download"
		private const val KEY_DOWNLOAD_PATH = "path"
		private const val KEY_DOWNLOAD_VERSION = "version"
		private const val KEY_DOWNLOAD_FILE_ID = "file_id"
	}
}
