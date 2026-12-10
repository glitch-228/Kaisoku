package org.koitharu.kotatsu.settings

import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** Let native preference rows grow to fit explanations, including long translations and large fonts. */
internal object PreferenceSummaryText : RecyclerView.OnChildAttachStateChangeListener {

    fun attachTo(recycler: RecyclerView) {
        recycler.addOnChildAttachStateChangeListener(this)
        for (index in 0 until recycler.childCount) onChildViewAttachedToWindow(recycler.getChildAt(index))
    }

    fun detachFrom(recycler: RecyclerView) {
        recycler.removeOnChildAttachStateChangeListener(this)
    }

    override fun onChildViewAttachedToWindow(view: View) {
        val summary = view.findViewById<TextView>(android.R.id.summary) ?: return
        if (summary.maxLines != Int.MAX_VALUE || summary.ellipsize != null) {
            summary.setSingleLine(false)
            summary.maxLines = Int.MAX_VALUE
            summary.ellipsize = null
        }
    }

    override fun onChildViewDetachedFromWindow(view: View) = Unit
}
