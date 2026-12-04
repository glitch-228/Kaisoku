package org.koitharu.kotatsu.backups.data

import androidx.room.withTransaction
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.backups.data.model.SourceBackup

/** Decode and validate the entire section before replacing any existing selection. Missing sections never call this. */
internal suspend fun restoreSourceSelection(database: MangaDatabase, sources: Sequence<SourceBackup>, replace: Boolean) {
    val values = sources.take(10_001).toList()
    require(values.size <= 10_000 && values.map { it.source }.toSet().size == values.size &&
        values.all { it.source.isNotBlank() && it.source.length <= 512 && it.nsfwOverride in listOf(null, 0, 1) }) { "Invalid source selection backup" }
    database.withTransaction {
        val dao = database.getSourcesDao()
        if (replace) dao.disableAllSources()
        for (source in values) dao.upsert(source.toEntity())
    }
}
