package org.koitharu.kotatsu.reader.ui.pager

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.core.view.descendants
import androidx.preference.PreferenceManager
import androidx.viewpager2.widget.ViewPager2
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlin.math.abs

/** Gate single-finger page changes without modifying RecyclerView internals or pinch gestures. */
class PageSwipeFrame(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    private var start = 0f
    private var startPage = 0
    private var threshold = 0f

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val pager = getChildAt(0) as ViewPager2
        val coordinate = if (pager.orientation == ViewPager2.ORIENTATION_HORIZONTAL) event.x else event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                start = coordinate
                startPage = pager.currentItem
                threshold = PreferenceManager.getDefaultSharedPreferences(context)
                    .getInt("reader_swipe_distance", 0).coerceIn(0, 96) * resources.displayMetrics.density
                if (threshold > 0 && pager.descendants.filterIsInstance<SubsamplingScaleImageView>()
                        .any { it.scale > it.minScale * 1.01f }) threshold = 0f
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> threshold = 0f
            MotionEvent.ACTION_UP -> if (threshold > 0 && abs(coordinate - start) < threshold &&
                pager.scrollState == ViewPager2.SCROLL_STATE_DRAGGING) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                pager.setCurrentItem(startPage, true)
                return true
            }
        }
        return super.dispatchTouchEvent(event)
    }
}
