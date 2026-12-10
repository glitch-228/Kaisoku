package org.koitharu.kotatsu.core.ui.util

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Outline
import android.graphics.RectF
import android.transition.TransitionValues
import android.transition.Visibility
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.annotation.Keep
import org.koitharu.kotatsu.R

@Keep
class PopupMenuRevealTransition(
    context: Context,
    attrs: AttributeSet,
) : Visibility(context, attrs) {

    private val cornerRadius = when (org.koitharu.kotatsu.core.prefs.InterfaceCorners.read(context)) {
        org.koitharu.kotatsu.core.prefs.InterfaceCorners.DEFAULT -> 16f
        org.koitharu.kotatsu.core.prefs.InterfaceCorners.SQUIRCLE -> 8f
        org.koitharu.kotatsu.core.prefs.InterfaceCorners.SQUARE -> 0f
    } * context.resources.displayMetrics.density

    init {
        mode = MODE_IN or MODE_OUT
    }

    override fun onAppear(
        sceneRoot: ViewGroup,
        view: View,
        startValues: TransitionValues?,
        endValues: TransitionValues?,
    ): Animator {
        return reveal(view, appearing = true)
    }

    override fun onDisappear(sceneRoot: ViewGroup, view: View, startValues: TransitionValues?,
        endValues: TransitionValues?): Animator = reveal(view, appearing = false)

    private fun reveal(view: View, appearing: Boolean): Animator {
        val epicenter = epicenter
        val anchorX = epicenter?.let { it.centerX() - view.left } ?:
            if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) 0 else view.width
        val anchorY = epicenter?.let { it.centerY() - view.top } ?: 0
        val growsFromLeft = anchorX <= view.width / 2f
        val growsFromTop = anchorY <= view.height / 2f
        val outlineProvider = RevealOutlineProvider(
            cornerRadius = cornerRadius,
            growsFromLeft = growsFromLeft,
            growsFromTop = growsFromTop,
        ).apply {
            setProgress(view.width, view.height, if (appearing) 0f else 1f)
        }
        val originalOutlineProvider = view.outlineProvider
        val wasClippingToOutline = view.clipToOutline

        view.outlineProvider = outlineProvider
        view.clipToOutline = true

        val savedAlpha = view.alpha
        val savedY = view.translationY
        val lift = (if (growsFromTop) -1 else 1) * 6f * view.resources.displayMetrics.density
        return ValueAnimator.ofFloat(if (appearing) 0f else 1f, if (appearing) 1f else 0f).apply {
            addUpdateListener { animation ->
                val progress = animation.animatedValue as Float
                outlineProvider.setProgress(
                    width = view.width,
                    height = view.height,
                    progress = progress,
                )
                view.translationY = savedY + (1f - progress) * lift
                view.alpha = savedAlpha * (.65f + .35f * progress)
                view.invalidateOutline()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var restored = false

                override fun onAnimationCancel(animation: Animator) = restoreOutline()

                override fun onAnimationEnd(animation: Animator) = restoreOutline()

                private fun restoreOutline() {
                    if (restored) {
                        return
                    }
                    restored = true
                    view.translationY = savedY
                    view.alpha = savedAlpha
                    view.outlineProvider = originalOutlineProvider
                    view.clipToOutline = wasClippingToOutline
                    view.invalidateOutline()
                }
            })
        }
    }

    private class RevealOutlineProvider(
        private val cornerRadius: Float,
        private val growsFromLeft: Boolean,
        private val growsFromTop: Boolean,
    ) : ViewOutlineProvider() {

        private val bounds = RectF()

        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(
                bounds.left.toInt(),
                bounds.top.toInt(),
                bounds.right.toInt(),
                bounds.bottom.toInt(),
                cornerRadius,
            )
        }

        fun setProgress(
            width: Int,
            height: Int,
            progress: Float,
        ) {
            val diameter = minOf(cornerRadius * 2f, width.toFloat(), height.toFloat())
            val widthProgress = 1f - (1f - progress) * (1f - progress)
            val revealedWidth = diameter + (width - diameter) * widthProgress
            val revealedHeight = diameter + (height - diameter) * progress
            bounds.set(
                if (growsFromLeft) 0f else width - revealedWidth,
                if (growsFromTop) 0f else height - revealedHeight,
                if (growsFromLeft) revealedWidth else width.toFloat(),
                if (growsFromTop) revealedHeight else height.toFloat(),
            )
        }
    }
}
