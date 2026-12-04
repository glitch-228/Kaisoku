package org.koitharu.kotatsu.core.parser.favicon

import androidx.core.graphics.drawable.toBitmap as drawableToBitmap
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Build
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.pxOrElse
import coil3.toAndroidUri
import coil3.toBitmap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toOkioPath
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.CloudFlareProtectedException
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.parser.EmptyMangaRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.parser.NativeSourceRepository
import org.koitharu.kotatsu.core.parser.PluginMangaRepository
import org.koitharu.kotatsu.core.parser.external.ExternalMangaRepository
import org.koitharu.kotatsu.core.parser.mihon.MihonMangaRepository
import org.koitharu.kotatsu.customsource.domain.CustomMangaSource
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.faviconCacheOnlyKey
import org.koitharu.kotatsu.core.util.ext.fetch
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toMimeTypeOrNull
import org.koitharu.kotatsu.local.data.FaviconCache
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageCache
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import javax.inject.Inject
import coil3.Uri as CoilUri

class FaviconFetcher(
	private val uri: Uri,
	private val options: Options,
	private val imageLoader: ImageLoader,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val localStorageCache: LocalStorageCache,
) : Fetcher {

	override suspend fun fetch(): FetchResult? {
		val mangaSource = MangaSource(uri.schemeSpecificPart)
		val isCacheOnly = options.extras[faviconCacheOnlyKey] == true

		if (mangaSource is CustomMangaSource) {
			// Browser sources store the icon that was resolved when the site was added; there is no
			// parser to ask for favicons, so fall through to the letter avatar when it is missing.
			val iconUrl = mangaSource.source.iconUrl
				?: throw NoSuchElementException("No icon for ${mangaSource.name}")
			return imageLoader.fetch(iconUrl, options)
		}

		return when (val repo = mangaRepositoryFactory.create(mangaSource)) {
			is NativeSourceRepository -> fetchParserFavicon(repo)
			is PluginMangaRepository -> fetchPluginParserFavicon(repo)
			is ExternalMangaRepository -> fetchPluginIcon(repo)
			is MihonMangaRepository -> fetchMihonIcon(repo)
			// A source with no repository has no icon to fetch: fail so callers fall back to their
			// letter avatar / placeholder instead of rendering a blank white square.
			is EmptyMangaRepository -> throw NoSuchElementException("No favicon for ${mangaSource.name}")

			is LocalMangaRepository -> imageLoader.fetch(R.drawable.ic_storage, options)

			else -> if (isCacheOnly) {
				throw NoSuchElementException("No cached favicon for ${repo.javaClass.simpleName}")
			} else {
				throw IllegalArgumentException("Unsupported repo ${repo.javaClass.simpleName}")
			}
		}
	}

	private suspend fun fetchParserFavicon(repository: NativeSourceRepository): FetchResult {
		return fetchParserFavicons(repository.source.name) {
			repository.getFavicons()
		}
	}

	private suspend fun fetchPluginParserFavicon(repository: PluginMangaRepository): FetchResult {
		return fetchParserFavicons(repository.source.name) {
			repository.getFavicons()
		}
	}

	private suspend fun fetchParserFavicons(
		sourceName: String,
		getFavicons: suspend () -> org.koitharu.kotatsu.parsers.model.Favicons,
	): FetchResult {
		val sizePx = maxOf(
			options.size.width.pxOrElse { FALLBACK_SIZE },
			options.size.height.pxOrElse { FALLBACK_SIZE },
		)
		val cacheKey = options.diskCacheKey ?: "${sourceName}_$sizePx"
		if (options.diskCachePolicy.readEnabled) {
			localStorageCache[cacheKey]?.let { file ->
				return SourceFetchResult(
					source = ImageSource(file.toOkioPath(), FileSystem.SYSTEM),
					mimeType = MimeTypes.probeMimeType(file)?.toString(),
					dataSource = DataSource.DISK,
				)
			}
		}
		if (options.extras[faviconCacheOnlyKey] == true) {
			throw NoSuchElementException("No cached favicon for $sourceName")
		}
		var favicons = getFavicons()
		var lastError: Exception? = null
		while (favicons.isNotEmpty()) {
			currentCoroutineContext().ensureActive()
			val icon = favicons.find(sizePx) ?: throwNSEE(lastError)
			try {
				val result = imageLoader.fetch(icon.url, options)
				if (result != null) {
					return if (options.diskCachePolicy.writeEnabled) {
						writeToCache(cacheKey, result)
					} else {
						result
					}
				} else {
					favicons -= icon
				}
			} catch (e: CloudFlareProtectedException) {
				throw e
			} catch (e: IOException) {
				lastError = e
				favicons -= icon
			}
		}
		throwNSEE(lastError)
	}

	private suspend fun fetchPluginIcon(repository: ExternalMangaRepository): FetchResult {
		val source = repository.source
		val pm = options.context.packageManager
		val icon = runInterruptible {
			val provider = pm.resolveContentProvider(source.authority, 0)
			provider?.loadIcon(pm) ?: pm.getApplicationIcon(source.packageName)
		}
		return ImageFetchResult(
			image = icon.nonAdaptive().toFaviconBitmap(
                maxOf(options.size.width.pxOrElse { FALLBACK_SIZE }, options.size.height.pxOrElse { FALLBACK_SIZE }),
            ).asImage(),
			isSampled = false,
			dataSource = DataSource.DISK,
		)
	}

	private suspend fun fetchMihonIcon(repository: MihonMangaRepository): FetchResult {
		val packageName = repository.source.packageName
		val pm = options.context.packageManager
		val icon = runInterruptible {
			runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
		} ?: throw NoSuchElementException("No icon for Mihon source $packageName")
		return ImageFetchResult(
			image = icon.nonAdaptive().toFaviconBitmap(
                maxOf(options.size.width.pxOrElse { FALLBACK_SIZE }, options.size.height.pxOrElse { FALLBACK_SIZE }),
            ).asImage(),
			isSampled = false,
			dataSource = DataSource.DISK,
		)
	}

	private suspend fun writeToCache(key: String, result: FetchResult): FetchResult = runCatchingCancellable {
		when (result) {
			is ImageFetchResult -> {
				if (result.dataSource == DataSource.NETWORK) {
					localStorageCache.set(key, result.image.toBitmap()).asFetchResult()
				} else {
					result
				}
			}

			is SourceFetchResult -> {
				if (result.dataSource == DataSource.NETWORK) {
					result.source.source().use {
						localStorageCache.set(key, it, result.mimeType?.toMimeTypeOrNull()).asFetchResult()
					}
				} else {
					result
				}
			}
		}
	}.onFailure {
		it.printStackTraceDebug()
	}.getOrDefault(result)

	private fun File.asFetchResult() = SourceFetchResult(
		source = ImageSource(toOkioPath(), FileSystem.SYSTEM),
		mimeType = MimeTypes.probeMimeType(this)?.toString(),
		dataSource = DataSource.DISK,
	)

	class Factory @Inject constructor(
		private val mangaRepositoryFactory: MangaRepository.Factory,
		@FaviconCache private val faviconCache: LocalStorageCache,
	) : Fetcher.Factory<CoilUri> {

		override fun create(
			data: CoilUri,
			options: Options,
			imageLoader: ImageLoader
		): Fetcher? = if (data.scheme == URI_SCHEME_FAVICON) {
			FaviconFetcher(data.toAndroidUri(), options, imageLoader, mangaRepositoryFactory, faviconCache)
		} else {
			null
		}
	}

	private companion object {

		const val FALLBACK_SIZE = 9999 // largest icon

		private fun throwNSEE(lastError: Exception?): Nothing {
			if (lastError != null) {
				throw lastError
			} else {
				throw NoSuchElementException("No favicons found")
			}
		}

		private fun Drawable.nonAdaptive() =
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && this is AdaptiveIconDrawable) {
				LayerDrawable(arrayOf(background, foreground))
			} else {
				this
			}

	}
}

/** Package icons may have no intrinsic size. Bound rasterization to the requested UI size. */
internal fun Drawable.toFaviconBitmap(requestedSize: Int): android.graphics.Bitmap {
    val size = requestedSize.coerceIn(1, 512)
    val width = intrinsicWidth.takeIf { it > 0 } ?: size
    val height = intrinsicHeight.takeIf { it > 0 } ?: size
    val scale = minOf(1f, size.toFloat() / maxOf(width, height))
    return drawableToBitmap(
        maxOf(1, (width * scale).toInt()), maxOf(1, (height * scale).toInt()),
        android.graphics.Bitmap.Config.ARGB_8888,
    )
}
