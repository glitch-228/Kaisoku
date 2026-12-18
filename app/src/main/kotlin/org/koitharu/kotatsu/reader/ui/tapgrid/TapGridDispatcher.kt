package org.koitharu.kotatsu.reader.ui.tapgrid

import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import org.koitharu.kotatsu.reader.ui.pager.screenToLocal
import org.koitharu.kotatsu.reader.domain.TapGridArea
import kotlin.math.roundToInt

class TapGridDispatcher(
    private val rootView: View,
    private val listener: OnGridTouchListener,
) : GestureDetector.SimpleOnGestureListener() {

    private val detector = GestureDetector(rootView.context, this)
    private var isDispatching = false
    private var holdingBubble = false
    private var dragged = false
    private var downX = 0f
    private var downY = 0f
    private val slop = android.view.ViewConfiguration.get(rootView.context).scaledTouchSlop
    private var consumeBubbleSequence = false

    init {
        detector.setIsLongpressEnabled(true)
        detector.setOnDoubleTapListener(this)
    }

    fun dispatchTouchEvent(event: MotionEvent, bubbleVisible: Boolean = false): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelBubble()
            isDispatching = listener.onProcessTouch(event.rawX.toInt(), event.rawY.toInt())
            downX = event.rawX
            downY = event.rawY
            dragged = false
            // A second hold can immediately target another bubble. A short tap only closes it.
            consumeBubbleSequence = isDispatching && bubbleVisible
            if (consumeBubbleSequence) listener.onBubbleCancel()
        } else if (holdingBubble && event.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = event.rawX - downX
            val dy = event.rawY - downY
            dragged = dragged || dx * dx + dy * dy > slop * slop
        }
        val consumed = consumeBubbleSequence
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelBubble()
            isDispatching = false
        }
        if (consumed && (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) {
            if (dragged || event.actionMasked == MotionEvent.ACTION_CANCEL) cancelBubble()
            else holdingBubble = false
            consumeBubbleSequence = false
            isDispatching = false
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            try { detector.onTouchEvent(cancel) } finally { cancel.recycle() }
            return true
        }
        detector.onTouchEvent(event)
        // After cancelling for another finger, keep swallowing this sequence. The native reader was
        // already cancelled and must receive a fresh DOWN before it can scroll or pinch again.
        return consumed || consumeBubbleSequence
    }

    fun cancelBubble() {
        if (holdingBubble) listener.onBubbleCancel()
        holdingBubble = false
    }

    override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
        if (!isDispatching) {
            return true
        }
        val area = getArea(event.rawX, event.rawY) ?: return false
        return listener.onGridTouch(area)
    }

    override fun onDoubleTapEvent(e: MotionEvent): Boolean {
        isDispatching = false // ignore long press after double tap
        return super.onDoubleTapEvent(e)
    }

    override fun onLongPress(event: MotionEvent) {
        if (isDispatching) {
            val area = getArea(event.rawX, event.rawY) ?: return
            if (listener.onBubbleHold(area, event.rawX, event.rawY)) {
                holdingBubble = true
                consumeBubbleSequence = true
                return
            }
            listener.onGridLongTouch(area)
        }
    }

    private fun getArea(x: Float, y: Float): TapGridArea? {
        val width = rootView.width
        val height = rootView.height
        if (height <= 0 || width <= 0) {
            return null
        }
        val local = rootView.screenToLocal(x, y) ?: return null
        if (local.x !in 0f..width.toFloat() || local.y !in 0f..height.toFloat()) return null
        val xIndex = (local.x * 2f / width).roundToInt()
        val yIndex = (local.y * 2f / height).roundToInt()
        val area = when (xIndex) {
            0 -> when (yIndex) { // LEFT
                0 -> TapGridArea.TOP_LEFT
                1 -> TapGridArea.CENTER_LEFT
                2 -> TapGridArea.BOTTOM_LEFT
                else -> null
            }

            1 -> when (yIndex) { // CENTER
                0 -> TapGridArea.TOP_CENTER
                1 -> TapGridArea.CENTER
                2 -> TapGridArea.BOTTOM_CENTER
                else -> null
            }

            2 -> when (yIndex) { // RIGHT
                0 -> TapGridArea.TOP_RIGHT
                1 -> TapGridArea.CENTER_RIGHT
                2 -> TapGridArea.BOTTOM_RIGHT
                else -> null
            }

            else -> null
        }
        assert(area != null) { "Invalid area ($xIndex, $yIndex)" }
        return area
    }

    interface OnGridTouchListener {

        fun onGridTouch(area: TapGridArea): Boolean

        fun onGridLongTouch(area: TapGridArea)

        fun onProcessTouch(rawX: Int, rawY: Int): Boolean

        fun onBubbleHold(area: TapGridArea, rawX: Float, rawY: Float): Boolean = false

        fun onBubbleCancel() = Unit
    }
}
