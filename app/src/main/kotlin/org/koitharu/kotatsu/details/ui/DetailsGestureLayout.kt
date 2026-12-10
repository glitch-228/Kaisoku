package org.koitharu.kotatsu.details.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

internal object DetailsSwipePolicy {
    fun qualifies(dx: Float, dy: Float, left: Boolean, threshold: Float): Boolean =
        (if (left) dx else -dx) >= threshold && abs(dx) > abs(dy) * 2
}

/** A deliberate inward swipe; vertical scrolling, horizontal controls and text selection keep ownership. */
class DetailsGestureLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    CoordinatorLayout(context, attrs) {
    var railOnLeft = false
    var canReveal: ((MotionEvent) -> Boolean)? = null
    var revealActions: (() -> Unit)? = null
    private var startX = 0f
    private var startY = 0f
    private var eligible = false
    private var captured = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                captured = false
                val edge = 24 * resources.displayMetrics.density
                eligible = event.x in edge..(width - edge) && canReveal?.invoke(event) == true &&
                    !protectedControlAt(this, event.x, event.y)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> eligible = false
            MotionEvent.ACTION_MOVE -> if (eligible) {
                val dx = event.x - startX
                val dy = event.y - startY
                if (event.pointerCount != 1 || event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout() ||
                    abs(dy) > slop && abs(dy) >= abs(dx)) eligible = false
                else if (DetailsSwipePolicy.qualifies(dx, dy, railOnLeft, maxOf(slop * 3f, 48 * resources.displayMetrics.density))) {
                    captured = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> eligible = false
        }
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!captured) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                captured = false
                eligible = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_UP -> {
                captured = false
                if (eligible && canReveal?.invoke(event) == true && DetailsSwipePolicy.qualifies(
                        event.x - startX, event.y - startY, railOnLeft,
                        maxOf(slop * 3f, 48 * resources.displayMetrics.density),
                    )) revealActions?.invoke()
                eligible = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun protectedControlAt(view: View, x: Float, y: Float): Boolean {
        if (view is HorizontalScrollView || view is SeekBar || view is TextView && view.isTextSelectable ||
            view is RecyclerView && (view.canScrollHorizontally(-1) || view.canScrollHorizontally(1)) ||
            view is org.koitharu.kotatsu.core.ui.widgets.ChipsView) return true
        if (view is ViewGroup) for (index in view.childCount - 1 downTo 0) {
            val child = view.getChildAt(index)
            val cx = x + view.scrollX - child.left
            val cy = y + view.scrollY - child.top
            if (child.visibility == View.VISIBLE && cx >= 0 && cy >= 0 && cx < child.width && cy < child.height &&
                protectedControlAt(child, cx, cy)) return true
        }
        return false
    }
}
