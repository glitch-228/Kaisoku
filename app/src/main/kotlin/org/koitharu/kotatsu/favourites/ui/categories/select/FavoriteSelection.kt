package org.koitharu.kotatsu.favourites.ui.categories.select

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.observeEvent

/** Both presentations share the same confirmation/migration handlers and membership VM. */
internal fun FavoriteDialogViewModel.bindSelectionEvents(
    owner: LifecycleOwner,
    context: Context,
    router: AppRouter,
    close: () -> Unit,
) {
    onError.observeEvent(owner) {
        Toast.makeText(context, it.getDisplayMessage(context.resources), Toast.LENGTH_SHORT).show()
    }
    onMigrated.observeEvent(owner) { router.openDetails(it); close() }
    onDuplicate.observeEvent(owner) { (duplicate, categoryId) ->
        MaterialAlertDialogBuilder(context)
            .setIcon(R.drawable.ic_manga_source).setTitle(R.string.duplicate_manga)
            .setMessage(context.getString(R.string.duplicate_manga_summary,
                duplicate.title, duplicate.source.getTitle(context)))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> setChecked(categoryId, true, force = true) }
            .setNeutralButton(R.string.migrate) { _, _ -> migrate(duplicate) }.show()
    }
}
