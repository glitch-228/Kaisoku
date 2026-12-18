package org.koitharu.kotatsu.core.parser.updates

import okhttp3.Interceptor
import org.koitharu.kotatsu.core.cache.MemoryContentCache
import org.koitharu.kotatsu.core.parser.*
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.SourceSettings
import org.koitharu.kotatsu.parsers.MangaParserAuthProvider
import org.koitharu.kotatsu.parsers.model.*
import org.koitharu.kotatsu.parsers.modules.api.SourceClientV2

internal open class ModuleMangaRepository protected constructor(
    override val source: MangaSource,
    private val bundle: NativeModuleRuntime.Loaded?,
    protected val client: SourceClientV2,
    cache: MemoryContentCache,
    private val settings: AppSettings,
    private val mirrors: MirrorSwitcher,
    private val imageClient: okhttp3.OkHttpClient,
) : CachingMangaRepository(cache), NativeSourceRepository {
    private fun <T> property(block: () -> T) = if (bundle == null) block() else NativeModuleRuntime.property(bundle, block)
    protected suspend fun <T> operation(block: suspend () -> T) = if (bundle == null) block() else NativeModuleRuntime.operation(bundle, block)
    override val sortOrders get() = property { client.sortOrders.also { require(it.isNotEmpty()) } }
    override val filterCapabilities get() = property { client.filterCapabilities }
    override var defaultSortOrder: SortOrder
        get() = getConfig().defaultSortOrder ?: if ((bundle?.descriptors?.get(source.name) ?: NativeModuleCatalogue.bundledText[source.name])?.isTextNovel == true) sortOrders.first()
            else settings.defaultBrowseSortOrder(sortOrders, sortOrders.first())
        set(value) { getConfig().defaultSortOrder = value }
    override var domain: String
        get() = property { client.domain }
        set(value) { getConfig()[property { client.domainKey }] = value }
    override val domains get() = property { client.domainKey.presetValues }
    override fun getConfig() = property { client.config as SourceSettings }
    override fun getConfigKeys() = property { client.configKeys() }
    override fun getRequestHeaders() = property { client.requestHeaders() }
    override fun getAvailableMirrors() = domains.toList()
    override suspend fun getFavicons() = operation { client.getFavicons() }
    override fun getAuthProvider(): MangaParserAuthProvider? {
        if (property { client.authorization } == null) return null
        return object : MangaParserAuthProvider {
            override val authUrl get() = property { requireNotNull(client.authorization).authUrl }
            override suspend fun isAuthorized() = operation { client.authorization?.isAuthorized() ?: false }
            override suspend fun getUsername() = operation { requireNotNull(client.authorization).getUsername() }
        }
    }
    override fun intercept(chain: Interceptor.Chain) = property { client.intercept(chain) }
    override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?) =
        mirrors.withMirrors(this) { operation { client.getList(offset, order ?: defaultSortOrder, filter ?: MangaListFilter.EMPTY) } }
    override suspend fun getDetailsImpl(manga: Manga) = mirrors.withMirrors(this) { operation { client.getDetails(manga) } }
    override suspend fun getPagesImpl(chapter: MangaChapter) = mirrors.withMirrors(this) { operation { client.getPages(chapter) } }
    override suspend fun getPageUrl(page: MangaPage) = operation { client.getPageUrl(page).also { require(it.isNotEmpty()) } }
    override suspend fun getFilterOptions() = operation { client.getFilterOptions() }
    override suspend fun getRelatedMangaImpl(seed: Manga) = operation { client.getRelated(seed) }
    override val supportsRelatedDiscovery get() = property { client.supportsRelated }
    override val supportsGenreDiscovery get() = true
    override suspend fun discover(order: SortOrder, filter: MangaListFilter) = operation { client.getList(0, order, filter) }
    override suspend fun discoverRelated(seed: Manga) = if (supportsRelatedDiscovery) operation { client.getRelated(seed) } else emptyList()
    override suspend fun getChapterUrl(manga: Manga, chapter: MangaChapter) = resolveChapterWebUrl(domain, chapter.url,
        mangaDex = source.name == "MANGADEX")
    override fun getImageClient() = imageClient
    suspend fun resolveLink(link: okhttp3.HttpUrl): Manga? = operation { client.resolveLink(link) }

    companion object {
        fun createBundledText(
            source: MangaSource,
            host: org.koitharu.kotatsu.parsers.modules.api.HostServicesV2,
            cache: MemoryContentCache,
            settings: AppSettings,
            mirrors: MirrorSwitcher,
            imageClient: okhttp3.OkHttpClient,
        ): ModuleMangaRepository? {
            if (source.name !in NativeModuleCatalogue.bundledText) return null
            val client = org.koitharu.kotatsu.parsers.modules.impl.NativeSourceModuleV2().create(source.name, host)
            return TextRepository(source, null, client, cache, settings, mirrors, imageClient)
        }

        fun create(
            source: MangaSource,
            bundle: NativeModuleRuntime.Loaded,
            client: SourceClientV2,
            cache: MemoryContentCache,
            settings: AppSettings,
            mirrors: MirrorSwitcher,
            imageClient: okhttp3.OkHttpClient,
        ): ModuleMangaRepository = if (requireNotNull(bundle.descriptors[source.name]).isTextNovel) {
            TextRepository(source, bundle, client, cache, settings, mirrors, imageClient)
        } else ModuleMangaRepository(source, bundle, client, cache, settings, mirrors, imageClient)
    }

    private class TextRepository(
        source: MangaSource,
        bundle: NativeModuleRuntime.Loaded?,
        client: SourceClientV2,
        cache: MemoryContentCache,
        settings: AppSettings,
        mirrors: MirrorSwitcher,
        imageClient: okhttp3.OkHttpClient,
    ) : ModuleMangaRepository(source, bundle, client, cache, settings, mirrors, imageClient), ChapterTextRepository {
        override suspend fun getChapterHtml(chapter: MangaChapter) = operation { client.getChapterHtml(chapter) }
        override suspend fun getImageHeaders() = getRequestHeaders().toMap()
    }

}
