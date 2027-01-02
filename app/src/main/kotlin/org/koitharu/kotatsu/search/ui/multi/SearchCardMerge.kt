package org.koitharu.kotatsu.search.ui.multi

import org.koitharu.kotatsu.list.ui.model.MangaListModel

/** A late direct search must not replace a card already resolved from a pasted or enriched link. */
internal fun mergeSearchCards(existing: List<MangaListModel>, incoming: List<MangaListModel>): List<MangaListModel> {
    val ids = HashSet<Pair<String, Long>>()
    val urls = HashSet<Pair<String, String>>()
    return (existing + incoming).filter { card ->
        val manga = card.manga
        val source = manga.source.name
        val id = source to manga.id
        val url = manga.url.takeIf(String::isNotBlank)?.let { source to it }
        if (id in ids || url != null && url in urls) false else {
            ids.add(id)
            url?.let(urls::add)
            true
        }
    }
}
