package org.koitharu.kotatsu.local.data

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.preference.PreferenceManager
import coil3.ImageLoader
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.Cache
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject
import javax.inject.Provider

internal fun budgetBytes(limit: String?, percent: Int): Long? =
    limit?.toLongOrNull()?.takeIf { it in setOf(256L, 512L, 1024L, 2048L) }?.let {
        it * 1024L * 1024L * percent / 100
    }

internal fun Context.cacheBudget(percent: Int) = budgetBytes(
    PreferenceManager.getDefaultSharedPreferences(this).getString("library_disk_budget", null), percent,
)

internal fun cleanupDue(days: Int, last: Long, now: Long) =
    days in setOf(7, 14, 30) && last in 1..now && now - last >= days * 86_400_000L

// Check when the UI leaves the foreground. No timer, recurring worker or extra process wakeups.
class IdleCacheCleanup @Inject constructor(
    @ApplicationContext context: Context,
    @PageCache private val pages: Provider<LocalStorageCache>,
    private val http: Provider<Cache>,
    private val images: Provider<ImageLoader>,
    private val downloads: Provider<DownloadWorker.Scheduler>,
) : DefaultLifecycleObserver {
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private var cleanup: Job? = null

    override fun onStart(owner: LifecycleOwner) {
        cleanup?.cancel()
    }

    override fun onStop(owner: LifecycleOwner) {
        val days = prefs.getString("library_cleanup_days", null)?.toIntOrNull() ?: return
        if (days <= 0 || cleanup?.isCompleted == false) return
        val now = System.currentTimeMillis()
        val last = prefs.getLong("library_last_cleanup", 0)
        if (last == 0L || last > now) {
            prefs.edit().putLong("library_last_cleanup", now).apply()
            return
        }
        if (!cleanupDue(days, last, now)) return
        cleanup = processLifecycleScope.launch(Dispatchers.IO) {
            runCatchingCancellable {
                if (downloads.get().observeWorks().first().any { !it.state.isFinished }) return@launch
                pages.get().clear()
                http.get().evictAll()
                if (!prefs.getBoolean("library_keep_covers", true)) images.get().diskCache?.clear()
                prefs.edit().putLong("library_last_cleanup", now).apply()
            }
        }
    }
}
