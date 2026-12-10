package org.koitharu.kotatsu.core.ui.util

import android.animation.ValueAnimator
import android.content.Context
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled

/** Platform animators apply the system duration scale themselves. */
object InterfaceMotion {
    fun enabled(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(AppSettings.KEY_ANIMATED_MENUS, true) &&
            context.isAnimationsEnabled && ValueAnimator.areAnimatorsEnabled()

    fun duration(context: Context, milliseconds: Long = 240L): Long =
        if (enabled(context)) milliseconds else 0L
}
