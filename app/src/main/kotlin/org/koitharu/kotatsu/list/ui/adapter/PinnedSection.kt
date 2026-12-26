package org.koitharu.kotatsu.list.ui.adapter

import android.graphics.Canvas
import android.view.LayoutInflater
import android.view.View
import androidx.core.graphics.withTranslation
import androidx.recyclerview.widget.RecyclerView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.color.MaterialColors
import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.databinding.ItemHeaderBinding
import org.koitharu.kotatsu.list.ui.model.ListHeader

/** Index each immutable adapter snapshot once. Drawing only examines visible children. */
class PinnedSection(parent: RecyclerView, owner: LifecycleOwner) : RecyclerView.ItemDecoration() {
    private val binding = ItemHeaderBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    private var snapshot: List<*>? = null
    private var positions = IntArray(0)
    private var current: ListHeader? = null

    init {
        owner.lifecycleScope.launch {
            val adapter = parent.adapter as? BaseListAdapter<*> ?: return@launch
            adapter.observeItems().collectLatest { items ->
                positions = withContext(Dispatchers.Default) {
                    var last = -1
                    IntArray(items.size) { i ->
                        if (items[i] is ListHeader) last = i
                        last
                    }
                }
                snapshot = items
                parent.invalidate()
            }
        }
        binding.root.setBackgroundColor(MaterialColors.getColor(parent, com.google.android.material.R.attr.colorSurface))
    }

    override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        if (state.isPreLayout || parent.childCount == 0) return
        val items = (parent.adapter as? BaseListAdapter<*>)?.items ?: return
        if (items !== snapshot) return
        val top = parent.paddingTop
        var first = Int.MAX_VALUE
        var next = Int.MAX_VALUE
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val index = parent.getChildAdapterPosition(child)
            if (index < 0 || child.bottom <= top) continue
            first = minOf(first, index)
            if (items.getOrNull(index) is ListHeader) next = minOf(next, child.top)
        }
        val index = positions.getOrNull(first) ?: return
        if (index < 0 || index == first) return
        val header = items[index] as ListHeader
        val view = binding.root
        val width = parent.width - parent.paddingLeft - parent.paddingRight
        if (current != header || width != view.width) {
            current = header
            binding.textViewTitle.text = header.getText(parent.context)
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, width, view.measuredHeight)
        }
        canvas.withTranslation(parent.paddingLeft.toFloat(), minOf(top, next - view.height).toFloat()) {
            view.draw(this)
        }
    }
}
