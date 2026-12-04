package org.koitharu.kotatsu.core.network.webview

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.HttpUrl
import org.json.JSONObject
import org.koitharu.kotatsu.core.parser.NativeSourceRepository
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Device-local browser clearance metadata; neither cookies nor source configuration are changed. */
@Singleton
class ClearanceUserAgentStore @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("browser_clearance_agents", Context.MODE_PRIVATE)

    fun agent(source: MangaSource, url: HttpUrl, configuration: String, now: Long = System.currentTimeMillis()): String? {
        val raw = preferences.getString(key(source, url), null) ?: return null
        return runCatching {
            val value = JSONObject(raw)
            value.getString("agent").takeIf {
                value.getString("configuration") == configuration && value.getLong("expires") > now && validAgent(it)
            }
        }.getOrNull()
    }

    @Synchronized
    fun remember(source: MangaSource, url: HttpUrl, configuration: String, agent: String, expires: Long,
        now: Long = System.currentTimeMillis()) {
        if (!url.isHttps || !validAgent(agent) || expires <= now) return
        val identity = key(source, url)
        val editor = preferences.edit()
        val previous = preferences.all
        if (identity !in previous && previous.size >= 256) {
            previous.minByOrNull { (_, value) -> runCatching { JSONObject(value as String).getLong("saved") }.getOrDefault(0) }
                ?.key?.let(editor::remove)
        }
        editor.putString(identity, JSONObject().put("agent", agent).put("configuration", configuration)
            .put("expires", minOf(expires, now + 30L * 24 * 60 * 60 * 1000)).put("saved", now).toString()).apply()
    }

    private fun key(source: MangaSource, url: HttpUrl): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${source.name}\u0000${url.scheme}://${url.host}:${url.port}".toByteArray())
        val digits = "0123456789abcdef"
        return String(CharArray(digest.size * 2) { index ->
            val byte = digest[index / 2].toInt() and 255
            digits[if (index % 2 == 0) byte ushr 4 else byte and 15]
        })
    }

    private fun validAgent(value: String) = value.length in 1..2048 && value.all { it.code in 32..126 }
}

internal fun NativeSourceRepository.clearanceConfiguration(): String = buildString {
    append(getRequestHeaders()[org.koitharu.kotatsu.core.network.CommonHeaders.USER_AGENT].orEmpty())
    for (key in getConfigKeys().filterIsInstance<ConfigKey.UserAgent>().sortedBy { it.key }) {
        append('\u0000'); append(key.key); append('='); append(getConfig()[key])
    }
}

internal fun NativeSourceRepository.hasExplicitUserAgent(): Boolean = getConfigKeys()
    .filterIsInstance<ConfigKey.UserAgent>().any { key ->
        getConfig().getUserInput(key.key)?.let { it.isNotBlank() && it != key.defaultValue } == true
    }
