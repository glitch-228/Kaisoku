package org.koitharu.kotatsu.stats.data

import androidx.room.ColumnInfo

data class RecapSession(
    @ColumnInfo(name = "manga_id") val mangaId: Long,
    val title: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    val duration: Long,
    val pages: Int,
)
