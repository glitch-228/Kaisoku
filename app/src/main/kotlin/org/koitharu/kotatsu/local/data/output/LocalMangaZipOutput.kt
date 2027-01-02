package org.koitharu.kotatsu.local.data.output

import androidx.annotation.WorkerThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.internal.closeQuietly
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isSameStoredEntryAs
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.core.util.ext.deleteAwait
import org.koitharu.kotatsu.core.util.ext.readText
import org.koitharu.kotatsu.core.zip.ZipOutput
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

class LocalMangaZipOutput(
	rootFile: File,
	manga: Manga,
) : LocalMangaOutput(rootFile) {

    init {
        if (rootFile.exists() && org.koitharu.kotatsu.core.archive.ArchiveRepository.inspectEntries(rootFile).any { it.isEncrypted }) {
            throw IOException("Protected archives are read-only; export a separate encrypted copy")
        }
    }

	private var output = ZipOutput(File(rootFile.path + ".tmp"))
	private val index = MangaIndex(null)
	private val mutex = Mutex()
	private val pendingChapters = HashMap<Long, IndexedValue<MangaChapter>>()
	private var completedChapters = 0
	private var isFinished = false
	private var failed = false
	private var merged = false
	private val prefixes = HashMap<Long, String>()
	private val completedPrefixes = HashSet<String>()
	private val prefixState by lazy { PrefixState(snapshot?.index?.chapterEntryPatterns().orEmpty(), snapshot?.names.orEmpty()) }
	private val snapshot by lazy {
		if (!rootFile.exists()) null else ZipFile(rootFile).use { zip ->
			val entry = zip.getEntry(ENTRY_NAME_INDEX) ?: throw IOException("Archive does not contain $ENTRY_NAME_INDEX")
			val raw = zip.readText(entry)
			val oldIndex = MangaIndex(raw)
			val oldManga = oldIndex.getMangaInfo() ?: throw IOException("No chapters found in index")
			if (!oldManga.isSameStoredEntryAs(manga)) throw IOException("Downloaded archive belongs to another title")
			ArchiveSnapshot(oldIndex, raw, zip.entries().asSequence().map { it.name }.toSet(), rootFile.length(), rootFile.lastModified())
		}
	}

	init {
		if (!manga.isLocal) {
			index.setMangaInfo(manga)
		}
	}

	override suspend fun mergeWithExisting() = mutex.withLock {
		runInterruptible(Dispatchers.IO) { prepareMerge() }
	}

	override suspend fun addCover(file: File, type: MimeType?) = mutex.withLock {
		val name = buildString {
			append(FILENAME_PATTERN.format(java.util.Locale.ROOT, 0, 0, 0))
			MimeTypes.getExtension(type)?.let { ext ->
				append('.')
				append(ext)
			}
		}
		runInterruptible(Dispatchers.IO) {
			output.put(name, file)
		}
		index.setCoverEntry(name)
	}

	override suspend fun addPage(chapter: IndexedValue<MangaChapter>, file: File, pageNumber: Int, type: MimeType?) =
		mutex.withLock {
			check(!merged && !isFinished && !failed) { "Archive output is no longer writable" }
			require(pageNumber in 0..9999) { "Page number exceeds the archive filename format" }
			val prefix = prefixFor(chapter)
			val name = buildString {
				append(prefix)
				append(pageNumber.toString().padStart(4, '0'))
				MimeTypes.getExtension(type)?.let { append('.'); append(it) }
			}
			try {
				runInterruptible(Dispatchers.IO) {
					if (!output.put(name, file)) throw IOException("Duplicate archive page: $name")
				}
			} catch (error: Throwable) {
				failed = true
				throw error
			}
			pendingChapters[chapter.value.id] = chapter
		}

	override suspend fun flushChapter(chapter: MangaChapter): Boolean {
		mutex.withLock {
			pendingChapters.remove(chapter.id)?.let {
				val prefix = prefixes.getValue(chapter.id)
				index.addChapter(it, null, prefix + "\\d{4}")
				completedPrefixes.add(prefix)
				completedChapters++
			}
		}
		return false
	}

	override suspend fun finish() = mutex.withLock {
		finishImpl()
	}

	override suspend fun cleanup() = mutex.withLock {
		if (isFinished || completedChapters == 0 || failed) {
			output.close()
			output.file.deleteAwait()
			return@withLock
		}
		finishImpl()
	}

	private suspend fun finishImpl() {
		check(!failed) { "Archive output failed; original archive was preserved" }
		isFinished = true
		try {
			runInterruptible(Dispatchers.IO) {
				prepareMerge()
				output.use {
					it.put(ENTRY_NAME_INDEX, index.toString())
					it.finish()
				}
				verifyOriginal()
				ArchiveReplacement.replace(output.file, rootFile)
			}
		} catch (error: Throwable) {
			failed = true
			output.close()
			output.file.delete()
			throw error
		}
	}

	override fun close() { output.close() }

	private fun prefixFor(chapter: IndexedValue<MangaChapter>): String = prefixes.getOrPut(chapter.value.id) {
		prefixState.assign(chapter)
	}

	/** One scan of the existing directory; normal reservation and page membership are constant time. */
	private class PrefixState(private val patterns: Map<Long, String>, names: Set<String>) {
		private val reserved = HashSet<String>()
		private val owners = HashMap<String, Long>()
		private val ambiguous = HashSet<String>()
		private val nonstandard = HashSet<Long>()
		init {
			for ((id, pattern) in patterns) {
				val prefix = pattern.removeSuffix("\\d{4}")
				if (prefix != pattern && prefix.isNotEmpty() && prefix.all { it in '0'..'9' || it == '-' || it == '_' }) {
					reserved.add(prefix)
					if (owners.put(prefix, id) != null) ambiguous.add(prefix)
				} else nonstandard.add(id)
			}
			for (name in names) pagePrefix(name)?.let(reserved::add)
		}
		fun assign(chapter: IndexedValue<MangaChapter>): String {
			if (nonstandard.isNotEmpty()) throw IOException("This archive chapter layout cannot be safely overwritten")
			patterns[chapter.value.id]?.let { pattern ->
				val prefix = pattern.removeSuffix("\\d{4}")
				if (owners[prefix] != chapter.value.id || prefix in ambiguous) {
					throw IOException("This archive chapter layout cannot be safely overwritten")
				}
				return prefix
			}
			val base = "%08d_%04d".format(java.util.Locale.ROOT, chapter.value.branch.hashCode(), chapter.index + 1)
			var candidate = base
			var suffix = 0
			while (candidate in reserved) {
				candidate = "${base}_${chapter.value.id}_${suffix++}_"
				if (suffix > 10000) throw IOException("Cannot allocate an unused chapter path")
			}
			reserved.add(candidate)
			return candidate
		}
	}

	@WorkerThread
	private fun prepareMerge() {
		if (merged) return
		check(!failed) { "Archive merge already failed" }
		try {
			// A skipped/cancelled chapter may have written pages, but must never hide its old complete pages.
			if (pendingChapters.isNotEmpty()) removeIncompleteWrites()
			verifyOriginal()
			snapshot?.let { old ->
				ZipFile(rootFile).use { zip ->
					for (entry in zip.entries()) {
						if (entry.name != ENTRY_NAME_INDEX && pagePrefix(entry.name) !in completedPrefixes) output.copyEntryFrom(zip, entry)
					}
				}
				index.copyMissingChaptersFrom(old.index)
			}
			merged = true
		} catch (error: Throwable) {
			failed = true
			throw error
		}
	}

	private fun removeIncompleteWrites() {
		val incomplete = pendingChapters.keys.mapTo(HashSet()) { prefixes.getValue(it) }
		output.finish()
		output.close()
		val previous = output
		val clean = ZipOutput(File.createTempFile(rootFile.name + ".complete-", ".tmp", rootFile.parentFile))
		try {
			ZipFile(previous.file).use { zip ->
				for (entry in zip.entries()) {
					if (pagePrefix(entry.name) !in incomplete) clean.copyEntryFrom(zip, entry)
				}
			}
			output = clean
			previous.file.delete()
			pendingChapters.clear()
		} catch (error: Throwable) {
			clean.close()
			clean.file.delete()
			throw error
		}
	}

	private fun verifyOriginal() {
		val old = snapshot ?: run {
			if (rootFile.exists()) throw IOException("Archive destination appeared during download; existing file was preserved")
			return
		}
		if (!rootFile.isFile || rootFile.length() != old.length || rootFile.lastModified() != old.modified) {
			throw IOException("Archive changed during download; original was preserved")
		}
		ZipFile(rootFile).use { zip ->
			val entry = zip.getEntry(ENTRY_NAME_INDEX) ?: throw IOException("Archive index changed during download")
			if (zip.readText(entry) != old.rawIndex) throw IOException("Archive index changed during download")
		}
	}

	private data class ArchiveSnapshot(val index: MangaIndex, val rawIndex: String, val names: Set<String>, val length: Long, val modified: Long)

	companion object {

		private const val FILENAME_PATTERN = "%08d_%04d%04d"

		private fun pagePrefix(name: String): String? {
			val stem = name.substringBeforeLast('.', name)
			if (stem.length <= 4 || !stem.takeLast(4).all(Char::isDigit)) return null
			val prefix = stem.dropLast(4)
			return prefix.takeIf { it.all { char -> char.isDigit() || char == '-' || char == '_' } }
		}

		suspend fun filterChapters(file: File, manga: Manga, idsToRemove: Set<Long>) =
			runInterruptible(Dispatchers.IO) {
				val subject = LocalMangaZipOutput(file, manga)
				try {
					ZipFile(subject.rootFile).use { zip ->
						val indexEntry = zip.getEntry(ENTRY_NAME_INDEX)
							?: throw IOException("Archive does not contain $ENTRY_NAME_INDEX")
						val index = MangaIndex(zip.readText(indexEntry))
						idsToRemove.forEach { id -> index.removeChapter(id) }
						val chapters = index.getMangaInfo()?.chapters
							?: throw IOException("No chapters found in index")
						val patterns = chapters.map {
							index.getChapterNamesPattern(it)
						}
						val coverEntryName = index.getCoverEntry()
						for (entry in zip.entries()) {
							when {
								entry.name == ENTRY_NAME_INDEX -> {
									subject.output.put(ENTRY_NAME_INDEX, index.toString())
								}

								entry.isDirectory -> {
									subject.output.addDirectory(entry.name)
								}

								entry.name == coverEntryName -> {
									subject.output.copyEntryFrom(zip, entry)
								}

								else -> {
									val name = entry.name.substringBefore('.')
									if (patterns.any { it.matches(name) }) {
										subject.output.copyEntryFrom(zip, entry)
									}
								}
							}
						}
						subject.output.finish()
						subject.output.close()
					}
					ArchiveReplacement.replace(subject.output.file, subject.rootFile)
				} catch (e: Throwable) {
					subject.closeQuietly()
					try {
						subject.output.file.delete()
					} catch (e2: Throwable) {
						e.addSuppressed(e2)
					}
					throw e
				}
			}
	}
}
