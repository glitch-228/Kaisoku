package org.koitharu.kotatsu.local.data.input

import android.net.Uri
import androidx.core.net.toFile
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import org.koitharu.kotatsu.core.archive.openMangaZip
import okio.buffer
import org.koitharu.kotatsu.local.data.NovelChapterArchive
import org.jetbrains.annotations.Blocking
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.isSameEntryAs
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.util.AlphanumComparator
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.URI_SCHEME_ZIP
import org.koitharu.kotatsu.core.util.ext.isDirectory
import org.koitharu.kotatsu.core.util.ext.isFileUri
import org.koitharu.kotatsu.core.util.ext.isImage
import org.koitharu.kotatsu.core.util.ext.isRegularFile
import org.koitharu.kotatsu.core.util.ext.isZipUri
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toFileNameSafe
import org.koitharu.kotatsu.core.util.ext.toListSorted
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.hasPdfExtension
import org.koitharu.kotatsu.local.data.hasZipExtension
import org.koitharu.kotatsu.local.data.isZipArchive
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput.Companion.ENTRY_NAME_INDEX
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.parsers.util.toTitleCase
import java.io.File
import org.koitharu.kotatsu.core.archive.ArchiveAccess
import org.koitharu.kotatsu.core.archive.ArchiveAccessException
import org.koitharu.kotatsu.core.archive.ArchiveFileSystem
import org.koitharu.kotatsu.local.data.book.LocalEpubParser
import org.koitharu.kotatsu.local.data.hasEpubExtension

/**
 * Manga root {dir or zip file}
 * |--- index.json (optional)
 * |--- Page 1.png
 * |--- Page 2.png
 * |---Chapter 1/(dir or zip, optional)
 * |------Page 1.1.png
 * :
 * L--- Page x.png
 */
class LocalMangaParser(private val uri: Uri) : org.koitharu.kotatsu.core.parser.ChapterTextRepository {

    constructor(file: File) : this(file.toUri())

    private val rootFile: File = File(uri.schemeSpecificPart)

    suspend fun getManga(withDetails: Boolean): LocalManga = runInterruptible(Dispatchers.IO) {
        if (hasPdfExtension(rootFile.name)) return@runInterruptible LocalPdfParser(rootFile).getManga(withDetails)
        if (hasEpubExtension(rootFile.name)) return@runInterruptible LocalEpubParser(rootFile).getManga(withDetails)
        val protected = rootFile.isZipArchive && ArchiveAccess.repository.isSensitive(rootFile)
        if (protected && withDetails && !ArchiveAccess.sessions.isUnlocked(rootFile)) throw ArchiveAccessException.Locked()
        (uri.resolveFsAndPath()).use { (fileSystem, rootPath) ->
            val index = if (protected && !ArchiveAccess.sessions.isUnlocked(rootFile)) null
                else if (rootFile.isDirectory) MangaIndex.read(File(rootFile, ENTRY_NAME_INDEX))
                else MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
            val mangaInfo = index?.getMangaInfo()?.let { info ->
                info.copy(chapters = info.chapters?.let { chapters ->
                    org.koitharu.kotatsu.core.parser.lnreader.normalizeNovelChapterOrder(info.source.name, chapters) { it.title }
                })
            }
            if (mangaInfo != null) {
                val knownChapters = mangaInfo.chapters.orEmpty()
                val importedChapters = if (withDetails && mangaInfo.isLocal && rootFile.isDirectory) {
                    val discovered = discoverChapters(fileSystem, rootPath)
                    val available = discovered.mapTo(HashSet()) { it.url.toUri().fragment.orEmpty().ifEmpty { "." } }
                    val paths = knownChapters.mapTo(HashSet()) { it.url.toUri().fragment.orEmpty().ifEmpty { "." } }
                    val ids = knownChapters.mapTo(HashSet()) { it.id }
                    val additional = discovered.filter {
                        it.url.toUri().fragment.orEmpty().ifEmpty { "." } !in paths
                    }.map { chapter ->
                        var key = "imported:${chapter.url}"
                        while (!ids.add(key.longHashCode())) key += ":new"
                        chapter.copy(id = key.longHashCode())
                    }
                    knownChapters.filter { it.url.toUri().fragment.orEmpty().ifEmpty { "." } in available } + additional
                } else knownChapters
                val coverEntry: Path? = index.getCoverEntry()?.let { rootPath / it }?.takeIf {
                    fileSystem.exists(it)
                }
                mangaInfo.copy(
                    id = if (protected) rootFile.absolutePath.longHashCode() else mangaInfo.id,
                    source = LocalMangaSource,
                    url = rootFile.toUri().toString(),
                    coverUrl = coverEntry?.let {
                        uri.child(it, resolve = true).toString()
                    } ?: fileSystem.findFirstImageUri(rootPath)?.toString(),
                    largeCoverUrl = null,
                    chapters = if (withDetails) {
                        importedChapters.mapNotNull { c ->
                            val path = index.getChapterFileName(c.id)?.toPath()
                                ?: if (mangaInfo.isLocal) c.url.toUri().fragment.orEmpty().toPath() else null
                            if (path != null && !fileSystem.exists(rootPath / path)) {
                                null
                            } else {
                                c.copy(
                                    url = path?.let {
                                        uri.child(it, resolve = false).toString()
                                    } ?: uri.toString(),
                                    source = LocalMangaSource,
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
            } else {
                val title = rootFile.name.fileNameToTitle()
                Manga(
                    id = rootFile.absolutePath.longHashCode(),
                    title = title,
                    url = rootFile.toUri().toString(),
                    publicUrl = rootFile.toUri().toString(),
                    source = LocalMangaSource,
                    coverUrl = fileSystem.findFirstImageUri(rootPath)?.toString(),
                    chapters = if (withDetails) {
                        discoverChapters(fileSystem, rootPath)
                    } else {
                        null
                    },
                    altTitles = emptySet(),
                    rating = -1f,
                    contentRating = null,
                    tags = emptySet(),
                    state = null,
                    authors = emptySet(),
                    largeCoverUrl = null,
                    description = null,
                )
            }.let { LocalManga(it, rootFile) }
        }
    }

    private fun discoverChapters(fileSystem: FileSystem, rootPath: Path): List<MangaChapter> {
        val chapters = fileSystem.listRecursively(rootPath)
            .mapNotNullTo(HashSet()) { path ->
                when {
                    !fileSystem.isRegularFile(path) -> null
                    path.isImage() -> path.parent
                    hasZipExtension(path.name) || hasPdfExtension(path.name) -> path
                    else -> null
                }
            }.sortedWith(compareBy(AlphanumComparator()) { x -> x.toString() })
        return chapters.mapIndexed { i, p ->
            val s = if (p.root == rootPath.root) {
                p.relativeTo(rootPath).toString()
            } else {
                p
            }.toString().removePrefix(Path.DIRECTORY_SEPARATOR)
            MangaChapter(
                id = "$i$s".longHashCode(),
                title = p.userFriendlyName(),
                number = 0f,
                volume = 0,
                source = LocalMangaSource,
                uploadDate = 0L,
                url = uri.child(p.relativeTo(rootPath), resolve = false).toString(),
                scanlator = null,
                branch = null,
            )
        }
    }

    suspend fun getMangaInfo(): Manga? = runInterruptible(Dispatchers.IO) {
        if (hasEpubExtension(rootFile.name) || hasPdfExtension(rootFile.name)) return@runInterruptible null
        if (rootFile.isZipArchive && ArchiveAccess.repository.isSensitive(rootFile)) return@runInterruptible null
        uri.resolveFsAndPath().use { (fileSystem, rootPath) ->
            val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
            index?.getMangaInfo()
        }
    }

    suspend fun isNovel(): Boolean {
        // PDFs are rendered as pages. A regular PDF has no directory of HTML chapters to scan.
        if (hasPdfExtension(rootFile.name)) return false
        if (hasEpubExtension(rootFile.name)) return true
        if (getMangaInfo()?.source?.name?.startsWith("lnreader:") == true) return true
        // Downloaded text stays readable after its optional extension is disabled or removed.
        // Probe names only; do not decompress all pages or contact the original source.
        return runInterruptible(Dispatchers.IO) {
            uri.resolveFsAndPath().use { (fileSystem, rootPath) ->
                var archives = 0
                fileSystem.listRecursively(rootPath).take(256).any { path ->
                    if (!fileSystem.isRegularFile(path)) return@any false
                    if (path.isChapterHtml()) return@any true
                    if (!hasZipExtension(path.name) || archives++ >= 4) return@any false
                    // MULTIPLE_CBZ stores one nested archive per chapter. Inspect only a bounded
                    // number of directory entries, never chapter contents or image allocations.
                    runCatchingCancellable {
                        fileSystem.openMangaZip(path).use { zip ->
                            zip.listRecursively(Path.DIRECTORY_SEPARATOR.toPath()).take(256)
                                .any { it.isChapterHtml() && zip.isRegularFile(it) }
                        }
                    }.getOrDefault(false)
                }
            }
        }
    }

    override suspend fun getChapterHtml(chapter: MangaChapter): String = runInterruptible(Dispatchers.IO) {
        if (hasEpubExtension(rootFile.name)) return@runInterruptible LocalEpubParser(rootFile).readChapter(chapter)
        val chapterUri = chapter.url.toUri().resolve()
        chapterUri.resolveFsAndPath().use { (fileSystem, rootPath) ->
            val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
            val pattern = index?.getChapterNamesPattern(chapter)
            val entries = fileSystem.listRecursively(rootPath).filter { path ->
                fileSystem.isRegularFile(path) && if (pattern == null) path.parent == rootPath
                else path.name.substringBefore('.').matches(pattern)
            }.toListSorted(compareBy(AlphanumComparator()) { it.toString() })
            val html = entries.singleOrNull { it.name.endsWith(".html") || it.name.endsWith(".htm") }
                ?: throw java.io.IOException("Downloaded chapter text is missing: ${chapter.title}")
            val text = fileSystem.source(html).buffer().use { it.readUtf8() }
            NovelChapterArchive.resolve(text, entries.filter { it.isImage() }.map {
                chapterUri.child(it, resolve = true).toString()
            })
        }
    }

    suspend fun getPages(chapter: MangaChapter): List<MangaPage> = runInterruptible(Dispatchers.IO) {
        if (hasPdfExtension(rootFile.name)) return@runInterruptible LocalPdfParser(rootFile).getPages(chapter)
        val chapterUri = chapter.url.toUri().resolve()
        val isWholeArchive = chapterUri.isFileUri() && chapterUri.toFile().isZipArchive
        chapterUri.resolveFsAndPath().use { (fileSystem, rootPath) ->
            val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
            val entries = fileSystem.listRecursively(rootPath)
                .filter { fileSystem.isRegularFile(it) }
            if (index != null && index.getMangaInfo()?.isLocal != true) {
                val pattern = index.getChapterNamesPattern(chapter)
                // index.json and ComicInfo.xml live next to the pages in an imported chapter
                entries.filter { x -> x.isImage() && x.name.substringBefore('.').matches(pattern) }
            } else {
                entries.filter { x -> x.isImage() && (isWholeArchive || x.parent == rootPath) }
            }.toListSorted(compareBy(AlphanumComparator()) { x -> x.toString() })
                .map { x ->
                    val entryUri = chapterUri.child(x, resolve = true).toString()
                    MangaPage(
                        id = entryUri.longHashCode(),
                        url = entryUri,
                        preview = null,
                        source = LocalMangaSource,
                    )
                }
        }
    }

    private fun Uri.child(path: Path, resolve: Boolean): Uri {
        val file = fileFromPath()
        val builder = buildUpon()
        val isZip = isZipUri() || file.isZipArchive
        if (isZip) {
            builder.scheme(URI_SCHEME_ZIP)
        }
        if (isZip || !resolve) {
            builder.fragment(path.toString().removePrefix(Path.DIRECTORY_SEPARATOR))
        } else {
            builder.appendEncodedPath(path.relativeTo(file.toOkioPath()).toString())
        }
        return builder.build()
    }

    private fun FileSystem.findFirstImageUri(
        rootPath: Path,
        recursive: Boolean = false
    ): Uri? = runCatchingCancellable {
        val list = list(rootPath)
        for (file in list.sortedWith(compareBy(AlphanumComparator()) { x -> x.name })) {
            if (isRegularFile(file)) {
                if (file.isImage()) {
                    return@runCatchingCancellable uri.child(file, resolve = true)
                }
                if (recursive && file.isZip()) {
                    openMangaZip(file).use { zipFs ->
                        zipFs.findFirstImageUri(Path.DIRECTORY_SEPARATOR.toPath())?.let { subUri ->
                            val subPath = subUri.path.orEmpty().removePrefix(uri.path.orEmpty())
                                .replace(REGEX_PARENT_PATH_PREFIX, "")
                            return@runCatchingCancellable uri.child(file, resolve = true)
                                .child(subPath.toPath(), resolve = false)
                        }
                    }
                }
            } else if (recursive && isDirectory(file)) {
                findFirstImageUri(file, true)?.let {
                    return@runCatchingCancellable it
                }
            }
        }
        if (recursive) {
            null
        } else {
            findFirstImageUri(rootPath, recursive = true)
        }
    }.onFailure { e ->
        e.printStackTraceDebug()
    }.getOrNull()

    private fun Path.userFriendlyName(): String = name.substringBeforeLast('.')
        .replace('_', ' ')
        .toTitleCase()

    private class FsAndPath(
        val fileSystem: FileSystem,
        val path: Path,
        private val isCloseable: Boolean,
    ) : AutoCloseable {

        override fun close() {
            if (isCloseable) {
                fileSystem.close()
            }
        }

        operator fun component1() = fileSystem

        operator fun component2() = path
    }

    companion object {

        private val REGEX_PARENT_PATH_PREFIX = Regex("^(/\\.\\.)+")

        @Blocking
        fun getOrNull(file: File): LocalMangaParser? = if ((file.isDirectory || file.isZipArchive || hasPdfExtension(file.name) || hasEpubExtension(file.name)) && file.canRead()) {
            LocalMangaParser(file)
        } else {
            null
        }

        suspend fun find(roots: Iterable<File>, manga: Manga): LocalMangaParser? = channelFlow {
            val fileName = manga.title.toFileNameSafe()
            for (root in roots) {
                launch {
                    val parser = getOrNull(File(root, fileName)) ?: getOrNull(File(root, "$fileName.cbz"))
                    val info = runCatchingCancellable { parser?.getMangaInfo() }.getOrNull()
                    if (info?.isSameEntryAs(manga) == true) {
                        send(parser)
                    }
                }
            }
        }.flowOn(Dispatchers.Default).firstOrNull()

        private fun Path.isImage(): Boolean = MimeTypes.getMimeTypeFromExtension(name)?.isImage == true

        private fun Path.isZip(): Boolean = hasZipExtension(name)

        private fun Path.isChapterHtml(): Boolean = name.endsWith(".html", true) || name.endsWith(".htm", true)

        private fun Uri.resolve(): Uri = if (isFileUri()) {
            val file = toFile()
            if (file.isZipArchive) {
                this
            } else if (file.isDirectory) {
                file.resolve(fragment.orEmpty()).toUri()
            } else {
                this
            }
        } else {
            this
        }

        private fun Uri.fileFromPath(): File = File(requireNotNull(path) { "Uri path is null: $this" })

        @Blocking
        private fun Uri.resolveFsAndPath(): FsAndPath {
            val resolved = resolve()
            return when {
                resolved.isZipUri() -> FsAndPath(
                    archiveFileSystem(File(resolved.path ?: resolved.schemeSpecificPart)),
                    resolved.fragment.orEmpty().toRootedPath(),
                    isCloseable = true,
                )

                isFileUri() -> {
                    val file = toFile()
                    if (file.isZipArchive) {
                        FsAndPath(
                            archiveFileSystem(file),
                            fragment.orEmpty().toRootedPath(),
                            isCloseable = true,
                        )
                    } else {
                        FsAndPath(FileSystem.SYSTEM, file.toOkioPath(), isCloseable = false)
                    }
                }

                else -> throw IllegalArgumentException("Unsupported uri $resolved")
            }
        }

        private fun archiveFileSystem(file: File): FileSystem = if (
            org.koitharu.kotatsu.core.archive.ArchiveRepository.inspectEntries(file).any { it.isEncrypted }
        ) ArchiveFileSystem(file, ArchiveAccess.repository) else FileSystem.SYSTEM.openMangaZip(file.toOkioPath())

        private fun String.toRootedPath(): Path = if (startsWith(Path.DIRECTORY_SEPARATOR)) {
            this
        } else {
            Path.DIRECTORY_SEPARATOR + this
        }.toPath()

        private fun String.fileNameToTitle() = substringBeforeLast('.')
            .replace('_', ' ')
            .replaceFirstChar { it.uppercase() }
    }
}
