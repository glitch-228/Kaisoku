package org.koitharu.kotatsu.backups.data

import okhttp3.HttpUrl
import org.koitharu.kotatsu.core.prefs.AppSettings
import java.net.Proxy

class InvalidProxyBackupSettingsException : IllegalArgumentException("Invalid proxy settings in backup")

/** Proxy routing is device-owned unless the manual restore sheet explicitly authorizes replacing it. */
object ProxyBackupSettings {
    val keys: Set<String> = setOf(AppSettings.KEY_PROXY_TYPE, AppSettings.KEY_PROXY_ADDRESS,
        AppSettings.KEY_PROXY_PORT, AppSettings.KEY_PROXY_LOGIN, AppSettings.KEY_PROXY_PASSWORD,
        AppSettings.KEY_PROXY_BYPASS_ENABLED, AppSettings.KEY_PROXY_AUTH_PENDING)

    fun export(current: Map<String, *>): Map<String, Any?> = current.entries
        .filterNot { SensitiveBackupKeys.isSensitive(it.key) }.associateTo(LinkedHashMap()) { it.key to it.value }.apply {
            val type = current[AppSettings.KEY_PROXY_TYPE] as? String ?: Proxy.Type.DIRECT.name
            put(AppSettings.KEY_PROXY_TYPE, type)
            put(AppSettings.KEY_PROXY_AUTH_PENDING, type != Proxy.Type.DIRECT.name &&
                (current[AppSettings.KEY_PROXY_AUTH_PENDING] == true || hasCredentials(current)))
        }

    /** Called by selected-section preflight before any database or preference mutation. */
    fun validateIncoming(incoming: Map<String, Any?>) {
        incomingRoute(incoming)
    }

    fun authResolvedByChange(key: String?, type: Proxy.Type, login: String?, password: String?): Boolean =
        key == AppSettings.KEY_PROXY_TYPE && type == Proxy.Type.DIRECT ||
            (key == AppSettings.KEY_PROXY_LOGIN || key == AppSettings.KEY_PROXY_PASSWORD) &&
            !login.isNullOrEmpty() && !password.isNullOrEmpty()

    fun restore(current: Map<String, *>, incoming: Map<String, *>, restoreProxySettings: Boolean,
                preserveSettingsKeys: Set<String> = emptySet()): Map<String, Any?> {
        require(!restoreProxySettings || preserveSettingsKeys.none { it in keys }) {
            "Cannot partially preserve an explicitly restored proxy"
        }
        val result = incoming.entries.filterNot { SensitiveBackupKeys.isSensitive(it.key) ||
            it.key in keys || it.key in preserveSettingsKeys }.associateTo(LinkedHashMap()) { it.key to it.value }
        val route = if (restoreProxySettings) incomingRoute(incoming) else null
        if (route == null) {
            for (key in keys) if (current.containsKey(key)) result[key] = current[key]
        } else result.putAll(route)
        for (key in preserveSettingsKeys) if (current.containsKey(key)) result[key] = current[key]
        return result
    }

    private fun incomingRoute(incoming: Map<String, *>): Map<String, Any?>? {
        // An older archive without a declared route does not authorize an implicit DIRECT change.
        if (!incoming.containsKey(AppSettings.KEY_PROXY_TYPE)) return null
        val rawType = incoming[AppSettings.KEY_PROXY_TYPE] as? String ?: invalid()
        val type = Proxy.Type.values().firstOrNull { it.name == rawType } ?: invalid()
        if (incoming.containsKey(AppSettings.KEY_PROXY_AUTH_PENDING) && incoming[AppSettings.KEY_PROXY_AUTH_PENDING] !is Boolean) invalid()
        val bypass = incoming[AppSettings.KEY_PROXY_BYPASS_ENABLED]?.let { it as? Boolean ?: invalid() } ?: false
        var host = ""
        var port = ""
        if (type != Proxy.Type.DIRECT) {
            val candidate = (incoming[AppSettings.KEY_PROXY_ADDRESS] as? String)?.trim() ?: invalid()
            if (candidate.isEmpty() || candidate.length > 253 || candidate.any { it.isWhitespace() || it in "/?#@\\" }) invalid()
            val rawPort = incoming[AppSettings.KEY_PROXY_PORT]
            val parsedPort = when (rawPort) {
                is String -> rawPort.toIntOrNull()
                is Int -> rawPort
                is Long -> rawPort.takeIf { it in 1L..65535L }?.toInt()
                else -> null
            }?.takeIf { it in 1..65535 } ?: invalid()
            host = try { HttpUrl.Builder().scheme("http").host(candidate).port(parsedPort).build().host }
            catch (_: IllegalArgumentException) { invalid() }
            port = parsedPort.toString()
        }
        val pending = type != Proxy.Type.DIRECT &&
            (incoming[AppSettings.KEY_PROXY_AUTH_PENDING] == true || hasCredentials(incoming))
        return linkedMapOf(
            AppSettings.KEY_PROXY_TYPE to type.name,
            AppSettings.KEY_PROXY_ADDRESS to host,
            AppSettings.KEY_PROXY_PORT to port,
            AppSettings.KEY_PROXY_LOGIN to "",
            AppSettings.KEY_PROXY_PASSWORD to "",
            AppSettings.KEY_PROXY_BYPASS_ENABLED to bypass,
            AppSettings.KEY_PROXY_AUTH_PENDING to pending,
        )
    }

    private fun hasCredentials(values: Map<String, *>) =
        (values[AppSettings.KEY_PROXY_LOGIN] as? String).orEmpty().isNotEmpty() ||
            (values[AppSettings.KEY_PROXY_PASSWORD] as? String).orEmpty().isNotEmpty()

    private fun invalid(): Nothing = throw InvalidProxyBackupSettingsException()
}
