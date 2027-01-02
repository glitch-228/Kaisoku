package org.koitharu.kotatsu.settings

import android.view.View
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import org.koitharu.kotatsu.core.ui.util.InterfaceMotion

/** Heading-only motion; text/layout changes once, never on an animation frame. */
internal class SettingsHeadingMotion {
    private var current: View? = null
    private var previous: String? = null

    fun replace(view: View?, title: CharSequence?, applyText: () -> Unit) {
        val next = title?.toString()
        val changed = previous != null && previous != next
        cancel()
        applyText()
        previous = next
        if (view == null || !changed || next.isNullOrEmpty() || !view.isLaidOut ||
            !view.isAttachedToWindow || !InterfaceMotion.enabled(view.context)) return
        current = view
        view.alpha = 0.3f
        view.translationY = 6f * view.resources.displayMetrics.density
        view.animate().alpha(1f).translationY(0f)
            .setDuration(InterfaceMotion.duration(view.context, 180L))
            .setInterpolator(FastOutSlowInInterpolator()).start()
    }

    fun cancel() {
        current?.let {
            it.animate().cancel()
            it.alpha = 1f
            it.translationY = 0f
        }
        current = null
    }
}
