package org.koitharu.kotatsu.core.prefs

import android.content.Context
import androidx.annotation.StyleRes
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R

enum class InterfaceCorners(@StyleRes val overlay: Int) {
    DEFAULT(R.style.ThemeOverlay_Kaisoku_Corners_Default),
    SQUIRCLE(R.style.ThemeOverlay_Kaisoku_Corners_Squircle),
    SQUARE(R.style.ThemeOverlay_Kaisoku_Corners_Square);

    companion object {
        const val KEY = "interface_corners"

        fun read(context: Context): InterfaceCorners {
            val value = try {
                PreferenceManager.getDefaultSharedPreferences(context).getString(KEY, null)
            } catch (_: ClassCastException) { null }
            return entries.firstOrNull { it.name == value } ?: DEFAULT
        }

        fun apply(context: Context) {
            context.theme.applyStyle(R.style.ThemeOverlay_Kaisoku_Refined, true)
            context.theme.applyStyle(read(context).overlay, true)
        }
    }
}
