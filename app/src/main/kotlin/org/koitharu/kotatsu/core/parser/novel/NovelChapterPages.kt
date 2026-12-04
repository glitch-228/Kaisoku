package org.koitharu.kotatsu.core.parser.novel

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Retain only two fetched pages at a time; a failed refresh never publishes a partial TOC. */
internal suspend fun <T> appendNovelChapterPages(
    chapters: MutableList<T>,
    totalPages: Int,
    fetch: suspend (Int) -> List<T>,
) {
    require(totalPages in 1..100) { "Too many chapter-list pages" }
    require(chapters.size <= MAX_NOVEL_CHAPTERS) { "Too many chapters" }
    for (batch in (2..totalPages).chunked(2)) {
        currentCoroutineContext().ensureActive()
        val pages = coroutineScope { batch.map { page -> async { fetch(page) } }.awaitAll() }
        for (page in pages) {
            require(page.size <= MAX_NOVEL_CHAPTERS - chapters.size) { "Too many chapters" }
            chapters.addAll(page)
        }
    }
}

internal const val MAX_NOVEL_CHAPTERS = 20_000
