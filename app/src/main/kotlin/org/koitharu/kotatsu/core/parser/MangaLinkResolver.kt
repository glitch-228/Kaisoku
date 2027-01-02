package org.koitharu.kotatsu.core.parser

import android.net.Uri
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import coil3.request.CachePolicy
import dagger.Reusable
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.util.ext.isHttpUrl
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.exception.NotFoundException
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.almostEquals
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

@Reusable
class MangaLinkResolver @Inject constructor(
	private val repositoryFactory: MangaRepository.Factory,
	private val dataRepository: MangaDataRepository,
	private val context: MangaLoaderContext,
	private val sourceRecovery: LinkSourceRecovery,
) {

	suspend fun resolve(uri: Uri): Manga {
		return if (uri.scheme == "kaisoku" || uri.scheme == "kotatsu" || uri.host == "kotatsu.app" || uri.host == "kaisoku.app") {
			resolveAppLink(uri)
		} else {
			resolveExternalLink(uri.toString())
		} ?: throw NotFoundException("Cannot resolve link", uri.toString())
	}

    internal suspend fun resolveWithSource(uri: Uri, sourceName: String): Manga {
        return if (uri.scheme == "kaisoku" || uri.scheme == "kotatsu" || uri.host == "kotatsu.app" || uri.host == "kaisoku.app") {
            val requested = uri.getQueryParameter("source")
            val replacement = sourceRecovery.isKnownReplacement(requested, sourceName) &&
                uri.getQueryParameter("url")?.all(Char::isDigit) == true && !uri.getQueryParameter("url").isNullOrEmpty()
            require(requested == sourceName || replacement) { "The link names a different source" }
            resolveAppLink(uri, sourceName)
        } else {
            resolveExternalLink(uri.toString(), sourceName)
        }?.also { require(it.source.name == sourceName) { "The source returned a different title source" } }
            ?: throw NotFoundException("Cannot resolve link", uri.toString())
    }

	private suspend fun resolveAppLink(uri: Uri, selectedSource: String? = null): Manga? {
		require(uri.isMangaAppLink()) { "Invalid url" }
		uri.getQueryParameter("id")?.let { mangaId ->
			// short url
			return dataRepository.findMangaById(mangaId.toLong(), withChapters = false)
		}
		val sourceName = selectedSource ?: requireNotNull(uri.getQueryParameter("source")) { "Source is not specified" }
		sourceRecovery.refreshNovels()
		val source = MangaSource(sourceName)
		require(source != UnknownMangaSource) { "Manga source $sourceName is not supported" }
        sourceRecovery.ensureEnabled(uri, source)
		val repo = repositoryFactory.create(source)
		if (repo is org.koitharu.kotatsu.core.parser.lnreader.LnReaderMangaRepository &&
            repo.source.site?.toHttpUrlOrNull()?.isHttps == true) {
            val path = uri.getQueryParameter("url") ?: return null
            return repo.resolveNovelPath(path, uri.getQueryParameter("name").orEmpty())
        }
		return repo.findExact(
			url = uri.getQueryParameter("url"),
			title = uri.getQueryParameter("name"),
		)
	}

	private suspend fun resolveExternalLink(uri: String, preferredSource: String? = null): Manga? {
        sourceRecovery.refreshNovels()
		dataRepository.findMangaByPublicUrl(uri)?.let {
            if (preferredSource == null || it.source.name == preferredSource) {
                sourceRecovery.ensureEnabled(Uri.parse(uri), it.source)
                return it
            }
		}
        org.koitharu.kotatsu.core.parser.updates.NativeModuleRuntime.awaitReady()
        val host = org.koitharu.kotatsu.core.parser.updates.ModuleHostServices(context)
        val link = uri.toHttpUrl()
        require(link.username.isEmpty() && link.password.isEmpty() && uri.length <= 2048) { "Invalid title link" }
        // Preserve the established module -> bundled parser priority before hosted alternatives.
        for (bundle in org.koitharu.kotatsu.core.parser.updates.NativeModuleRuntime.sourceBundles()) {
            if (preferredSource != null && preferredSource !in bundle.manifest.sources) continue
            runCatchingCancellable {
                org.koitharu.kotatsu.core.parser.updates.NativeModuleRuntime.operation(bundle) {
                    bundle.sources?.resolveLink(link, host)?.also { require(it.source.name in bundle.manifest.sources) }
                }
            }.getOrNull()?.takeIf { preferredSource == null || it.source.name == preferredSource }?.let {
                sourceRecovery.ensureEnabled(Uri.parse(uri), it.source)
                return it
            }
        }
        val native = context.newLinkResolver(uri)
        native.getSource()?.let { source ->
            if (preferredSource == null || source.name == preferredSource) {
                sourceRecovery.ensureEnabled(Uri.parse(uri), source)
                native.getManga()?.takeIf { preferredSource == null || it.source.name == preferredSource }?.let {
                    sourceRecovery.ensureEnabled(Uri.parse(uri), it.source)
                    return it
                }
            }
        }
        val external = sourceRecovery.installedFor(link).filter { preferredSource == null || it.name == preferredSource }
        if (external.size > 1) {
            throw LinkSourceRecoveryRequired(Uri.parse(uri), external.map(::LinkSourceCandidate))
        }
        external.singleOrNull()?.let { source ->
            sourceRecovery.ensureEnabled(Uri.parse(uri), source)
            return when (val repository = repositoryFactory.create(source)) {
                is org.koitharu.kotatsu.core.parser.lnreader.LnReaderMangaRepository -> repository.resolveReadingLink(link)
                is org.koitharu.kotatsu.core.parser.mihon.MihonMangaRepository -> repository.resolveReadingLink(link)
                else -> null
            }
        }
        val available = sourceRecovery.available(sourceName = preferredSource, link = link)
        if (available.isNotEmpty()) throw LinkSourceRecoveryRequired(Uri.parse(uri), available)
        return null
	}

	private suspend fun MangaRepository.findExact(url: String?, title: String?): Manga? {
		if (!title.isNullOrEmpty()) {
			val list = getList(0, null, MangaListFilter(query = title))
			if (url != null) {
				list.find { it.url == url }?.let {
					return it
				}
			}
			list.takeIf { url == null }?.minByOrNull { it.title.levenshteinDistance(title) }
				?.takeIf { it.title.almostEquals(title, 0.2f) }
				?.let { return it }
		}
		val seed = getDetailsNoCache(
			getSeedManga(source, url ?: return null, title),
		)
		return runCatchingCancellable {
			val seedTitle = seed.title.ifEmpty {
				seed.altTitle
			}.ifNullOrEmpty {
				seed.author
			} ?: return@runCatchingCancellable null
			val seedList = getList(0, null, MangaListFilter(query = seedTitle))
			seedList.first { x -> x.url == url }
		}.getOrThrow()
	}

	private suspend fun MangaRepository.getDetailsNoCache(manga: Manga): Manga = if (this is CachingMangaRepository) {
		getDetails(manga, CachePolicy.READ_ONLY)
	} else {
		getDetails(manga)
	}

	private fun getSeedManga(source: MangaSource, url: String, title: String?) = Manga(
		id = run {
			var h = 1125899906842597L
			source.name.forEach { c ->
				h = 31 * h + c.code
			}
			url.forEach { c ->
				h = 31 * h + c.code
			}
			h
		},
		title = title.orEmpty(),
		altTitle = null,
		url = url,
		publicUrl = "",
		rating = 0.0f,
		isNsfw = source.isNsfw(),
		coverUrl = "",
		tags = emptySet(),
		state = null,
		author = null,
		largeCoverUrl = null,
		description = null,
		chapters = null,
		source = source,
	)

	private fun Uri.isMangaAppLink(): Boolean {
		return pathSegments.singleOrNull() == "manga" || host == "manga" && pathSegments.isEmpty()
	}

	companion object {

        /** Website links explicitly pasted into a submitted search, including bare domain/path forms. */
        fun extractSearchLinks(query: String): List<okhttp3.HttpUrl> = QueryLinkExtractor.extract(query)

        fun containsSearchLink(query: String): Boolean = QueryLinkExtractor.containsLink(query)

		fun isValidLink(str: String): Boolean {
			return str.isHttpUrl()
				|| str.startsWith("kaisoku://", ignoreCase = true)
				|| str.startsWith("kotatsu://", ignoreCase = true)
		}
	}
}
