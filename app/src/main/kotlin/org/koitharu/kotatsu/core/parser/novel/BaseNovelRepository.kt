@file:OptIn(org.koitharu.kotatsu.parsers.InternalParsersApi::class)

package org.koitharu.kotatsu.core.parser.novel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.koitharu.kotatsu.core.cache.MemoryContentCache
import org.koitharu.kotatsu.core.parser.CachingMangaRepository
import org.koitharu.kotatsu.core.parser.ChapterTextRepository
import org.koitharu.kotatsu.core.util.ext.ensureSuccess
import org.koitharu.kotatsu.parsers.model.*
import org.koitharu.kotatsu.parsers.util.await
import java.io.IOException

abstract class BaseNovelRepository(
    cache: MemoryContentCache,
    protected val httpClient: OkHttpClient,
    override val source: NativeNovelSource,
) : CachingMangaRepository(cache), ChapterTextRepository {
    private val requests = Semaphore(2)
    override val sortOrders: Set<SortOrder> = setOf(SortOrder.POPULARITY, SortOrder.UPDATED, SortOrder.NEWEST, SortOrder.RELEVANCE)
    override var defaultSortOrder = SortOrder.POPULARITY
    override val filterCapabilities = MangaListFilterCapabilities(isSearchSupported = true, isSearchWithFiltersSupported = true)
    override suspend fun getFilterOptions() = MangaListFilterOptions()
    override suspend fun getPageUrl(page: MangaPage) = page.url
    override suspend fun getRelatedMangaImpl(seed: Manga): List<Manga> = emptyList()
    override suspend fun getChapterHtml(chapter: MangaChapter): String = getPages(chapter).joinToString("\n") { it.url }
    override suspend fun getChapterUrl(manga: Manga, chapter: MangaChapter) = chapter.url
    override suspend fun discover(order: SortOrder, filter: MangaListFilter) = getList(0, order, filter)
    override fun getImageClient() = httpClient
    override suspend fun getImageHeaders() = mapOf("Referer" to source.defaultUrl + "/")
    protected open val defaultUserAgent: String? = null

    protected suspend fun fetchDocument(url: String, headers: Map<String, String> = emptyMap()): Document =
        Jsoup.parse(fetchString(url, headers + ("Accept" to "text/html,application/xhtml+xml,*/*;q=0.8")), url)

    protected suspend fun fetchString(url: String, headers: Map<String, String> = emptyMap()): String =
        request(Request.Builder().url(url), headers)

    protected suspend fun postJson(url: String, jsonBody: String, headers: Map<String, String> = emptyMap()): String =
        request(Request.Builder().url(url).post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())), headers)

    protected suspend fun fetchRequest(value: Request): String = request(value.newBuilder(), emptyMap())

    private suspend fun request(builder: Request.Builder, headers: Map<String, String>): String = requests.withPermit {
        builder.tag(MangaSource::class.java, source).header("Accept-Language", "en-US,en;q=0.9")
        defaultUserAgent?.let { builder.header("User-Agent", it) }
        headers.forEach { (name, value) -> builder.header(name, value) }
        httpClient.newCall(builder.build()).await().use { response ->
            response.ensureSuccess()
            val body = response.body ?: throw IOException("Empty novel response")
            if (body.contentLength() > MAX_RESPONSE) throw IOException("Novel response is too large")
            kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                val input = body.source()
                input.request(MAX_RESPONSE + 1)
                if (input.buffer.size > MAX_RESPONSE) throw IOException("Novel response is too large")
                val bytes = input.readByteArray()
                if (bytes.size > MAX_RESPONSE) throw IOException("Novel response is too large")
                String(bytes, body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
            }
        }
    }

    companion object {
        private const val MAX_RESPONSE = 8L * 1024 * 1024
    }
}
