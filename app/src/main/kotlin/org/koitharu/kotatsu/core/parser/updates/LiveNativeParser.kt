package org.koitharu.kotatsu.core.parser.updates

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import org.koitharu.kotatsu.parsers.InternalParsersApi
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.MangaParser
import org.koitharu.kotatsu.parsers.MangaParserAuthProvider
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.model.*
import org.koitharu.kotatsu.parsers.model.search.MangaSearchQuery
import org.koitharu.kotatsu.parsers.util.LinkResolver
import java.io.IOException

/** Current enum/model ABI stays parent-owned, including every stored source/title/chapter identifier. */
@OptIn(InternalParsersApi::class)
internal class LiveNativeParser(
    override val source: MangaParserSource,
    private val context: MangaLoaderContext,
    builtIn: () -> MangaParser,
) : MangaParser {
    private val fallback by lazy(builtIn)

    private fun current(): Pair<MangaParser, NativeParserRuntime.Loaded?> {
        val bundle = NativeParserRuntime.selected(source.name) ?: return fallback to null
        return try { bundle.create(source, context) to bundle }
        catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) { NativeParserRuntime.quarantine(bundle, error); fallback to null }
        catch (error: LinkageError) { NativeParserRuntime.quarantine(bundle, error); fallback to null }
        catch (error: Error) { NativeParserRuntime.noteFatal(bundle, error); throw error }
    }

    private fun <T> property(block: (MangaParser) -> T): T {
        val (parser, bundle) = current()
        return try { block(parser) }
        catch (error: LinkageError) {
            if (bundle == null) throw error
            NativeParserRuntime.quarantine(bundle, error)
            block(fallback)
        } catch (error: Error) { NativeParserRuntime.noteFatal(bundle, error); throw error }
    }

    private suspend fun <T> operation(block: suspend (MangaParser) -> T): T {
        val (parser, bundle) = current()
        return try { block(parser) }
        catch (error: LinkageError) {
            if (bundle == null) throw error
            NativeParserRuntime.quarantine(bundle, error)
            throw IOException("Downloaded parser was incompatible; built-in sources are restored for retry", error)
        } catch (error: Error) { NativeParserRuntime.noteFatal(bundle, error); throw error }
    }

    internal val supportsRelatedDiscovery: Boolean get() = property {
        it.javaClass.getMethod("getRelatedManga", Manga::class.java, kotlin.coroutines.Continuation::class.java)
            .declaringClass.name != org.koitharu.kotatsu.parsers.core.AbstractMangaParser::class.java.name
    }

    override val availableSortOrders get() = property { it.availableSortOrders }
    @Deprecated("Legacy parser contract")
    override val searchQueryCapabilities get() = property { it.searchQueryCapabilities }
    override val filterCapabilities get() = property { it.filterCapabilities }
    override val config get() = property { it.config }
    override val configKeyDomain get() = property { it.configKeyDomain }
    override val domain get() = property { it.domain }
    override val authorizationProvider: MangaParserAuthProvider? get() {
        if (property { it.authorizationProvider } == null) return null
        return object : MangaParserAuthProvider {
            override val authUrl: String get() = property { requireNotNull(it.authorizationProvider).authUrl }
            override suspend fun isAuthorized(): Boolean = operation { it.authorizationProvider?.isAuthorized() ?: false }
            override suspend fun getUsername(): String = operation { requireNotNull(it.authorizationProvider).getUsername() }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val (parser, bundle) = current()
        return try { parser.intercept(chain) }
        catch (error: LinkageError) {
            if (bundle == null) throw error
            NativeParserRuntime.quarantine(bundle, error)
            // Never resubmit an HTTP request automatically; it may already have reached the server.
            throw IOException("Downloaded parser interceptor was incompatible; retry with built-in sources", error)
        } catch (error: Error) { NativeParserRuntime.noteFatal(bundle, error); throw error }
    }

    override fun onCreateConfig(keys: MutableCollection<ConfigKey<*>>) {
        keys.addAll(property { parser -> ArrayList<ConfigKey<*>>().also(parser::onCreateConfig) })
    }

    override fun getRequestHeaders() = property { it.getRequestHeaders() }
    @Deprecated("Legacy parser contract")
    override suspend fun getList(query: MangaSearchQuery): List<Manga> = operation { it.getList(query) }
    override suspend fun getList(offset: Int, order: SortOrder, filter: MangaListFilter): List<Manga> =
        operation { it.getList(offset, order, filter) }
    override suspend fun getDetails(manga: Manga): Manga = operation { it.getDetails(manga) }
    override suspend fun getPages(chapter: MangaChapter): List<MangaPage> = operation { it.getPages(chapter) }
    override suspend fun getPageUrl(page: MangaPage): String = operation { it.getPageUrl(page) }
    override suspend fun getFilterOptions(): MangaListFilterOptions = operation { it.getFilterOptions() }
    override suspend fun getFavicons(): Favicons = operation { it.getFavicons() }
    override suspend fun getRelatedManga(seed: Manga): List<Manga> = operation { it.getRelatedManga(seed) }
    override suspend fun resolveLink(resolver: LinkResolver, link: HttpUrl): Manga? = operation { it.resolveLink(resolver, link) }
}
