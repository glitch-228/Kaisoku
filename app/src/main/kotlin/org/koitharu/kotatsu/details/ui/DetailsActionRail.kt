package org.koitharu.kotatsu.details.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatImageButton
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.preference.PreferenceManager
import com.google.android.material.button.MaterialButton
import org.koitharu.kotatsu.R

internal class DetailsActionRail(
    private val activity: Activity,
    private val lifecycle: Lifecycle,
    private val root: DetailsGestureLayout,
    private val bottomSheet: () -> View?,
    private val selectionActive: () -> Boolean,
    private val contentRoot: View = root,
) {
    private var menu: Menu? = null
    private var popup: org.koitharu.kotatsu.core.ui.widgets.SlidingPopupWindow? = null
    private var left = false
    private var placedLeft: Boolean? = null
    private var placedDirection: Int? = null
    private var placedCount = -1
    private val rail = requireNotNull(contentRoot.findViewById<ViewGroup>(R.id.refined_primary_actions))
    private val fields = requireNotNull(contentRoot.findViewById<View>(R.id.details_metadata_fields))
    private val expandButton = requireNotNull(contentRoot.findViewById<AppCompatImageButton>(R.id.details_expand_actions))
    private val commands = arrayOf(R.id.refined_download to R.id.action_save, R.id.refined_share to R.id.action_share)

    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) { dismiss(animated = false) }
        override fun onDestroy(owner: LifecycleOwner) { close() }
    }
    private val detachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) { dismiss(animated = false) }
    }

    init {
        lifecycle.addObserver(lifecycleObserver)
        root.addOnAttachStateChangeListener(detachListener)
        root.canReveal = { event ->
            val excluded = bottomSheet()?.let { view ->
                val rect = Rect()
                view.isVisible && view.getGlobalVisibleRect(rect) && rect.contains(event.rawX.toInt(), event.rawY.toInt())
            } == true
            !excluded && !selectionActive() && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                rail.isVisible
        }
        root.revealActions = ::expand
        expandButton.setOnClickListener { expand() }
    }

    fun bind(menu: Menu) {
        dismiss(animated = false)
        this.menu = menu
        place()
    }

    fun place() {
        left = try {
            PreferenceManager.getDefaultSharedPreferences(activity).getString("details_action_side", "RIGHT") == "LEFT"
        } catch (_: ClassCastException) { false }
        root.railOnLeft = left
        val direction = root.layoutDirection
        val count = if (rail.isVisible) (0 until rail.childCount).count { rail.getChildAt(it).isVisible } else 0
        if (placedLeft == left && placedDirection == direction && placedCount == count) return
        dismiss(animated = false)
        placedLeft = left
        placedDirection = direction
        placedCount = count
        val density = activity.resources.displayMetrics.density
        val atStart = left != (direction == View.LAYOUT_DIRECTION_RTL)
        val railParams = ConstraintLayout.LayoutParams(rail.layoutParams as ConstraintLayout.LayoutParams).apply {
            startToStart = if (atStart) ConstraintLayout.LayoutParams.PARENT_ID else ConstraintLayout.LayoutParams.UNSET
            endToEnd = if (atStart) ConstraintLayout.LayoutParams.UNSET else ConstraintLayout.LayoutParams.PARENT_ID
            leftToLeft = ConstraintLayout.LayoutParams.UNSET
            rightToRight = ConstraintLayout.LayoutParams.UNSET
            marginStart = if (atStart) (16 * density).toInt() else 0
            marginEnd = if (atStart) 0 else (16 * density).toInt()
        }
        rail.layoutParams = railParams
        // Only upper fields reserve icon space. Chapters and progress keep the full metadata width.
        fields.layoutParams = LinearLayout.LayoutParams(fields.layoutParams as LinearLayout.LayoutParams).apply {
            val inset = if (count > 0) (56 * density).toInt() else 0
            marginStart = if (atStart) inset else 0
            marginEnd = if (atStart) 0 else inset
        }
        fields.minimumHeight = (count * 48 * density).toInt()
        expandButton.scaleX = if (left) 1f else -1f
    }

    fun expand() {
        val active = menu ?: return
        if (popup?.isShowing == true || !root.isAttachedToWindow || !rail.isVisible || selectionActive() ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val inflater = android.view.LayoutInflater.from(activity)
        val surface = inflater.inflate(R.layout.layout_details_actions_panel, root, false)
        val content = surface.findViewById<LinearLayout>(R.id.details_action_names)
        for ((viewId, command) in commands) {
            val original = contentRoot.findViewById<View>(viewId)
            val item = active.findItem(command) ?: continue
            if (!original.isVisible) continue
            val button = inflater.inflate(R.layout.item_details_action, content, false) as MaterialButton
            content.addView(button.apply {
                text = item.title
                isEnabled = original.isEnabled
                icon = item.icon?.let { it.constantState?.newDrawable(resources)?.mutate() ?: it }
                alignAction(this)
                setOnClickListener {
                    val window = popup ?: return@setOnClickListener
                    if (window.closing) return@setOnClickListener
                    dismiss(animated = true)
                    if (menu === active && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                        original.isVisible && original.isEnabled && !selectionActive()) {
                        active.performIdentifierAction(command, 0)
                    }
                }
            })
        }
        if (content.childCount == 0) return
        val collapse = inflater.inflate(R.layout.item_details_action, content, false) as MaterialButton
        content.addView(collapse.apply {
            text = activity.getString(R.string.collapse)
            setIconResource(R.drawable.ic_close)
            alignAction(this)
            setOnClickListener { dismiss(animated = true) }
        })
        // Measure once; slide over content without relaying out metadata each frame.
        surface.layoutDirection = root.layoutDirection
        val bounds = Rect()
        root.getWindowVisibleDisplayFrame(bounds)
        val location = IntArray(2)
        root.getLocationOnScreen(location)
        if (!bounds.intersect(location[0], location[1], location[0] + root.width, location[1] + root.height) ||
            bounds.width() < 48 || bounds.height() < 48) return
        val density = activity.resources.displayMetrics.density
        val width = minOf((320 * density).toInt(), bounds.width())
        surface.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(bounds.height(), View.MeasureSpec.AT_MOST))
        val height = surface.measuredHeight.coerceAtMost(bounds.height())
        val visibleRail = rail.getGlobalVisibleRect(Rect())
        rail.getLocationOnScreen(location)
        val x = (if (!visibleRail) {
            if (left) bounds.left else bounds.right - width
        } else if (left) location[0] else location[0] + rail.width - width)
            .coerceIn(bounds.left, bounds.right - width)
        val y = (if (visibleRail) location[1] else bounds.centerY() - height / 2)
            .coerceIn(bounds.top, bounds.bottom - height)
        val windowOrigin = IntArray(2)
        root.rootView.getLocationOnScreen(windowOrigin)
        // ValueAnimator applies the system scale itself; do not multiply duration a second time.
        val duration = org.koitharu.kotatsu.core.ui.util.InterfaceMotion.duration(activity)
        val shown = org.koitharu.kotatsu.core.ui.widgets.SlidingPopupWindow(surface, width, height, if (left) -width.toFloat() else width.toFloat(), duration).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 8 * density
            isOutsideTouchable = true
            animationStyle = 0
        }
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(surface, activity.getString(R.string.details_expand_actions))
        shown.setOnDismissListener {
            if (popup === shown) popup = null
            if (root.isAttachedToWindow && expandButton.isShown && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                expandButton.requestFocus()
            }
        }
        popup = shown
        shown.showAtLocation(root, Gravity.TOP or Gravity.LEFT, x - windowOrigin[0], y - windowOrigin[1])
        shown.slideIn()
        content.getChildAt(0).requestFocus()
    }

    private fun alignAction(button: MaterialButton) {
        val atStart = left != (root.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        button.iconGravity = if (atStart) MaterialButton.ICON_GRAVITY_START else MaterialButton.ICON_GRAVITY_END
        button.textAlignment = View.TEXT_ALIGNMENT_GRAVITY
        button.gravity = (if (left) Gravity.LEFT else Gravity.RIGHT) or Gravity.CENTER_VERTICAL
        button.iconSize = (24 * activity.resources.displayMetrics.density).toInt()
        val padding = (12 * activity.resources.displayMetrics.density).toInt()
        button.setPaddingRelative(padding, button.paddingTop, padding, button.paddingBottom)
    }

    private fun dismiss(animated: Boolean) {
        val shown = popup ?: return
        if (animated) shown.dismiss() else shown.dismissNow()
    }

    fun close() {
        dismiss(animated = false)
        popup = null
        lifecycle.removeObserver(lifecycleObserver)
        root.removeOnAttachStateChangeListener(detachListener)
        menu = null
        placedDirection = null
        placedCount = -1
        placedLeft = null
        root.canReveal = null
        root.revealActions = null
    }
}
