package org.koitharu.kotatsu.core.parser.lnreader

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Host matching is exact: sibling sites and parent domains are not interchangeable sources. */
internal fun matchesNovelWebsite(link: HttpUrl, site: String?): Boolean {
    val base = site?.toHttpUrlOrNull() ?: return false
    return link.isHttps && base.isHttps && link.host == base.host && link.port == base.port &&
        base.username.isEmpty() && base.password.isEmpty() &&
        link.username.isEmpty() && link.password.isEmpty() && link.encodedPath.length > 1
}

/** Invert only a URL that the installed plugin proves it can produce. No title search or guessed IDs. */
internal suspend fun novelPathForLink(
    link: HttpUrl,
    site: String?,
    pluginId: String? = null,
    resolveUrl: suspend (String) -> String?,
): String? {
    if (!matchesNovelWebsite(link, site)) return null
    // Rulate's published API contract identifies a book solely by its numeric /book/<id> path.
    // Other plugins keep the complete query: it may be their only title identifier.
    val rulateBook = pluginId.equals("rulate-api", ignoreCase = true) && link.host == "tl.rulate.ru" &&
        rulateBookPath.matches(link.encodedPath)
    val target = link.newBuilder().fragment(null).apply { if (rulateBook) query(null) }.build()
    val relative = target.encodedPath + target.encodedQuery?.let { "?$it" }.orEmpty()
    val candidates = linkedSetOf(target.toString(), relative, relative.removePrefix("/"))
    if (target.query == null) {
        candidates += target.encodedPath.trim('/')
        candidates += target.encodedPath.trimEnd('/')
        target.pathSegments.lastOrNull { it.isNotEmpty() }?.let(candidates::add)
    }
    for (path in candidates) {
        val result = resolveUrl(path)?.toHttpUrlOrNull() ?: continue
        if (result.isHttps && result.username.isEmpty() && result.password.isEmpty() &&
            result.host == target.host && result.port == target.port &&
            result.encodedPath.trimEnd('/') == target.encodedPath.trimEnd('/') && result.query == target.query) {
            return path
        }
    }
    return null
}

private val rulateBookPath = Regex("^/book/[0-9]+/?$")

/** One reported legacy spelling, offered as a separate current-source entry after confirmation. */
internal fun isKnownRulateSourceReplacement(from: String?, to: String, site: String?): Boolean {
    val website = site?.toHttpUrlOrNull() ?: return false
    return from == "lnreader:Rulate-api" && to == "lnreader:rulate-api" &&
        website.isHttps && website.host == "tl.rulate.ru" && website.port == 443 &&
        website.username.isEmpty() && website.password.isEmpty() && website.query == null && website.fragment == null &&
        website.encodedPath == "/"
}

internal data class NovelAppLinkInput(
    val raw: String,
    val site: HttpUrl,
    val url: HttpUrl,
    val absolute: Boolean,
)

/** Validate an external app-link value before starting any plugin context; retain its raw identity. */
internal fun checkedNovelAppLinkInput(path: String, site: String?): NovelAppLinkInput {
    require(path.isNotBlank() && path.length <= 2048 && path == path.trim() && "|||" !in path) { "Invalid novel link" }
    val base = site?.toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid novel source website")
    require(base.isHttps && base.username.isEmpty() && base.password.isEmpty()) { "Invalid novel source website" }
    val input = novelAppLinkInput(path, base)
    var decoded = path
    repeat(8) {
        require(decoded.none { it.isISOControl() || it == '\u2028' || it == '\u2029' } && '\\' !in decoded &&
            decoded == decoded.trim() && "|||" !in decoded) { "Invalid novel link" }
        if (decoded != path) {
            if (input.absolute) {
                // A literal validated authority may have encoded path/query characters after it.
                novelAppLinkInput(decoded, base)
            } else require(!novelUriScheme.containsMatchIn(decoded) && !decoded.startsWith("//")) {
                "Encoded novel link authority is not supported"
            }
        }
        val next = novelAsciiEscape.replace(decoded) { match ->
            val value = match.groupValues[1].toInt(16)
            if (value <= 127) value.toChar().toString() else match.value
        }
        if (next == decoded) return input
        decoded = next
    }
    throw IllegalArgumentException("Novel link encoding is too deep")
}

private fun novelAppLinkInput(path: String, site: HttpUrl): NovelAppLinkInput {
    val scheme = novelUriScheme.containsMatchIn(path)
    require(!scheme || path.startsWith("https://", ignoreCase = true)) { "Invalid novel link scheme" }
    val authorityStart = if (scheme) 8 else if (path.startsWith("//")) 2 else -1
    if (authorityStart >= 0) {
        val end = path.indexOfAny(charArrayOf('/', '?', '#'), authorityStart).takeIf { it >= 0 } ?: path.length
        require('%' !in path.substring(authorityStart, end)) { "Encoded novel link authority is not supported" }
    }
    val url = site.resolve(path) ?: throw IllegalArgumentException("Invalid novel link")
    requireNovelOrigin(url, site)
    return NovelAppLinkInput(path, site, url, scheme || path.startsWith("//"))
}

/** The callback returns null only when the plugin has no resolveUrl method. */
internal suspend fun checkedNovelAppLinkUrl(
    input: NovelAppLinkInput,
    resolveUrl: suspend (String) -> String?,
): HttpUrl {
    val resolved = resolveUrl(input.raw)
    val publicUrl = if (resolved == null) input.url else checkedNovelAppLinkInput(resolved, input.site.toString()).url
    requireNovelOrigin(publicUrl, input.site)
    if (input.absolute) require(publicUrl.encodedPath == input.url.encodedPath && publicUrl.encodedQuery == input.url.encodedQuery) {
        "The source returned a different novel link"
    }
    return publicUrl
}

private fun requireNovelOrigin(url: HttpUrl, site: HttpUrl) {
    require(url.isHttps && url.host == site.host && url.port == site.port &&
        url.username.isEmpty() && url.password.isEmpty()) { "Novel link is outside the source website" }
}

private val novelUriScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
private val novelAsciiEscape = Regex("%([0-9A-Fa-f]{2})")
