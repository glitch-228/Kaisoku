package org.koitharu.kotatsu.core.ui.widgets

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.BitmapDrawable
import android.util.AttributeSet
import android.view.View
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R

/** Small local, decorative pixel artwork. No animation clock or background work. */
class MascotView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    AppCompatImageView(context, attrs), SharedPreferences.OnSharedPreferenceChangeListener {

    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private var fallback: View? = null
    private var eligible = true

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        contentDescription = null
        scaleType = ScaleType.FIT_CENTER
        val attributes = context.obtainStyledAttributes(attrs, intArrayOf(android.R.attr.src))
        val pose = attributes.getResourceId(0, R.drawable.refined_mascot_idle)
        attributes.recycle()
        setPose(pose)
        refreshVisibility()
    }

    fun setPose(resource: Int) {
        setImageResource(resource)
        (drawable as? BitmapDrawable)?.paint?.isFilterBitmap = false
    }

    fun bindFallback(view: View, hasIllustration: Boolean) {
        fallback = view
        eligible = hasIllustration
        refreshVisibility()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        preferences.registerOnSharedPreferenceChangeListener(this)
        if (id == R.id.loading_mascot) {
            var ancestor = parent
            while (ancestor != null && ancestor !is androidx.recyclerview.widget.RecyclerView) ancestor = ancestor.parent
            eligible = (ancestor as? androidx.recyclerview.widget.RecyclerView)?.adapter?.itemCount?.let { it <= 1 } != false
        }
        refreshVisibility()
    }

    override fun onDetachedFromWindow() {
        preferences.unregisterOnSharedPreferenceChangeListener(this)
        super.onDetachedFromWindow()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == KEY_SHOW_MASCOT) refreshVisibility()
    }

    private fun refreshVisibility() {
        val show = eligible && preferences.getBoolean(KEY_SHOW_MASCOT, true)
        isVisible = show
        fallback?.isVisible = eligible && !show
    }

    companion object {
        const val KEY_SHOW_MASCOT = "refined_show_mascot"
    }
}
