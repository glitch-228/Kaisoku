package org.koitharu.kotatsu.sync.vault

import android.content.ContentResolver
import android.content.Context
import androidx.work.*
import kotlinx.coroutines.CancellationException
import org.koitharu.kotatsu.settings.work.PeriodicWorkScheduler
import org.koitharu.kotatsu.core.util.ext.awaitUniqueWorkInfoByName
import java.util.concurrent.TimeUnit
import javax.inject.Inject

class VaultSyncWorker(context: Context, params: WorkerParameters, private val repository: VaultSyncRepository) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!repository.connection.enabled || !repository.connection.automatic || !ContentResolver.getMasterSyncAutomatically()) return Result.success()
        return try { repository.sync(automatic = true); Result.success() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (runAttemptCount < 2 && error is java.io.IOException && (error !is VaultApiException || error.code in listOf(429, 500, 502, 503, 504))) Result.retry()
            else Result.failure()
        }
    }
    class Scheduler @Inject constructor(private val work: WorkManager, private val store: VaultConnectionStore) : PeriodicWorkScheduler {
        override suspend fun schedule() {
            if (!store.enabled || !store.automatic) { unschedule(); return }
            val request = PeriodicWorkRequestBuilder<VaultSyncWorker>(6, TimeUnit.HOURS)
                .setInitialDelay(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(if (store.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request).await()
        }
        override suspend fun unschedule() { work.cancelUniqueWork(NAME).await() }
        override suspend fun isScheduled() = work.awaitUniqueWorkInfoByName(NAME).any { !it.state.isFinished }
    }
    companion object { private const val NAME = "encrypted-vault-sync" }
}
