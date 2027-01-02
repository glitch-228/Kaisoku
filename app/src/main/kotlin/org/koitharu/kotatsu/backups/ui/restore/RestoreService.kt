package org.koitharu.kotatsu.backups.ui.restore

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.annotation.CheckResult
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.koitharu.kotatsu.backups.data.RestoreArchivePreflight
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.data.BackupRepository
import org.koitharu.kotatsu.backups.data.RestorePerformanceStore
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport.Outcome
import org.koitharu.kotatsu.backups.domain.RestorePerformanceTimer
import org.koitharu.kotatsu.backups.domain.measureRestoreStep
import org.koitharu.kotatsu.backups.ui.BaseBackupRestoreService
import org.koitharu.kotatsu.core.exceptions.BadBackupFormatException
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.getSerializableExtraCompat
import org.koitharu.kotatsu.core.util.ext.powerManager
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.core.util.ext.withPartialWakeLock
import org.koitharu.kotatsu.core.util.progress.Progress
import java.io.EOFException
import java.io.FileNotFoundException
import java.util.zip.ZipInputStream
import javax.inject.Inject
import androidx.appcompat.R as appcompatR

@AndroidEntryPoint
@SuppressLint("InlinedApi")
class RestoreService : BaseBackupRestoreService() {

	override val notificationTag = TAG
	override val isRestoreService = true

	@Inject
	lateinit var repository: BackupRepository

	@Inject lateinit var metadataOverrides: org.koitharu.kotatsu.sync.extended.MetadataOverrideTransfer
	@Inject lateinit var remoteLibraries: org.koitharu.kotatsu.remote.library.RemoteLibraryPersistence

	@Inject
	lateinit var performanceStore: Lazy<RestorePerformanceStore>

	override suspend fun IntentJobContext.processIntent(intent: Intent) {
		val notification = buildNotification(Progress.INDETERMINATE)
		setForeground(
			FOREGROUND_NOTIFICATION_ID,
			notification,
			ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
		)
		val source = intent.getStringExtra(AppRouter.KEY_DATA)?.toUriOrNull() ?: throw FileNotFoundException()
		val sections =
			requireNotNull(intent.getSerializableExtraCompat<Array<BackupSection>>(AppRouter.KEY_ENTRIES)?.toSet())
		val isMerge = intent.getBooleanExtra(KEY_MERGE, false)
		powerManager.withPartialWakeLock(TAG) {
			val progress = MutableStateFlow(Progress.INDETERMINATE)
			val progressUpdateJob = if (checkNotificationPermission(CHANNEL_ID)) {
				launch {
					progress.collect {
						notificationManager.notify(FOREGROUND_NOTIFICATION_ID, buildNotification(it))
					}
				}
			} else {
				null
			}
			val timer = if (BuildConfig.ENABLE_RESTORE_PERFORMANCE) RestorePerformanceTimer(isMerge) else null
			var outcome = Outcome.FAILED
			var prepared: java.io.File? = null
			val result = try {
				val coroutine = currentCoroutineContext()
				val snapshot = runInterruptible(Dispatchers.IO) {
					intent.getStringExtra(KEY_SNAPSHOT)?.let { RestoreArchivePreflight.ownedSnapshot(cacheDir, it) }
						?: (contentResolver.openInputStream(source) ?: throw FileNotFoundException()).use {
							RestoreArchivePreflight.snapshot(it, cacheDir) { coroutine.ensureActive() }
						}
				}.also { prepared = it }
				val verified = runInterruptible(Dispatchers.IO) {
					RestoreArchivePreflight.inspect(snapshot, sections) { coroutine.ensureActive() }
				}
				if (intent.getBooleanExtra(KEY_PROXY, false) && BackupSection.SETTINGS in sections) {
					org.koitharu.kotatsu.backups.data.ProxyBackupSettings.validateIncoming(verified.settings.orEmpty())
				}
				verified.metadata?.let { metadataOverrides.validateTransfer(it) }
				verified.remoteLibraries?.let { remoteLibraries.previewTransfer(it) }
				coroutine.ensureActive()
				val archive = timer.measureRestoreStep(RestorePerformanceReport.OPEN_ARCHIVE) {
					ZipInputStream(snapshot.inputStream().buffered())
				}
				archive.use { input ->
					repository.restoreBackup(input, sections, progress, isMerge, performanceTimer = timer,
						restoreProxySettings = intent.getBooleanExtra(KEY_PROXY, false))
				}.also {
					if (timer != null) {
						outcome = when {
							it.isAllSuccess -> Outcome.SUCCESS
							it.isAllFailed -> Outcome.FAILED
							else -> Outcome.PARTIAL
						}
					}
				}
			} catch (e: EOFException) {
				throw BadBackupFormatException(e)
			} catch (e: CancellationException) {
				outcome = Outcome.CANCELLED
				throw e
			} finally {
				prepared?.delete()
				val report = timer?.report(outcome)
				progressUpdateJob?.cancel()
				if (report != null) {
					withContext(NonCancellable) {
						try {
							performanceStore.get().write(report)
						} catch (e: Exception) {
							e.printStackTraceDebug()
						}
					}
				}
			}
			progressUpdateJob?.join()
			showResultNotification(source, result)
		}
	}

	private fun IntentJobContext.buildNotification(progress: Progress): Notification {
		return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
			.setContentTitle(getString(R.string.restoring_backup))
			.setPriority(NotificationCompat.PRIORITY_HIGH)
			.setDefaults(0)
			.setSilent(true)
			.setOngoing(true)
			.setProgress(
				progress.total.coerceAtLeast(0),
				progress.progress.coerceAtLeast(0),
				progress.isIndeterminate,
			)
			.setContentText(
				if (progress.isIndeterminate) {
					getString(R.string.processing_)
				} else {
					getString(R.string.fraction_pattern, progress.progress, progress.total)
				},
			)
			.setSmallIcon(android.R.drawable.stat_sys_upload)
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.setCategory(NotificationCompat.CATEGORY_PROGRESS)
			.addAction(
				appcompatR.drawable.abc_ic_clear_material,
				applicationContext.getString(android.R.string.cancel),
				getCancelIntent(),
			).build()
	}

	companion object {

		private const val TAG = "RESTORE"
		private const val FOREGROUND_NOTIFICATION_ID = 39
		private const val KEY_MERGE = "merge"
		private const val KEY_PROXY = "restore_proxy"
		private const val KEY_SNAPSHOT = "prepared_snapshot"

		@CheckResult
		fun start(context: Context, uri: Uri, sections: Set<BackupSection>, isMerge: Boolean,
			restoreProxySettings: Boolean = false, preparedSnapshot: String? = null): Boolean = try {
			val intent = Intent(context, RestoreService::class.java)
			intent.putExtra(AppRouter.KEY_DATA, uri.toString())
			intent.putExtra(AppRouter.KEY_ENTRIES, sections.toTypedArray())
			intent.putExtra(KEY_MERGE, isMerge)
			intent.putExtra(KEY_PROXY, restoreProxySettings)
			intent.putExtra(KEY_SNAPSHOT, preparedSnapshot)
			ContextCompat.startForegroundService(context, intent)
			true
		} catch (e: Exception) {
			e.printStackTraceDebug()
			false
		}
	}
}
