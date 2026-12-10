package org.koitharu.kotatsu.alternatives.ui

import android.os.Bundle
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject

/** Read-only launch admission, shared across recreation without putting a bulk library in saved state. */
@ActivityRetainedScoped
class SourceReplacementInput @Inject constructor() {

    private var resolved: List<Manga>? = null
    var missingCount: Int = 0
        private set

    val titles: List<Manga>
        get() = checkNotNull(resolved).also { check(it.isNotEmpty()) }

    suspend fun load(extras: Bundle?, findByIds: suspend (LongArray) -> List<Manga>): Boolean {
        resolved?.let { return it.isNotEmpty() }
        val supplied = suppliedTitles(extras)
        if (supplied.isNotEmpty()) {
            resolved = supplied
            return true
        }
        @Suppress("DEPRECATION")
        val ids = ((extras?.get(AppRouter.KEY_MANGA_IDS) as? LongArray) ?: longArrayOf()).distinct()
        val loaded = if (ids.isEmpty()) emptyList() else withContext(Dispatchers.IO) {
            val found = findByIds(ids.toLongArray()).associateBy(Manga::id)
            ids.mapNotNull(found::get)
        }
        // withContext checks cancellation before publishing the result to the Activity's scope.
        missingCount = ids.size - loaded.size
        resolved = loaded
        return loaded.isNotEmpty()
    }

    @Suppress("DEPRECATION")
    private fun suppliedTitles(extras: Bundle?): List<Manga> {
        val list = (extras?.get(AppRouter.KEY_MANGA_LIST) as? List<*>)
            ?.filterIsInstance<ParcelableManga>()
            ?.map(ParcelableManga::manga)
            ?.distinctBy(Manga::id)
            .orEmpty()
        if (list.isNotEmpty()) return list
        return (extras?.get(AppRouter.KEY_MANGA) as? ParcelableManga)?.let { listOf(it.manga) }.orEmpty()
    }
}
