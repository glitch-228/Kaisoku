package org.koitharu.kotatsu.settings.about.announcements

import android.content.Context
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.UpdateCheckPolicy
import org.koitharu.kotatsu.parsers.util.await
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class AnnouncementRepository @Inject constructor(
    @ApplicationContext context: Context,
    @BaseHttpClient private val client: OkHttpClient,
    private val settings: AppSettings,
    private val network: Provider<NetworkState>,
) {
    private val prefs = context.getSharedPreferences("project_announcements", Context.MODE_PRIVATE)
    private val globalPrefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val mutex = Mutex()
    val enabled: Boolean get() = globalPrefs.getBoolean("announcements_enabled", true)
    fun isRead(id: String): Boolean = id in prefs.getStringSet("read_ids", emptySet()).orEmpty()

    private fun parse(raw: String): List<ProjectAnnouncement> = AnnouncementFeed.parse(raw, System.currentTimeMillis(),
        BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME.contains("beta", true))

    suspend fun load(force: Boolean): List<ProjectAnnouncement> = withContext(Dispatchers.IO) { mutex.withLock {
        if (!enabled) return@withLock emptyList()
        val cached = prefs.getString("feed", null)?.let { raw -> runCatching { parse(raw) }.getOrNull() }.orEmpty()
        val now = System.currentTimeMillis()
        val elapsed = now - prefs.getLong("last_attempt", 0)
        val sinceSuccess = now - prefs.getLong("last_success", 0)
        val connected = network.get()
        if ((!force && sinceSuccess in 0 until 6 * 60 * 60_000L) || elapsed in 0 until 30_000L ||
            !connected.value || connected.isRestricted() ||
            !UpdateCheckPolicy.allows(settings.isUpdateChecksWifiOnly, connected.isMetered())) return@withLock cached
        prefs.edit().putLong("last_attempt", now).apply()
        val request = Request.Builder().url(FEED_URL).apply {
            prefs.getString("etag", null)?.let { header("If-None-Match", it) }
        }.build()
        try { client.newCall(request).await().use { response ->
            if (response.code == 304 || response.code == 404) {
                prefs.edit().putLong("last_success", now).apply()
                return@withLock cached
            }
            check(response.isSuccessful) { "Announcement feed returned HTTP ${response.code}" }
            val body = checkNotNull(response.body)
            require(body.contentLength() <= AnnouncementFeed.MAX_BYTES)
            val raw = runInterruptible(Dispatchers.IO) {
                val source = body.source()
                source.request(AnnouncementFeed.MAX_BYTES + 1)
                require(source.buffer.size <= AnnouncementFeed.MAX_BYTES)
                source.readUtf8()
            }
            val items = parse(raw)
            val ids = items.mapTo(HashSet()) { it.id }
            prefs.edit().putString("feed", raw).putString("etag", response.header("ETag")).putLong("last_success", now)
                .putStringSet("read_ids", prefs.getStringSet("read_ids", emptySet()).orEmpty().filterTo(HashSet()) { it in ids })
                .apply()
            items
        } } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) { cached }
    } }

    fun markRead(ids: Set<String>) {
        val updated = prefs.getStringSet("read_ids", emptySet()).orEmpty().toMutableSet()
        updated.addAll(ids)
        prefs.edit().putStringSet("read_ids", updated.takeLastBounded()).apply()
    }

    private fun Set<String>.takeLastBounded(): Set<String> = if (size <= 100) this else toList().takeLast(100).toSet()

    companion object {
        const val FEED_URL = "https://raw.githubusercontent.com/glitch-228/Kaisoku/devel/announcements.json"
    }
}
