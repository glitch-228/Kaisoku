package org.koitharu.kotatsu.core.db

import android.database.DatabaseUtils
import org.koitharu.kotatsu.core.model.MangaSourceRegistry
import org.koitharu.kotatsu.core.parser.hasChapterText

/** Filter before ordering/limits. Never open local books during a library query. */
internal fun novelCondition(): String {
    val names = MangaSourceRegistry.entries.asSequence().filter { it.hasChapterText() }
        .map { DatabaseUtils.sqlEscapeString(it.name) }.joinToString(",")
    val installed = if (names.isEmpty()) "" else " OR manga.source IN ($names)"
    return "(manga.source LIKE 'lnreader:%' OR manga.source LIKE 'native-novel:%'$installed" +
        " OR (manga.source = 'LOCAL' AND (manga.url LIKE '%.epub' OR manga.url LIKE '%.txt'" +
        " OR manga.url LIKE '%.fb2' OR manga.url LIKE '%.html')))"
}
