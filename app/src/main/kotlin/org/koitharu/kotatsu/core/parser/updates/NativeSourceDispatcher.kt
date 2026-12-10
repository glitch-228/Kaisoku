package org.koitharu.kotatsu.core.parser.updates

import okhttp3.Interceptor
import org.koitharu.kotatsu.core.parser.*
import org.koitharu.kotatsu.core.prefs.SourceSettings
import org.koitharu.kotatsu.parsers.model.*

/** Properties never wait on startup IO; the first operation binds this repository for its lifetime. */
internal open class NativeSourceDispatcher protected constructor(
    override val source: MangaSource,
    private val configuration: SourceSettings,
    cache: org.koitharu.kotatsu.core.cache.MemoryContentCache,
    private val fallback: () -> MangaRepository,
    private val updated: () -> MangaRepository?,
) : CachingMangaRepository(cache), NativeSourceRepository {
    private val bundled by lazy(fallback)
    private var bound: MangaRepository? = null
    @Synchronized private fun current(): MangaRepository {
        bound?.let { return it }
        if (!NativeModuleRuntime.isReady) return bundled
        return (updated() ?: bundled).also { bound = it }
    }
    protected suspend fun <T> operation(block: suspend (MangaRepository) -> T): T {
        NativeModuleRuntime.awaitReady()
        return block(current())
    }
    val isUnavailable: Boolean get() = current() is EmptyMangaRepository
    override fun invalidateSourceCache() { invalidateCache() }
    private fun native() = current() as? NativeSourceRepository
    override val sortOrders get() = current().sortOrders
    override val filterCapabilities get() = current().filterCapabilities
    override var defaultSortOrder: SortOrder
        get() = current().defaultSortOrder
        set(value) { current().defaultSortOrder = value }
    override var domain: String
        get() = native()?.domain ?: (source as? org.koitharu.kotatsu.core.parser.novel.NativeNovelSource)?.domain.orEmpty()
        set(value) { native()?.domain = value }
    override val domains get() = native()?.domains ?: arrayOf(domain)
    override fun getConfig() = native()?.getConfig() ?: configuration
    override fun getConfigKeys() = native()?.getConfigKeys() ?: emptyList()
    override fun getRequestHeaders() = native()?.getRequestHeaders() ?: okhttp3.Headers.Builder()
        .apply { if (domain.isNotEmpty()) add("Referer", "https://$domain/") }.build()
    override fun getAuthProvider() = native()?.getAuthProvider()
    override fun getAvailableMirrors() = domains.toList()
    override suspend fun getFavicons() = operation { (it as? NativeSourceRepository)?.getFavicons() ?: Favicons.EMPTY }
    override fun intercept(chain: Interceptor.Chain) = (current() as? Interceptor)?.intercept(chain) ?: chain.proceed(chain.request())
    override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?) = operation { it.getList(offset, order, filter) }
    override suspend fun getDetailsImpl(manga: Manga) = operation {
        if (it is CachingMangaRepository) it.loadSourceDetails(manga) else it.getDetails(manga)
    }
    override val supportsLightweightMetadata get() = current().supportsLightweightMetadata
    override suspend fun getLightweightMetadataImpl(manga: Manga) = operation { it.getLightweightMetadata(manga) }
    override suspend fun getPagesImpl(chapter: MangaChapter) = operation {
        if (it is CachingMangaRepository) it.loadSourcePages(null, chapter) else it.getPages(chapter)
    }
    override suspend fun getPagesImpl(manga: Manga, chapter: MangaChapter) = operation {
        if (it is CachingMangaRepository) it.loadSourcePages(manga, chapter) else it.getPages(manga, chapter)
    }
    override suspend fun getPageUrl(page: MangaPage) = operation { it.getPageUrl(page) }
    override suspend fun getPageRequest(page: MangaPage) = operation { it.getPageRequest(page) }
    override fun createPageRequest(pageUrl: String, page: MangaPage) = current().createPageRequest(pageUrl, page)
    override fun getImageClient() = current().getImageClient()
    override suspend fun getChapterUrl(manga: Manga, chapter: MangaChapter) = operation { it.getChapterUrl(manga, chapter) }
    override suspend fun getFilterOptions() = operation { it.getFilterOptions() }
    override suspend fun getRelatedMangaImpl(seed: Manga) = operation {
        if (it is CachingMangaRepository) it.loadSourceRelated(seed) else it.getRelated(seed)
    }
    override suspend fun discover(order: SortOrder, filter: MangaListFilter) = operation { it.discover(order, filter) }
    override val supportsRelatedDiscovery get() = current().supportsRelatedDiscovery
    override val supportsGenreDiscovery get() = current().supportsGenreDiscovery
    override suspend fun discoverRelated(seed: Manga) = operation { it.discoverRelated(seed) }
    companion object {
        fun create(
            source: MangaSource,
            configuration: SourceSettings,
            cache: org.koitharu.kotatsu.core.cache.MemoryContentCache,
            fallback: () -> MangaRepository,
            updated: () -> MangaRepository?,
        ): NativeSourceDispatcher = if (source.hasChapterText()) {
            TextDispatcher(source, configuration, cache, fallback, updated)
        } else NativeSourceDispatcher(source, configuration, cache, fallback, updated)
    }

    private class TextDispatcher(
        source: MangaSource,
        configuration: SourceSettings,
        cache: org.koitharu.kotatsu.core.cache.MemoryContentCache,
        fallback: () -> MangaRepository,
        updated: () -> MangaRepository?,
    ) : NativeSourceDispatcher(source, configuration, cache, fallback, updated), ChapterTextRepository {
        override suspend fun getChapterHtml(chapter: MangaChapter) = operation {
            (it as? ChapterTextRepository)?.getChapterHtml(chapter)
                ?: throw UnsupportedOperationException("This source does not provide chapter text")
        }
        override suspend fun getImageHeaders() = operation {
            (it as? ChapterTextRepository)?.getImageHeaders() ?: emptyMap()
        }
    }
}
