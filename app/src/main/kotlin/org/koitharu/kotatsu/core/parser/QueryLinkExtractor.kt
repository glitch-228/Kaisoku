package org.koitharu.kotatsu.core.parser

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only explicit submitted text is inspected; source matching happens before any URL is fetched. */
internal object QueryLinkExtractor {
    private const val MAX_QUERY_CHARS = 8192
    private const val MAX_URL_CHARS = 2048
    private const val MAX_LINKS = 4
    private val candidates = Regex(
        """(?i)https?://[^\s<>"`]+|(?<![@\w/])(?:[\p{L}0-9](?:[\p{L}0-9-]*[\p{L}0-9])?\.)+[\p{L}]{2,63}(?::[0-9]{1,5})?/[^\s<>"`]+""",
    )

    fun containsLink(text: String): Boolean = candidates.containsMatchIn(text.take(MAX_QUERY_CHARS))

    fun extract(text: String): List<HttpUrl> {
        if (text.length > MAX_QUERY_CHARS) return emptyList()
        return candidates.findAll(text).take(16).mapNotNull { match ->
            val cleaned = cleanPunctuation(match.value)
            if (cleaned.length > MAX_URL_CHARS) return@mapNotNull null
            val url = (if (cleaned.contains("://")) cleaned else "https://$cleaned").toHttpUrlOrNull()
                ?: return@mapNotNull null
            url.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.encodedPath.length > 1 }
        }.distinct().take(MAX_LINKS).toList()
    }

    private fun cleanPunctuation(raw: String): String {
        var value = raw.trimEnd('.', ',', ';', '!', '\'', '’')
        for ((close, open) in listOf(')' to '(', ']' to '[', '}' to '{')) {
            while (value.endsWith(close) && value.count { it == close } > value.count { it == open }) {
                value = value.dropLast(1).trimEnd('.', ',', ';', '!', '\'', '’')
            }
        }
        return value
    }
}
