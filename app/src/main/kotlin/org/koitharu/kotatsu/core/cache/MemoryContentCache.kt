package org.koitharu.kotatsu.core.cache

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import org.koitharu.kotatsu.core.util.ext.isLowRamDevice
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaSource
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MemoryContentCache @Inject constructor(application: Application) : ComponentCallbacks2 {

	private val isLowRam = application.isLowRamDevice()

	private val detailsCache = ExpiringLruCache<SafeDeferred<Manga>>(if (isLowRam) 1 else 4, 5, TimeUnit.MINUTES)
	private val extensionPages = ExpiringLruCache<PageEntry>(if (isLowRam) 1 else 4, 90, TimeUnit.SECONDS)
    private var generation = extensionGeneration.get()

    @Synchronized
    private fun pagesFor(source: MangaSource): ExpiringLruCache<PageEntry> {
        if (source !is org.koitharu.kotatsu.core.parser.mihon.MihonMangaSource) return pagesCache
        val current = extensionGeneration.get()
        if (current != generation) {
            extensionPages.clear()
            generation = current
        }
        return extensionPages
    }

    fun removePages(source: MangaSource) = pagesFor(source).removeAll(source)

    private val pagesCache =
		ExpiringLruCache<PageEntry>(if (isLowRam) 1 else 4, 10, TimeUnit.MINUTES)
	private val relatedMangaCache =
		ExpiringLruCache<SafeDeferred<List<Manga>>>(if (isLowRam) 1 else 3, 10, TimeUnit.MINUTES)

	init {
		application.registerComponentCallbacks(this)
	}

	suspend fun getDetails(source: MangaSource, url: String): Manga? {
		return detailsCache[Key(source, url)]?.awaitOrNull()
	}

	fun putDetails(source: MangaSource, url: String, details: SafeDeferred<Manga>) {
		detailsCache[Key(source, url)] = details
	}

    fun removeDetails(source: MangaSource, url: String, expected: SafeDeferred<Manga>) {
        detailsCache.remove(Key(source, url), expected)
    }

	suspend fun getPages(source: MangaSource, url: String, mangaUrl: String? = null): List<MangaPage>? {
		val key = Key(source, url, mangaUrl)
        val store = pagesFor(source)
        val cached = store[key] ?: return null
        val pages = cached.request.awaitOrNull()
        if (store === extensionPages && (cached.generation != extensionGeneration.get() ||
                pages.isNullOrEmpty() || !cached.canReuse(pages))) {
            store.remove(key, cached)
            return null
        }
        return pages
    }

    fun putPages(source: MangaSource, url: String, pages: SafeDeferred<List<MangaPage>>,
        mangaUrl: String? = null, generation: Long = extensionGeneration.get()) {
        pagesFor(source)[Key(source, url, mangaUrl)] = PageEntry(pages, generation)
    }

    private class PageEntry(val request: SafeDeferred<List<MangaPage>>, val generation: Long) {
        @Volatile private var reusable: Boolean? = null

        fun canReuse(pages: List<MangaPage>): Boolean = reusable ?: pages.none { page ->
            val uri = android.net.Uri.parse(page.url)
            when {
                !uri.isHierarchical -> false
                uri.scheme == "https" || uri.scheme == "http" -> uri.query != null
                else -> uri.getQueryParameter("image_url")?.contains('?') == true ||
                    uri.getQueryParameter("page_url")?.contains('?') == true
            }
        }.also { reusable = it }
    }

	suspend fun getRelatedManga(source: MangaSource, url: String): List<Manga>? {
		return relatedMangaCache[Key(source, url)]?.awaitOrNull()
	}

	fun putRelatedManga(source: MangaSource, url: String, related: SafeDeferred<List<Manga>>) {
		relatedMangaCache[Key(source, url)] = related
	}

	fun clear(source: MangaSource) {
		clearCache(detailsCache, source)
		clearCache(pagesCache, source)
        clearCache(extensionPages, source)
		clearCache(relatedMangaCache, source)
	}

	override fun onConfigurationChanged(newConfig: Configuration) = Unit

	override fun onLowMemory() = Unit

	override fun onTrimMemory(level: Int) {
		trimCache(detailsCache, level)
		trimCache(pagesCache, level)
        trimCache(extensionPages, level)
		trimCache(relatedMangaCache, level)
	}

	private fun trimCache(cache: ExpiringLruCache<*>, level: Int) {
		when (level) {
			ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
			ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
			ComponentCallbacks2.TRIM_MEMORY_MODERATE -> cache.clear()

			ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
			ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
			ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> cache.trimToSize(1)

			else -> cache.trimToSize(cache.maxSize / 2)
		}
	}

	private fun clearCache(cache: ExpiringLruCache<*>, source: MangaSource) {
		cache.removeAll(source)
	}

	internal object Accounts {
        fun changed() { extensionGeneration.incrementAndGet() }
        fun current() = extensionGeneration.get()
    }

    data class Key(
		val source: MangaSource,
		val url: String,
        val mangaUrl: String? = null,
	)
}

private val extensionGeneration = java.util.concurrent.atomic.AtomicLong()
