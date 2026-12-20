package org.koitharu.kotatsu.reader.ui.novel

import android.app.Activity
import android.content.Context
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.edit
import com.google.android.material.slider.Slider
import org.koitharu.kotatsu.R
import kotlin.math.roundToInt

internal data class NovelVoicePreset(val name: String?, val pitch: Float, val rate: Float) {
    fun voiceIndex(names: List<String>): Int = names.indexOf(name) + 1

    companion object {
        const val COUNT = 4
        fun tuning(value: Float): Float =
            if (value.isFinite()) (value.coerceIn(0.5f, 2f) * 10).roundToInt() / 10f else 1f
    }
}

/** Edit in memory until Start. A missing engine voice falls back to the language default. */
internal class NovelVoicePresets(
    private val activity: Activity,
    private val language: String,
    private val names: List<String>,
    labels: List<String>,
) {
    private val prefs = activity.getSharedPreferences("novel_voices", Context.MODE_PRIVATE)
    private var slot = prefs.getInt(language, 0).coerceIn(0, NovelVoicePreset.COUNT - 1)
    private val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val inset = resources.getDimensionPixelSize(R.dimen.margin_normal)
        setPadding(inset, 0, inset, 0)
    }
    val view = ScrollView(activity).apply { addView(column) }

    private fun spinner(labels: List<String>) = Spinner(activity).apply {
        adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        minimumHeight = (48 * resources.displayMetrics.density).roundToInt()
        column.addView(this)
    }

    private fun slider(title: Int): Slider {
        val label = TextView(activity)
        column.addView(label)
        val control = Slider(activity).apply {
            contentDescription = activity.getString(title)
            valueFrom = 0.5f
            valueTo = 2f
            stepSize = 0.1f
            setLabelFormatter { activity.getString(R.string.speed_value, it) }
        }
        fun describe(value: Float) {
            label.text = activity.getString(title) + " · " + activity.getString(R.string.speed_value, value)
        }
        describe(control.value)
        control.addOnChangeListener { _, value, _ -> describe(value) }
        column.addView(control)
        return control
    }

    private val slots = spinner(List(NovelVoicePreset.COUNT) { activity.getString(R.string.novel_speech_preset, it + 1) })
    private val voices = spinner(listOf(activity.getString(R.string.novel_speech_default_voice)) + labels)
    private val pitch = slider(R.string.novel_speech_pitch)
    private val rate = slider(R.string.novel_speech_rate)

    init {
        slots.setSelection(slot)
        load(slot)
        slots.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
            override fun onItemSelected(parent: AdapterView<*>, item: android.view.View?, position: Int, id: Long) {
                if (position != slot) load(position)
            }
        }
    }

    private fun load(index: Int) {
        slot = index
        val key = "$language.$slot"
        val preset = NovelVoicePreset(prefs.getString("$key.voice", null),
            NovelVoicePreset.tuning(prefs.getFloat("$key.pitch", 1f)),
            NovelVoicePreset.tuning(prefs.getFloat("$key.rate", 1f)))
        voices.setSelection(preset.voiceIndex(names))
        pitch.value = preset.pitch
        rate.value = preset.rate
    }

    val voiceIndex get() = voices.selectedItemPosition - 1
    val current get() = NovelVoicePreset(names.getOrNull(voiceIndex), pitch.value, rate.value)

    fun save(preset: NovelVoicePreset) {
        val key = "$language.$slot"
        prefs.edit {
            putInt(language, slot)
            putString("$key.voice", preset.name)
            putFloat("$key.pitch", preset.pitch)
            putFloat("$key.rate", preset.rate)
        }
    }
}
