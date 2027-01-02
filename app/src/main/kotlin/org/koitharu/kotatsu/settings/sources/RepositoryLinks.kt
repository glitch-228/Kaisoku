package org.koitharu.kotatsu.settings.sources

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koitharu.kotatsu.core.parser.mihon.repo.MihonExtensionRepoStore
import java.net.URI
import java.net.URLDecoder

internal enum class RepositoryKind { MIHON, LNREADER }

/** Incoming links only prepare a user confirmation; parsing never fetches or trusts a repository. */
internal object RepositoryLinks {
    private const val MAX_LINK_LENGTH = 8192

    fun sharedText(value: String, kind: RepositoryKind): String? {
        if (value.length > MAX_LINK_LENGTH) return null
        incoming(value, kind)?.let { return it }
        return Regex("""(?:https://|kaisoku://|kotatsu://|tachiyomi://|mihon://|lnreader://)[^\s<>"']+""")
            .findAll(value).take(4).mapNotNull { incoming(it.value.trimEnd('.', ',', ';', ')', ']'), kind) }
            .distinct().toList().singleOrNull()
    }

    fun incoming(value: String, kind: RepositoryKind): String? {
        val raw = value.trim().takeIf { it.length in 1..MAX_LINK_LENGTH && it.none(Char::isISOControl) } ?: return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme == "https") {
            if (kind == RepositoryKind.MIHON && uri.host.equals("keiyoushi.github.io", true) &&
                uri.path == "/add-repo" && uri.rawUserInfo == null && uri.port == -1 && uri.fragment == null &&
                uri.rawQuery == null) return MihonExtensionRepoStore.KEIYOUSHI_INDEX_URL
            if (kind == RepositoryKind.MIHON &&
                raw == "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json") {
                return MihonExtensionRepoStore.KEIYOUSHI_INDEX_URL
            }
            return index(raw, kind)
        }
        if (uri.rawUserInfo != null || uri.port != -1 || uri.fragment != null) return null
        val route = when (kind) {
            RepositoryKind.MIHON ->
                (scheme in setOf("kaisoku", "kotatsu", "tachiyomi") && uri.host == "add-repo" ||
                    scheme == "mihon" && uri.host == "extension-store") && uri.path.orEmpty().isEmpty()
            RepositoryKind.LNREADER -> scheme == "lnreader" && uri.host == "repo" && uri.path == "/add"
        }
        if (!route) return null
        val query = uri.rawQuery?.split('&')?.singleOrNull() ?: return null
        if (query.substringBefore('=') != "url" || '=' !in query) return null
        val nested = runCatching { URLDecoder.decode(query.substringAfter('='), "UTF-8") }.getOrNull() ?: return null
        return index(nested, kind)
    }

    fun index(value: String, kind: RepositoryKind): String? {
        if (value.length !in 1..MAX_LINK_LENGTH || value.any(Char::isISOControl)) return null
        val url = value.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query != null || url.fragment != null) return null
        val name = url.pathSegments.lastOrNull() ?: return null
        val valid = when (kind) {
            RepositoryKind.MIHON -> name in setOf("index.min.json", "index.json", "index.pb")
            RepositoryKind.LNREADER -> name.endsWith(".json", ignoreCase = true)
        }
        return url.toString().takeIf { valid }
    }
}
