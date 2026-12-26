package org.koitharu.kotatsu.reader.ui

import android.content.Context
import android.text.InputFilter
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.core.ui.dialog.setEditText
import org.json.JSONObject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.reader.ui.novel.NovelReaderSettings

internal object ReadingProfiles {
    private val comicKeys = listOf(
        "reader_double_pages", "reader_double_foldable", "reader_double_cover_page",
        "reader_double_pages_sensitivity_2", "reader_fullscreen", "reader_animation2",
        "zoom_mode", "reader_background", "as_speed", "as_hold", "as_boost",
        "reader_spreads", "reader_divider_card", "reader_immersive_controls", "reader_swipe_distance",
    )
    private val novelKeys = listOf(
        "font_size", "line_spacing", "paragraph_spacing", "margin_horizontal", "margin_vertical",
        "theme_preset", "reading_mode", "page_turn_animation", "dual_page", "fullscreen",
        "show_reading_status", "reading_status_transparent", "paragraph_indent",
    )

    fun show(context: Context, novel: Boolean = false, mode: String? = null, applied: (String?) -> Unit) {
        val prefs = if (novel) NovelReaderSettings.getPrefs(context)
            else PreferenceManager.getDefaultSharedPreferences(context)
        val store = context.getSharedPreferences(if (novel) "profiles_text" else "profiles_comic", 0)
        val keys = if (novel) novelKeys else comicKeys
        val names = store.all.keys.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val save = context.getString(R.string.reading_save_profile)
        MaterialAlertDialogBuilder(context).setTitle(R.string.reading_profiles)
            .setItems((names + save).toTypedArray()) { _, index ->
                if (index == names.size) {
                    val builder = MaterialAlertDialogBuilder(context).setTitle(R.string.reading_save_profile)
                    val input = builder.setEditText(android.text.InputType.TYPE_CLASS_TEXT, singleLine = true).apply {
                        hint = context.getString(R.string.reading_profile_name)
                        filters = arrayOf(InputFilter.LengthFilter(48))
                    }
                    val dialog = builder
                        .setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null).show()
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val name = input.text.toString().trim()
                        if (name.isEmpty() || name in names) {
                            input.error = context.getString(R.string.reading_profile_unique)
                            return@setOnClickListener
                        }
                        val values = prefs.all
                        val snapshot = JSONObject().put("mode", mode)
                        for (key in keys) {
                            val value = values[key] ?: continue
                            snapshot.put(key, value)
                            if (value is Float) snapshot.put("float_$key", true)
                        }
                        store.edit { putString(name, snapshot.toString()) }
                        dialog.dismiss()
                    }
                } else {
                    val name = names[index]
                    MaterialAlertDialogBuilder(context).setTitle(name)
                        .setPositiveButton(R.string.apply) { _, _ ->
                            val snapshot = JSONObject(store.getString(name, null) ?: return@setPositiveButton)
                            prefs.edit {
                                for (key in keys) {
                                    when (val value = snapshot.opt(key)) {
                                        is Boolean -> putBoolean(key, value)
                                        is String -> putString(key, value)
                                        is Number -> if (snapshot.optBoolean("float_$key")) {
                                            putFloat(key, value.toFloat())
                                        } else putInt(key, value.toInt())
                                        null -> remove(key)
                                    }
                                }
                            }
                            applied(snapshot.opt("mode") as? String)
                        }
                        .setNeutralButton(R.string.delete) { _, _ -> store.edit { remove(name) } }
                        .setNegativeButton(R.string.cancel, null).show()
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }
}
