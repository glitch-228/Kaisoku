package org.koitharu.kotatsu.core.network.webview.adblock

import android.content.Context
import android.util.AtomicFile
import androidx.annotation.WorkerThread
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.requireBody
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AdBlock @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: AppSettings,
) {
    private var rules: RulesList? = null
    @Volatile private var experimental: UbolRules? = null
    private var experimentalLoaded = false

    @WorkerThread
    fun shouldLoadUrl(url: String, baseUrl: String?, method: String? = null,
                      type: String? = null, mainFrame: Boolean = false): Boolean {
        val parsed = url.lowercase().toHttpUrlOrNull() ?: return true
        val base = baseUrl?.lowercase()?.toHttpUrlOrNull()
        if (settings.isAdBlockEnabled && settings.isExperimentalAdBlockEnabled) {
            // Explicit navigations remain under the user's control.
            if (mainFrame) return true
            loadExperimental()?.let { return it.shouldLoad(parsed, base, method?.lowercase(), type) }
        }
        return shouldLoadUrl(parsed, base)
    }

    @WorkerThread
    fun shouldLoadUrl(url: HttpUrl, baseUrl: HttpUrl?): Boolean {
        if (!settings.isAdBlockEnabled) return true
        return synchronized(this) {
            rules ?: parseRules().also { rules = it }
        }?.get(url, baseUrl) == null
    }

    /** Never performs disk or network I/O on the UI thread. */
    fun cosmeticScript(pageUrl: String): String? {
        if (!settings.isAdBlockEnabled || !settings.isExperimentalAdBlockEnabled) return null
        return experimental?.cosmeticScript(pageUrl.toHttpUrlOrNull()?.host ?: return null)
    }

    @Synchronized
    fun invalidate() {
        rules = null
        experimental = null
        experimentalLoaded = false
    }

    @Synchronized
    @WorkerThread
    private fun loadExperimental(): UbolRules? {
        if (experimentalLoaded) return experimental
        experimentalLoaded = true
        experimental = runCatchingCancellable {
            val file = experimentalFile(context)
            if (!file.isFile || file.length() > MAX_CACHE_BYTES) return@runCatchingCancellable null
            val data = JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
            UbolRules.parse(data.getJSONArray("requests").toString(), data.getJSONObject("cosmetics").toString())
        }.onFailure { it.printStackTraceDebug() }.getOrNull()
        return experimental
    }

    @WorkerThread
    private fun parseRules() = runCatchingCancellable {
        val file = listFile(context)
        require(file.length() <= MAX_EASYLIST_BYTES)
        file.useLines { lines ->
            RulesList().also { list ->
                lines.forEach(list::add)
                list.trimToSize()
            }
        }
    }.onFailure { it.printStackTraceDebug() }.getOrNull()

    class Updater @Inject constructor(
        @ApplicationContext private val context: Context,
        @BaseHttpClient client: OkHttpClient,
        private val settings: AppSettings,
        private val adBlock: AdBlock,
    ) {
        private val client = client.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()

        suspend fun updateList() {
            if (!settings.isAdBlockEnabled) return
            runCatchingCancellable {
                val file = listFile(context)
                if (!file.isFile || System.currentTimeMillis() - file.lastModified() > UPDATE_INTERVAL) {
                    val text = download(EASYLIST_URL, MAX_EASYLIST_BYTES)
                    require(text.lineSequence().any { it.startsWith("||") }) { "Invalid filter list" }
                    writeAtomic(file, text)
                    adBlock.invalidate()
                }
            }.onFailure { it.printStackTraceDebug() }
            if (!settings.isExperimentalAdBlockEnabled) return
            runCatchingCancellable {
                val file = experimentalFile(context)
                if (file.isFile && System.currentTimeMillis() - file.lastModified() < UPDATE_INTERVAL) return@runCatchingCancellable
                val requests = download(UBOL_REQUESTS_URL, UbolRules.MAX_FILE_BYTES)
                val cosmetics = download(UBOL_COSMETICS_URL, UbolRules.MAX_FILE_BYTES)
                UbolRules.parse(requests, cosmetics) // Validate the pair before replacing any cached data.
                val pair = "{\"requests\":$requests,\"cosmetics\":$cosmetics}"
                require(pair.toByteArray().size <= MAX_CACHE_BYTES)
                writeAtomic(file, pair)
                adBlock.invalidate()
            }.onFailure { it.printStackTraceDebug() }
        }

        private suspend fun download(url: String, maximum: Int): String =
            client.newCall(Request.Builder().url(url).get().build()).await().use { response ->
                check(response.isSuccessful) { "Filter update failed" }
                val buffer = Buffer()
                val source = response.requireBody().source()
                while (buffer.size <= maximum) {
                    val count = source.read(buffer, minOf(8192L, maximum + 1L - buffer.size))
                    if (count < 0) break
                }
                require(buffer.size <= maximum) { "Filter list exceeds size limit" }
                buffer.readUtf8()
            }

        private fun writeAtomic(file: File, text: String) {
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try {
                output.write(text.toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (error: Throwable) {
                atomic.failWrite(output)
                throw error
            }
        }
    }

    companion object {
        private const val UPDATE_INTERVAL = 24 * 60 * 60 * 1000L
        private const val MAX_EASYLIST_BYTES = 12 * 1024 * 1024
        private const val MAX_CACHE_BYTES = 4 * 1024 * 1024 + 128
        private const val EASYLIST_URL = "https://easylist.to/easylist/easylist.txt"
        private const val UBOL_BASE = "https://raw.githubusercontent.com/uBlockOrigin/uBOL-home/main/chromium/rulesets/"
        internal const val UBOL_REQUESTS_URL = UBOL_BASE + "main/easylist.json"
        internal const val UBOL_COSMETICS_URL = UBOL_BASE + "scripting/specific/easylist.json"

        private fun listFile(context: Context): File {
            val root = File(context.externalCacheDir ?: context.cacheDir, "adblock")
            root.mkdirs()
            return File(root, "easylist.txt")
        }

        private fun experimentalFile(context: Context): File {
            val root = File(context.cacheDir, "adblock")
            root.mkdirs()
            return File(root, "ubol.json")
        }
    }
}
