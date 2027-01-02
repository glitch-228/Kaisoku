package org.koitharu.kotatsu.core.nav

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter.Companion.KEY_ID
import org.koitharu.kotatsu.core.nav.AppRouter.Companion.KEY_MANGA
import org.koitharu.kotatsu.core.util.ext.getParcelableCompat
import org.koitharu.kotatsu.core.util.ext.getParcelableExtraCompat
import org.koitharu.kotatsu.parsers.model.Manga

class MangaIntent private constructor(
	@JvmField val manga: Manga?,
	@JvmField val id: Long,
	@JvmField val uri: Uri?,
) {

	constructor(intent: Intent?) : this(
		manga = intent?.getParcelableExtraCompat<ParcelableManga>(KEY_MANGA)?.manga,
		id = intent?.getLongExtra(KEY_ID, ID_NONE) ?: ID_NONE,
		uri = intent?.data,
	)

	constructor(savedStateHandle: SavedStateHandle) : this(
		manga = savedStateHandle.get<ParcelableManga>(KEY_MANGA)?.manga,
		id = savedStateHandle[KEY_ID] ?: ID_NONE,
		uri = savedStateHandle[AppRouter.KEY_DATA],
	)

	constructor(args: Bundle?) : this(
		manga = args?.getParcelableCompat<ParcelableManga>(KEY_MANGA)?.manga,
		id = args?.getLong(KEY_ID, ID_NONE) ?: ID_NONE,
		uri = null,
	)

	val mangaId: Long
		// Website identifiers belong to their source, not to the app database.
		get() = if (id != ID_NONE) id else manga?.id ?: uri?.appMangaId() ?: ID_NONE

	companion object {

		const val ID_NONE = 0L

		fun of(manga: Manga) = MangaIntent(manga, manga.id, null)
	}
}

/** Current short links and historical app-local /manga/<id> links remain database references. */
internal fun Uri.appMangaId(): Long? {
    val appScheme = scheme == "kaisoku" || scheme == "kotatsu"
    val appWebsite = (scheme == "https" || scheme == "http") && (host == "kotatsu.app" || host == "kaisoku.app")
    if (!appScheme && !appWebsite) return null
    if (appScheme && host != null && host !in setOf("manga", "kotatsu.app", "kaisoku.app")) return null
    val route = if (appScheme && !isHierarchical) Uri.parse("$scheme:/$encodedSchemeSpecificPart") else this
    val parts = if (appScheme && host == "manga") listOf("manga") + route.pathSegments else route.pathSegments
    if (parts.firstOrNull() != "manga") return null
    return when (parts.size) {
        1 -> route.getQueryParameter("id")?.toLongOrNull()
        2 -> parts[1].toLongOrNull()
        else -> null
    }
}
