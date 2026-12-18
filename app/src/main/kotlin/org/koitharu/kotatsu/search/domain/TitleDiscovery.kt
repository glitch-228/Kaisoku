package org.koitharu.kotatsu.search.domain

import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.core.parser.ParserMangaRepository
import org.koitharu.kotatsu.core.parser.updates.ModuleMangaRepository
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.parser.NativeSourceRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable

internal data class TitleHint(val name: String, val language: String, val primary: Boolean)
internal data class ReadingLink(val url: HttpUrl, val provider: String)
internal data class Discovery(val names: List<TitleHint>, val links: List<ReadingLink>) {
    fun alternate(query: String, language: String): String? = names.asSequence()
        .filterNot { it.name.equals(query, true) }
        .maxByOrNull { (if (it.language == language) 8 else if (it.language == "en") 4 else 0) +
            (if (it.primary) 2 else 0) + (if (it.language == "ja-Latn") 1 else 0) }?.name
}

private fun JSONArray?.records(limit: Int) = sequence {
    val items = this@records ?: return@sequence
    for (i in 0 until minOf(limit, items.length())) items.optJSONObject(i)?.let { yield(it) }
}

internal fun readingUrl(raw: String): HttpUrl? = raw.takeIf { it.length <= 2048 }?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
        it.encodedPath.length > 1 && it.query == null && it.fragment == null &&
        it.host.contains('.') && it.host.any(Char::isLetter) && ':' !in it.host &&
        !it.host.endsWith(".local") && !it.host.endsWith(".localhost")
}

internal fun discoverTitles(query: String, baka: JSONObject?, web: JSONObject?): Discovery {
    val links = mutableListOf<ReadingLink>()
    fun add(raw: String, provider: String) {
        readingUrl(raw)?.let { links.add(ReadingLink(it, provider)) }
    }
    // Only expand a title actually named by the query. A fuzzy sequel hit must not seed other sources.
    val names = baka?.optJSONArray("data").records(5).filter {
        it.optString("state") == "active" && it.optString("content_rating") == "safe"
    }.map { row ->
        row to row.optJSONArray("titles").records(100).map {
            TitleHint(it.optString("title").trim(), it.optString("language"), it.optBoolean("is_primary"))
        }.filter { it.name.length in 2..180 && !it.name.contains("://") }.toList()
    }.firstOrNull { (_, titles) -> titles.any { it.name.equals(query, true) } }?.let { (row, titles) ->
        for (link in row.optJSONArray("links").records(60)) {
            if (link.optString("type") == "webplatform") add(link.optString("url"), "MangaBaka")
        }
        titles
    }.orEmpty()
    if (web != null) {
        add(web.optString("AbstractURL"), "DuckDuckGo")
        for (result in web.optJSONArray("Results").records(16)) add(result.optString("FirstURL"), "DuckDuckGo")
    }
    return Discovery(names, links.distinctBy { it.url })
}

@Singleton
class TitleDiscovery @Inject constructor(
    private val settings: AppSettings,
    private val repositories: MangaRepository.Factory,
    private val context: MangaLoaderContext,
) {
    // No browser cookies, tracker account, request logging or disk response cache.
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).followRedirects(false)
            .retryOnConnectionFailure(false).build()
    }

    private suspend fun read(url: HttpUrl): JSONObject? = runCatchingCancellable {
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        client.newCall(request).await().use { response ->
            if (!response.isSuccessful || response.body.source().request(1048577L)) null
            else JSONObject(response.body.string())
        }
    }.getOrNull()

    internal suspend fun find(query: String): Discovery = withContext(Dispatchers.IO) {
        val baka = async {
            if (!settings.enrichBaka || settings.isIncognitoModeEnabled) null else
                read("https://api.mangabaka.org/v2/series/search".toHttpUrl().newBuilder()
                    .addQueryParameter("q", query).addQueryParameter("limit", "5")
                    .addQueryParameter("schema", "full").addQueryParameter("content_rating", "safe").build())
        }
        val web = async {
            if (!settings.enrichWeb || settings.isIncognitoModeEnabled) null else
                read("https://api.duckduckgo.com/".toHttpUrl().newBuilder()
                    .addQueryParameter("q", query).addQueryParameter("format", "json")
                    .addQueryParameter("no_html", "1").addQueryParameter("no_redirect", "1").build())
        }
        discoverTitles(query, baka.await(), web.await())
    }

    internal fun matching(source: MangaSource, links: List<ReadingLink>): ReadingLink? {
        if (links.isEmpty()) return null
        val repository = repositories.create(source) as? NativeSourceRepository ?: return null
        return links.firstOrNull { it.url.host.equals(repository.domain, ignoreCase = true) }
    }

    internal suspend fun resolve(source: MangaSource, link: ReadingLink): Manga? = withTimeoutOrNull(6000) {
        // The global URL dispatcher may try several editions, including disabled ones.
        // Resolve only within the exact repository that matched this link.
        val repository = repositories.create(source) as? NativeSourceRepository ?: return@withTimeoutOrNull null
        if (!link.url.host.equals(repository.domain, ignoreCase = true)) return@withTimeoutOrNull null
        val seed = when (repository) {
            is ParserMangaRepository -> repository.resolveReadingLink(context, link.url)
            is ModuleMangaRepository -> repository.resolveLink(link.url)
            else -> null
        } ?: return@withTimeoutOrNull null
        if (seed.source.name != source.name || !settings.sourceContentPolicy.allows(seed)) return@withTimeoutOrNull null
        (if (seed.chapters.isNullOrEmpty()) repository.getDetails(seed) else seed).takeIf {
            it.source.name == source.name && settings.sourceContentPolicy.allows(it)
        }
    }
}
