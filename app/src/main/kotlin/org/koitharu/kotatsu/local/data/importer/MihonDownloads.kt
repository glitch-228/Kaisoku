package org.koitharu.kotatsu.local.data.importer

import android.content.ContentResolver
import android.util.Xml
import androidx.documentfile.provider.DocumentFile
import org.jetbrains.annotations.Blocking
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.util.AlphanumComparator
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.hasImageExtension
import org.koitharu.kotatsu.local.data.hasZipExtension
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput.Companion.ENTRY_NAME_INDEX
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.parsers.util.toTitleCase
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.file.Files
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Mihon/Tachiyomi keep downloads as `downloads/<Source>/<Manga title>/<Chapter>/000.jpg`, or with
 * `<Chapter>.cbz` instead of the chapter directory. Every chapter also carries a `ComicInfo.xml`
 * describing both the chapter and the series.
 *
 * Nothing here changes how this app writes its own downloads: a picked folder is only treated as a
 * Mihon one when it actually looks like it, otherwise the plain "folder with images" import runs
 * unchanged.
 */
private const val COMIC_INFO_FILE = "ComicInfo.xml"

/** Mihon's unfinished downloads: `Chapter_tmp` directories and `Chapter.cbz_tmp` archives. */
private const val TMP_SUFFIX = "_tmp"

/** `Mihon/downloads/<source>/<manga>` — at most three levels above a marked title. */
private const val CONTAINER_DEPTH = 3

fun isImportJunk(name: String): Boolean =
	name == ".nomedia" || name.endsWith(TMP_SUFFIX) || name.endsWith(".tmp")

/**
 * The manga folders inside a picked Mihon source folder, downloads root or Mihon root. Empty when
 * the folder is itself a single title — the caller then imports it as one manga, exactly as before.
 *
 * A folder only counts as a title of its own when it is *marked*: it carries this app's own
 * `index.json`, or a chapter of it carries Mihon's `ComicInfo.xml`. Without that proof a nested
 * folder is just a volume or a chapter of the picked title, so nothing is split up.
 */
fun DocumentFile.findMangaDirs(contentResolver: ContentResolver): List<DocumentFile> {
	if (looksLikeMangaDir()) {
		return emptyList()
	}
	return collectMangaDirs(contentResolver, CONTAINER_DEPTH)
}

private fun DocumentFile.collectMangaDirs(
	contentResolver: ContentResolver,
	depth: Int,
): List<DocumentFile> {
	if (depth <= 0) {
		return emptyList()
	}
	val children = listFiles().filter { it.isDirectory && !isImportJunk(it.name.orEmpty()) }
	val result = ArrayList<DocumentFile>()
	for (child in children) {
		if (child.isMarkedMangaDir(contentResolver)) {
			result.add(child)
		} else {
			result.addAll(child.collectMangaDirs(contentResolver, depth - 1))
		}
	}
	return result.sortedWith(compareBy(AlphanumComparator()) { it.name.orEmpty() })
}

/** A downloaded title, in either format: this app writes an index, Mihon writes a ComicInfo. */
private fun DocumentFile.isMarkedMangaDir(contentResolver: ContentResolver): Boolean {
	val children = listFiles().filterNot { isImportJunk(it.name.orEmpty()) }
	if (children.any { it.isFile && it.name == ENTRY_NAME_INDEX }) {
		return true
	}
	if (children.any { it.isDirectory && it.listFiles().any { file -> file.name == COMIC_INFO_FILE } }) {
		return true
	}
	// An archived Mihon chapter keeps its ComicInfo inside the cbz; one archive is enough to tell
	val archive = children.firstOrNull { it.isFile && hasZipExtension(it.name.orEmpty()) } ?: return false
	return runCatching {
		contentResolver.openInputStream(archive.uri)?.use { input ->
			ZipInputStream(input.buffered()).use { zip ->
				generateSequence { zip.nextEntry }.any { it.name.substringAfterLast('/') == COMIC_INFO_FILE }
			}
		}
	}.getOrNull() == true
}

/** A manga folder holds chapters: archives, or directories of images. */
private fun DocumentFile.looksLikeMangaDir(): Boolean = listFiles().any { it.looksLikeChapter() }

private fun DocumentFile.looksLikeChapter(): Boolean {
	val name = name.orEmpty()
	if (isImportJunk(name)) {
		return false
	}
	return if (isDirectory) {
		listFiles().any { it.isFile && (hasImageExtension(it.name.orEmpty()) || it.name == COMIC_INFO_FILE) }
	} else {
		hasZipExtension(name)
	}
}

/**
 * Writes an `index.json` for a just-copied Mihon download so the title, author, tags, description
 * and the real chapter numbers/names survive the import instead of being guessed from file names.
 * Returns false when the folder carries no `ComicInfo.xml` at all, leaving the folder untouched for
 * the regular file-name based parsing.
 */
@Blocking
fun writeMihonIndex(dir: File, identityDir: File = dir): Boolean = runCatching {
	if (File(dir, ENTRY_NAME_INDEX).exists()) {
		// The folder came from this app (or a previous import) and already describes itself
		return@runCatching false
	}
	val index = MangaIndex(null)
	val chapterFiles = dir.listFiles()
		?.filterNot { isImportJunk(it.name) }
		?.filter { (it.isDirectory && it.hasPages()) || hasZipExtension(it.name) }
		?.sortedWith(compareBy(AlphanumComparator()) { it.name })
		.orEmpty()
	val metadata = chapterFiles.associateWith { it.readComicInfo() }
	val series = metadata.values.firstOrNull { it != null } ?: return@runCatching false
	index.setMangaInfo(
		Manga(
			id = identityDir.absolutePath.longHashCode(),
			title = series.series ?: dir.name,
			altTitles = series.altTitles.filterTo(LinkedHashSet()) { it != series.series },
			url = identityDir.toURI().toString(),
			publicUrl = "",
			rating = series.rating ?: -1f,
			contentRating = series.contentRating,
			coverUrl = series.coverUrl,
			largeCoverUrl = null,
			tags = series.genres.mapTo(LinkedHashSet()) { tag ->
				MangaTag(title = tag.toTitleCase(), key = tag.lowercase(), source = UnknownMangaSource)
			},
			state = series.state,
			authors = setOfNotNull(series.writer, series.penciller).flatMapTo(LinkedHashSet()) { value ->
				value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
			},
			description = series.summary,
			chapters = emptyList(),
			source = UnknownMangaSource,
		),
	)
	chapterFiles.forEachIndexed { i, file ->
		// A chapter downloaded by an older Tachiyomi has no ComicInfo; keep it, named after its
		// folder, instead of dropping it from the index and losing it entirely
		checkImportInterrupted()
		val info = metadata[file]
		index.addChapter(
			IndexedValue(
				i,
				MangaChapter(
					id = "${identityDir.name}/${file.name}".longHashCode(),
					title = info?.title ?: file.chapterNameFromFileName(),
					number = info?.number ?: (i + 1).toFloat(),
					volume = info?.volume ?: 0,
					url = file.name,
					scanlator = info?.translator,
					uploadDate = file.lastModified(),
					branch = null,
					source = UnknownMangaSource,
				),
			),
			filename = file.name,
		)
	}
	var copiedCover: File? = null
	val temporaryIndex = File.createTempFile(".import-index-", ".tmp", dir)
	try {
		for ((chapter, info) in metadata) {
			val cover = info?.frontCover ?: continue
			if (chapter.isDirectory) {
				val pages = chapter.listFiles().orEmpty().filter { it.isFile && hasImageExtension(it.name) }
					.sortedWith(compareBy(AlphanumComparator()) { it.name })
				pages.getOrNull(cover)?.let { index.setCoverEntry(chapter.name + "/" + it.name) } ?: continue
			} else {
				ZipFile(chapter).use { zip ->
					val pages = zip.entries().asSequence().filter { !it.isDirectory && hasImageExtension(it.name) }
						.sortedWith(compareBy(AlphanumComparator()) { it.name }).toList()
					val entry = pages.getOrNull(cover) ?: return@use
					if (entry.size !in 1..MAX_COVER_BYTES.toLong()) return@use
					val target = File.createTempFile(".import-cover-", "." + entry.name.substringAfterLast('.'), dir)
					try {
						zip.getInputStream(entry).use { input -> target.outputStream().use { output ->
							val bytes = ByteArray(16 * 1024)
							var total = 0L
							while (true) {
								checkImportInterrupted()
								val count = input.read(bytes)
								if (count < 0) break
								total += count
								require(total <= MAX_COVER_BYTES) { "Imported cover is too large" }
								output.write(bytes, 0, count)
							}
						} }
						copiedCover = target
						index.setCoverEntry(target.name)
					} catch (error: Throwable) { target.delete(); throw error }
				}
			}
			if (index.getCoverEntry() != null) break
		}
		checkImportInterrupted()
		temporaryIndex.writeText(index.toString())
		// No REPLACE_EXISTING: a concurrently supplied native index always wins.
		Files.move(temporaryIndex.toPath(), File(dir, ENTRY_NAME_INDEX).toPath())
		true
	} catch (error: Throwable) { copiedCover?.delete(); throw error }
	finally { temporaryIndex.delete() }
}.onFailure { e ->
	if (e is InterruptedIOException) throw e
	e.printStackTraceDebug()
}.getOrDefault(false)

/** Mihon names a chapter folder `<Scanlator>_<Chapter name>_<6 hex of the chapter url>`. */
private fun File.chapterNameFromFileName(): String = name.substringBeforeLast('.')
	.replace(REGEX_CHAPTER_HASH_SUFFIX, "")

private val REGEX_CHAPTER_HASH_SUFFIX = Regex("_[0-9a-f]{6}$")

private fun File.hasPages(): Boolean = listFiles()?.any { it.isFile && hasImageExtension(it.name) } == true

private fun File.readComicInfo(): ComicInfo? = runCatching {
	when {
		isDirectory -> File(this, COMIC_INFO_FILE).takeIf { it.isFile }?.inputStream()?.use { parseComicInfo(it) }

		hasZipExtension(name) -> ZipFile(this).use { zip ->
			zip.getEntry(COMIC_INFO_FILE)?.let { entry ->
				zip.getInputStream(entry).use { parseComicInfo(it) }
			}
		}

		else -> null
	}
}.getOrNull()

private class ComicInfo(
	val series: String?,
	val title: String?,
	val number: Float?,
	val summary: String?,
	val writer: String?,
	val penciller: String?,
	val translator: String?,
	val web: String?,
	val genres: Set<String>,
	val state: MangaState?,
	val altTitles: Set<String>,
	val rating: Float?,
	val contentRating: ContentRating?,
	val coverUrl: String?,
	val frontCover: Int?,
	val volume: Int?,
)

private fun parseComicInfo(input: InputStream): ComicInfo {
	val values = HashMap<String, String>()
	val alternatives = LinkedHashSet<String>()
	var frontCover: Int? = null
	var consumed = 0
	val parser = Xml.newPullParser()
	parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
	parser.setInput(ComicInfoInput(input), null)
	var tag: String? = null
	val text = StringBuilder()
	while (parser.next() != XmlPullParser.END_DOCUMENT) {
		checkImportInterrupted()
		require(++consumed <= 50_000 && parser.depth <= 32) { "ComicInfo is too complex" }
		when (parser.eventType) {
			XmlPullParser.START_TAG -> {
				// Mihon writes its own fields under a `ty:`/`mh:` prefix
				tag = parser.name.substringAfterLast(':')
				if (tag == "Page" && parser.getAttributeValue(null, "Type") == "FrontCover" && frontCover == null) {
					frontCover = parser.getAttributeValue(null, "Image")?.toIntOrNull()?.takeIf { it >= 0 }
				}
				text.setLength(0)
			}

			XmlPullParser.TEXT -> {
				require(text.length + parser.text.length <= 1_000_000) { "ComicInfo text is too large" }
				text.append(parser.text)
			}
			XmlPullParser.END_TAG -> {
				if (tag != null && parser.name.substringAfterLast(':') == tag) {
					text.toString().trim().takeIf { it.isNotEmpty() }?.let {
						if (tag == "AlternativeTitleMihon" && alternatives.size < 100 && it.length <= 16_384) alternatives.add(it)
						else values[tag] = it
					}
					tag = null
				}
			}
		}
	}
	return ComicInfo(
		altTitles = alternatives,
		rating = values["RatingMihon"]?.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..100f }?.div(100f)
			?: values["CommunityRating"]?.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..5f }?.div(5f),
		contentRating = when (values["AgeRating"]) {
			"Early Childhood", "Everyone", "Everyone 10+", "G", "Kids to Adults", "PG", "Teen" -> ContentRating.SAFE
			"M", "MA15+", "Mature 17+" -> ContentRating.SUGGESTIVE
			"Adults Only 18+", "R18+", "X18+" -> ContentRating.ADULT
			else -> null
		},
		coverUrl = values["CoverMihon"]?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }?.toString(),
		frontCover = frontCover,
		volume = values["VolumeMihon"]?.toIntOrNull()?.takeIf { it >= 0 }
			?: values["Volume"]?.toIntOrNull()?.takeIf { it >= 0 },
		series = values["Series"],
		title = values["Title"],
		number = values["Number"]?.toFloatOrNull()?.takeIf { it.isFinite() },
		summary = values["Summary"],
		writer = values["Writer"],
		penciller = values["Penciller"],
		translator = values["Translator"],
		web = values["Web"]?.substringBefore(' '),
		genres = listOfNotNull(values["Genre"], values["Tags"], values["Categories"])
			.flatMap { it.split(',') }
			.mapNotNullTo(LinkedHashSet()) { it.trim().takeIf(String::isNotEmpty) },
		state = when (values["PublishingStatusTachiyomi"]) {
			"Ongoing" -> MangaState.ONGOING
			"Completed", "Publishing finished" -> MangaState.FINISHED
			"Cancelled" -> MangaState.ABANDONED
			"On hiatus" -> MangaState.PAUSED
			"Licensed" -> MangaState.RESTRICTED
			else -> null
		},
	)
}

private const val MAX_COVER_BYTES = 16 * 1024 * 1024
private fun checkImportInterrupted() { if (Thread.currentThread().isInterrupted) throw InterruptedIOException() }

private class ComicInfoInput(input: InputStream) : java.io.FilterInputStream(input) {
    private var bytes = 0
    override fun read(): Int = `in`.read().also { if (it >= 0) count(1) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = `in`.read(buffer, offset, length).also {
        if (it > 0) count(it)
    }
    private fun count(amount: Int) {
        bytes += amount
        require(bytes <= 4 * 1024 * 1024) { "ComicInfo is too large" }
        checkImportInterrupted()
    }
}
