package org.koitharu.kotatsu.local.data.input

import androidx.core.net.toUri
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.*
import org.koitharu.kotatsu.parsers.util.longHashCode
import java.io.File

internal class LocalPdfParser(private val file: File) {
    fun getManga(withDetails: Boolean): LocalManga {
        val url = file.toUri().toString()
        val ranges = if (withDetails) PdfPages.chapters(file).ifEmpty { listOf(file.nameWithoutExtension to (0 until PdfPages.count(file))) } else emptyList()
        val chapters = if (withDetails) ranges.mapIndexed { index, (title, range) ->
            val chapterUrl = PdfPages.chapterUrl(file, range)
            MangaChapter(chapterUrl.longHashCode(), title, index + 1f, 0, chapterUrl, null, 0L, null, LocalMangaSource)
        } else null
        return LocalManga(Manga(
            id = file.absolutePath.longHashCode(), title = file.nameWithoutExtension.replace('_', ' '),
            url = url, publicUrl = url, source = LocalMangaSource, chapters = chapters,
            coverUrl = file.toUri().buildUpon().scheme("file+pdf").fragment("0").build().toString(),
            largeCoverUrl = null, description = null, altTitles = emptySet(), authors = emptySet(),
            tags = emptySet(), rating = -1f, contentRating = null, state = null,
        ), file)
    }

    fun getPages(chapter: MangaChapter): List<MangaPage> {
        val total = PdfPages.count(file)
        val range = PdfPages.chapterPages(chapter.url) ?: (0 until total)
        require(range.first >= 0 && range.last < total)
        return range.map { index ->
            val url = file.toUri().buildUpon().scheme("file+pdf").fragment(index.toString()).build().toString()
            MangaPage(url.longHashCode(), url, null, LocalMangaSource)
        }
    }
}
