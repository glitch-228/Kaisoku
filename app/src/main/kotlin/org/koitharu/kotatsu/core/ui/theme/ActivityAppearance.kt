package org.koitharu.kotatsu.core.ui.theme

import android.app.Activity
import android.content.Context
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import dagger.hilt.android.EntryPointAccessors
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.ColorScheme
import org.koitharu.kotatsu.core.prefs.InterfaceCorners
import org.koitharu.kotatsu.core.ui.BaseActivityEntryPoint

/** The existing color selection, shared by standard and standalone app-owned screens. */
object ActivityAppearance {
    fun wrap(context: Context): Context {
        val entry = EntryPointAccessors.fromApplication<BaseActivityEntryPoint>(context)
        return if (entry.settings.colorScheme == ColorScheme.WALLPAPER) WallpaperPaletteCompat.isolateContext(context)
        else context
    }

    internal fun apply(
        activity: Activity,
        entry: BaseActivityEntryPoint = EntryPointAccessors.fromApplication(activity),
    ): WallpaperSeed? {
        val settings = entry.settings
        val custom = settings.selectedCustomTheme
            .takeIf { settings.colorScheme == ColorScheme.CUSTOM && DynamicColors.isDynamicColorAvailable() }
        val scheme = if (settings.colorScheme == ColorScheme.CUSTOM && custom == null) ColorScheme.default
        else settings.colorScheme
        activity.setTheme(scheme.styleResId)
        if (custom != null) {
            DynamicColors.applyToActivityIfAvailable(activity,
                DynamicColorsOptions.Builder().setContentBasedSource(custom.primaryColor).build())
        }
        val wallpaperApplied = if (settings.colorScheme == ColorScheme.WALLPAPER && WallpaperPaletteCompat.isSupported) {
            entry.wallpaperPalette.apply(activity)
        } else null
        if (settings.isAmoledTheme) activity.setTheme(R.style.ThemeOverlay_Kotatsu_Amoled)
        if (settings.isAnimatedMenusEnabled && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            activity.theme.applyStyle(R.style.ThemeOverlay_Kaisoku_AnimatedMenus, true)
        }
        InterfaceCorners.apply(activity)
        return wallpaperApplied
    }
}
