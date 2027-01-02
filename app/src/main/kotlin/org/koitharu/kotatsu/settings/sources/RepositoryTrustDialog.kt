package org.koitharu.kotatsu.settings.sources

import android.content.Context
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog

internal fun confirmRepositoryTrust(context: Context, url: String, onConfirm: () -> Unit) {
    buildAlertDialog(context) {
        setTitle(R.string.repository_link_trust_title)
        setMessage(context.getString(R.string.repository_link_trust_message, url))
        setNegativeButton(android.R.string.cancel, null)
        setPositiveButton(R.string.add) { _, _ -> onConfirm() }
    }.show()
}
