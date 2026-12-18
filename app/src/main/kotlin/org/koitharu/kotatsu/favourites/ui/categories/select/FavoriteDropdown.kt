package org.koitharu.kotatsu.favourites.ui.categories.select

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.google.android.material.checkbox.MaterialCheckBox
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.ui.util.InterfaceMotion
import org.koitharu.kotatsu.core.ui.widgets.SlidingPopupWindow
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.PopupFavoriteBinding
import org.koitharu.kotatsu.favourites.ui.categories.select.adapter.MangaCategoriesAdapter
import org.koitharu.kotatsu.favourites.ui.categories.select.model.MangaCategoryItem

interface FavoriteDropdownAnchor {
    val favoriteDropdownAnchor: View?
    val favoriteDropdownMangaId: Long?
}

/** A fragment owns the existing saved-state/Hilt selection VM; its view lives in a native popup. */
@AndroidEntryPoint
class FavoriteDropdown : Fragment(), OnListItemClickListener<MangaCategoryItem> {
    private val viewModel by viewModels<FavoriteDialogViewModel>()
    private var popup: SlidingPopupWindow? = null
    private var anchor: View? = null
    private val detached = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) { close() }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        PopupFavoriteBinding.inflate(inflater, container, false).root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = PopupFavoriteBinding.bind(view)
        val adapter = MangaCategoriesAdapter(this)
        binding.recyclerViewCategories.adapter = adapter
        viewModel.content.observe(viewLifecycleOwner, adapter)
        viewModel.bindSelectionEvents(viewLifecycleOwner, requireContext(), router, ::close)
        binding.buttonDone.setOnClickListener { popup?.dismiss() }
        binding.buttonManage.setOnClickListener {
            if (valid() && popup?.closing == false) { close(); router.openFavoriteCategories() }
        }
    }

    override fun onStart() {
        super.onStart()
        val owner = activity as? FavoriteDropdownAnchor
        val target = owner?.favoriteDropdownAnchor
        if (target == null || !valid()) { close(); return }
        anchor = target
        ViewCompat.setStateDescription(target, getString(R.string.collapse))
        target.addOnAttachStateChangeListener(detached)
        // Request space below the chip without expanding/reflowing the metadata subtree.
        val density = resources.displayMetrics.density
        target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height + (200 * density).toInt()), true)
        target.doOnPreDraw { if (isResumed && popup == null && valid()) show(target) }
    }

    private fun valid(): Boolean {
        val owner = activity as? FavoriteDropdownAnchor ?: return false
        return owner.favoriteDropdownMangaId == viewModel.manga.singleOrNull()?.id &&
            owner.favoriteDropdownAnchor?.isAttachedToWindow == true
    }

    private fun show(target: View) {
        val surface = view as? FavoritePopupLayout ?: return
        val frame = Rect()
        target.getWindowVisibleDisplayFrame(frame)
        val position = IntArray(2)
        target.getLocationOnScreen(position)
        val bounds = favoritePopupBounds(frame,
            Rect(position[0], position[1], position[0] + target.width, position[1] + target.height),
            resources.displayMetrics.density, target.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        if (bounds == null) { close(); return }
        val windowLocation = IntArray(2)
        target.rootView.getLocationOnScreen(windowLocation)
        surface.availableHeight = bounds.height()
        val window = SlidingPopupWindow(surface, bounds.width(), ViewGroup.LayoutParams.WRAP_CONTENT, -bounds.height().toFloat(),
            InterfaceMotion.duration(requireContext()), vertical = true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 8 * resources.displayMetrics.density
            isOutsideTouchable = true
            inputMethodMode = android.widget.PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        popup = window
        ViewCompat.setAccessibilityPaneTitle(surface, getString(R.string.add_to_favourites))
        window.setOnDismissListener {
            popup = null
            if (target.isAttachedToWindow) target.requestFocus()
            close()
        }
        window.showAtLocation(target.rootView, Gravity.TOP or Gravity.LEFT,
            bounds.left - windowLocation[0], bounds.top - windowLocation[1])
        window.slideIn()
        surface.findViewById<View>(R.id.recyclerView_categories).requestFocus()
    }

    override fun onItemClick(item: MangaCategoryItem, view: View) {
        if (valid() && popup?.closing == false) {
            viewModel.setChecked(item.category.id, item.checkedState != MaterialCheckBox.STATE_CHECKED)
        } else close()
    }

    private fun close() {
        anchor?.let { target ->
            target.removeOnAttachStateChangeListener(detached)
            ViewCompat.setStateDescription(target, getString(R.string.expand))
        }
        anchor = null
        val window = popup
        popup = null
        window?.setOnDismissListener(null)
        window?.dismissNow()
        if (isAdded && !isRemoving) parentFragmentManager.beginTransaction().remove(this).commitAllowingStateLoss()
    }

    override fun onStop() { close(); super.onStop() }
    override fun onDestroyView() {
        close()
        (view?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerView_categories))?.adapter = null
        super.onDestroyView()
    }
}

/** Measure actual rows (including wrapped labels), leaving the action footer outside the scroll area. */
class FavoritePopupLayout(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    var availableHeight: Int = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            availableHeight
        } else {
            minOf(availableHeight, MeasureSpec.getSize(heightMeasureSpec))
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
    }
}

internal fun favoritePopupBounds(frame: Rect, anchor: Rect, density: Float, rtl: Boolean): Rect? {
    val margin = (16 * density).toInt()
    if (frame.width() <= 2 * margin || anchor.top < frame.top || anchor.bottom > frame.bottom) return null
    val width = maxOf(anchor.width(), (300 * density).toInt()).coerceAtMost(frame.width() - 2 * margin)
    val height = frame.bottom - anchor.bottom
    if (height < (96 * density).toInt()) return null
    val x = (if (rtl) anchor.right - width else anchor.left)
        .coerceIn(frame.left + margin, frame.right - margin - width)
    return Rect(x, anchor.bottom, x + width, anchor.bottom + height)
}
