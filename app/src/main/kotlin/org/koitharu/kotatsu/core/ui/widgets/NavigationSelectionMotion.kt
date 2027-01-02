package org.koitharu.kotatsu.core.ui.widgets

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import com.google.android.material.color.MaterialColors
import org.koitharu.kotatsu.core.prefs.InterfaceCorners
import org.koitharu.kotatsu.core.ui.util.InterfaceMotion
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import kotlin.math.abs

/** Draw behind the existing native item views, preserving labels, badges and accessibility. */
internal class NavigationSelectionMotion(private val host: SlidingBottomNavigationView) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val current = RectF()
    private val from = RectF()
    private val target = RectF()
    private val iconBounds = Rect()
    private var selected = View.NO_ID
    private var animator: ValueAnimator? = null
    private var enabled = false
    private var active = true
    private var radius = 0f

    fun configure() {
        stop()
        enabled = InterfaceMotion.enabled(host.context)
        host.setItemActiveIndicatorEnabled(!enabled)
        selected = View.NO_ID
        current.setEmpty()
        paint.color = MaterialColors.getColor(host, com.google.android.material.R.attr.colorSecondaryContainer)
        radius = when (InterfaceCorners.read(host.context)) {
            InterfaceCorners.DEFAULT -> 16f
            InterfaceCorners.SQUIRCLE -> 8f
            InterfaceCorners.SQUARE -> 0f
        } * host.resources.displayMetrics.density
    }

    fun draw(canvas: Canvas) {
        if (!enabled || !active) return
        val item = host.findViewById<View>(host.selectedItemId) ?: return
        val icon = item.findViewById<View>(com.google.android.material.R.id.navigation_bar_item_icon_view) ?: return
        icon.getDrawingRect(iconBounds)
        host.offsetDescendantRectToMyCoords(icon, iconBounds)
        val d = host.resources.displayMetrics.density
        val halfWidth = minOf(32 * d, (item.width - 8 * d) / 2f).coerceAtLeast(0f)
        val cx = iconBounds.exactCenterX()
        val cy = iconBounds.exactCenterY()
        val left = cx - halfWidth
        val right = cx + halfWidth
        val halfHeight = maxOf(16f * d, iconBounds.height() / 2f + 4f * d)
        val top = cy - halfHeight
        val bottom = cy + halfHeight
        if (selected != host.selectedItemId) {
            animator?.cancel()
            from.set(current)
            target.set(left, top, right, bottom)
            val initial = selected == View.NO_ID || current.isEmpty
            selected = host.selectedItemId
            if (initial || !ValueAnimator.areAnimatorsEnabled()) current.set(target)
            else {
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 260
                    interpolator = slideCurve
                    addUpdateListener {
                        val t = it.animatedValue as Float
                        val stretch = minOf(10f * d, abs(target.centerX() - from.centerX()) * .10f) * 4f * t * (1f - t)
                        current.set(
                            lerp(from.left, target.left, t) - stretch,
                            lerp(from.top, target.top, t),
                            lerp(from.right, target.right, t) + stretch,
                            lerp(from.bottom, target.bottom, t),
                        )
                        host.invalidate()
                    }
                    start()
                }
            }
        } else if (target.left != left || target.top != top || target.right != right || target.bottom != bottom) {
            // The native label shifts its icon during selection; follow its live target.
            target.set(left, top, right, bottom)
            if (animator?.isRunning != true) current.set(target)
        }
        canvas.drawRoundRect(current, radius, radius, paint)
    }

    fun stop() { animator?.cancel(); animator = null; current.set(target) }
    fun setActive(value: Boolean) {
        active = value
        if (!value) { stop(); selected = View.NO_ID }
    }
    private companion object { val slideCurve = FastOutSlowInInterpolator() }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
