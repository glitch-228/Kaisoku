package org.koitharu.kotatsu.core.ui.widgets

import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.PopupWindow
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.doOnPreDraw
import androidx.core.animation.doOnEnd
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Native focus/Back/outside handling, one interruptible translation and no layout work per frame. */
class SlidingPopupWindow(
    content: View,
    width: Int,
    height: Int,
    private val offset: Float,
    private val motionDuration: Long,
    private val vertical: Boolean = false,
) : PopupWindow(content, width, height, true) {
    var closing = false
        private set
    private var entrance: OneShotPreDrawListener? = null

    private val clip = Rect()
    private var fraction = 0f
    private var animator: ValueAnimator? = null

    init {
        animationStyle = 0
        if (motionDuration > 0) setFraction(0f)
    }

    fun slideIn() {
        if (motionDuration == 0L) return
        entrance = contentView.doOnPreDraw {
            entrance = null
            if (isShowing && !closing) animateTo(1f)
        }
    }

    override fun dismiss() {
        if (!isShowing || closing) return
        closing = true
        entrance?.removeListener()
        entrance = null
        if (motionDuration == 0L || fraction == 0f) {
            dismissNow()
            return
        }
        isFocusable = false
        update()
        animateTo(0f)
    }

    private fun animateTo(target: Float) {
        cancelAnimator()
        val fullDuration = if (closing) motionDuration * .76f else motionDuration.toFloat()
        animator = ValueAnimator.ofFloat(fraction, target).apply {
            duration = (fullDuration * abs(target - fraction)).roundToLong().coerceAtLeast(1)
            interpolator = if (closing) exitCurve else enterCurve
            addUpdateListener { setFraction(it.animatedValue as Float) }
            doOnEnd {
                animator = null
                if (closing) dismissNow()
            }
        }
        animator?.start()
    }

    private fun setFraction(value: Float) {
        fraction = value
        if (vertical) {
            // Uncover rows from the anchor down, keeping their order readable as the panel opens.
            val view = contentView
            val travel = minOf(abs(offset), 12f * view.resources.displayMetrics.density)
            view.translationY = -travel * (1f - value)
            clip.set(0, 0, view.width, (view.height * value).roundToInt())
            view.clipBounds = if (value >= 1f) null else clip
        } else {
            contentView.translationX = offset * (1f - value)
        }
    }

    private fun cancelAnimator() {
        animator?.apply { removeAllListeners(); cancel() }
        animator = null
    }

    fun dismissNow() {
        closing = true
        entrance?.removeListener()
        entrance = null
        cancelAnimator()
        super.dismiss()
    }

    private companion object {
        val enterCurve = PathInterpolator(.20f, 0f, .10f, 1f)
        val exitCurve = PathInterpolator(.40f, 0f, .85f, .55f)
    }
}
