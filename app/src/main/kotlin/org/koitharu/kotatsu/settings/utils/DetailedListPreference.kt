package org.koitharu.kotatsu.settings.utils

import android.content.Context
import android.util.AttributeSet
import androidx.preference.ListPreference

/** Keep explanatory text on the settings row so the native choice dialog remains scrollable. */
class DetailedListPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ListPreference(context, attrs) {
    init {
        val description = summary
        summaryProvider = SummaryProvider<DetailedListPreference> { preference ->
            listOfNotNull(preference.entry, description).joinToString("\n")
        }
    }
}
