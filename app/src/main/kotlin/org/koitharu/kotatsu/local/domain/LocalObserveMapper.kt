package org.koitharu.kotatsu.local.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.parsers.model.Manga

abstract class LocalObserveMapper<E : Any, R : Any>(
	private val localMangaIndex: LocalMangaIndex,
) {

	protected fun Flow<Collection<E>>.mapToLocal() = onStart {
		localMangaIndex.updateIfRequired()
    }.map { rows ->
        // Both library queries already require a matching local_index row. That index also
        // stores the display metadata. Opening every archive here makes filtering O(files).
        rows.map { row -> toResult(row, toManga(row)) }
    }

	protected abstract fun toManga(e: E): Manga

	protected abstract fun toResult(e: E, manga: Manga): R
}
