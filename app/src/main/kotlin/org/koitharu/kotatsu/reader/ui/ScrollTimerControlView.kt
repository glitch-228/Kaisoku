package org.koitharu.kotatsu.reader.ui

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.CompoundButton
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.transition.Slide
import androidx.transition.TransitionManager
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ReaderMode
import org.koitharu.kotatsu.core.prefs.observeAsStateFlow
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.parentView
import org.koitharu.kotatsu.databinding.ViewScrollTimerBinding
import kotlin.math.roundToInt
import javax.inject.Inject
import kotlin.math.abs

@AndroidEntryPoint
class ScrollTimerControlView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null
) : ConstraintLayout(context, attrs), CompoundButton.OnCheckedChangeListener, Slider.OnChangeListener,
	View.OnClickListener, LabelFormatter, Slider.OnSliderTouchListener {

	private var dragging: Slider? = null

	@Inject
	lateinit var settings: AppSettings

	var onVisibilityChangeListener: OnVisibilityChangeListener? = null

	private val binding = ViewScrollTimerBinding.inflate(LayoutInflater.from(context), this)

	private var scrollTimer: ScrollTimer? = null
	private var labelPattern = context.getString(R.string.speed_value)
	private var readerMode: ReaderMode = ReaderMode.STANDARD

	init {
		binding.switchScrollTimer.setOnCheckedChangeListener(this)
		binding.sliderTimer.addOnChangeListener(this)
		binding.sliderTimer.addOnSliderTouchListener(this)
		binding.buttonFab.setOnClickListener(this)
		binding.sliderTimer.setLabelFormatter(this)
		binding.switchHoldBoost.setOnCheckedChangeListener(this)
		binding.sliderBoost.addOnChangeListener(this)
		binding.sliderBoost.addOnSliderTouchListener(this)
		// The boost slider value is already the multiplier, so label it directly (e.g. "x2.0").
		binding.sliderBoost.setLabelFormatter { value -> labelPattern.format(value) }
		binding.buttonClose.setOnClickListener(this)
		binding.buttonFab.isGone = resources.getBoolean(R.bool.is_tablet)
		setPadding(0, 0, 0, context.resources.getDimensionPixelOffset(R.dimen.margin_normal))
	}

	fun attach(timer: ScrollTimer, lifecycleOwner: LifecycleOwner) {
		scrollTimer = timer
		timer.isActive.observe(lifecycleOwner) {
			binding.switchScrollTimer.setOnCheckedChangeListener(null)
			binding.switchScrollTimer.isChecked = it
			binding.switchScrollTimer.setOnCheckedChangeListener(this)
		}
		settings.observeAsStateFlow(
			scope = lifecycleOwner.lifecycleScope + Dispatchers.Default,
			key = AppSettings.KEY_READER_AUTOSCROLL_SPEED,
			valueProducer = { readerAutoscrollSpeed },
		).observe(lifecycleOwner) {
			if (dragging !== binding.sliderTimer && abs(it - binding.sliderTimer.value) > 0.0001) {
				binding.sliderTimer.value = ((it * 100).roundToInt() / 100f).coerceIn(
					binding.sliderTimer.valueFrom,
					binding.sliderTimer.valueTo,
				)
			}
		}
		settings.observeAsStateFlow(
			scope = lifecycleOwner.lifecycleScope + Dispatchers.Default,
			key = AppSettings.KEY_READER_AUTOSCROLL_FAB,
			valueProducer = { isReaderAutoscrollFabVisible },
		).observe(lifecycleOwner) {
			binding.buttonFab.isChecked = it
		}
		settings.observeAsStateFlow(
			scope = lifecycleOwner.lifecycleScope + Dispatchers.Default,
			key = AppSettings.KEY_READER_AUTOSCROLL_HOLD,
			valueProducer = { isReaderAutoscrollHoldBoostEnabled },
		).observe(lifecycleOwner) {
			binding.switchHoldBoost.setOnCheckedChangeListener(null)
			binding.switchHoldBoost.isChecked = it
			binding.switchHoldBoost.setOnCheckedChangeListener(this)
			updateBoostEnabled(it)
		}
		settings.observeAsStateFlow(
			scope = lifecycleOwner.lifecycleScope + Dispatchers.Default,
			key = AppSettings.KEY_READER_AUTOSCROLL_BOOST,
			valueProducer = { readerAutoscrollBoostMultiplier },
		).observe(lifecycleOwner) {
			if (dragging !== binding.sliderBoost && abs(it - binding.sliderBoost.value) > 0.0001) {
				binding.sliderBoost.value = it.coerceIn(
					binding.sliderBoost.valueFrom,
					binding.sliderBoost.valueTo,
				)
			}
		}
		updateDescription()
	}

	private fun updateBoostEnabled(enabled: Boolean) {
		binding.sliderBoost.isEnabled = enabled
		binding.labelBoost.isEnabled = enabled
	}

	fun onReaderModeChanged(mode: ReaderMode) {
		readerMode = mode
		updateDescription()
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.button_close -> {
                if (scrollTimer?.isActive?.value != true) settings.rememberScrollControl = false
                hide()
            }
			R.id.button_fab -> settings.isReaderAutoscrollFabVisible = !settings.isReaderAutoscrollFabVisible
		}
	}

	override fun getFormattedValue(value: Float): String {
		return if (readerMode == ReaderMode.WEBTOON) {
			context.getString(R.string.scroll_percent, (value * 100).roundToInt(), ScrollTimer.speedToMultiplier(value))
		} else {
			context.getString(R.string.scroll_page_duration, ScrollTimer.delayForSpeed(value) / 1000f)
		}
	}

	override fun onStartTrackingTouch(slider: Slider) {
		dragging = slider
	}

	override fun onStopTrackingTouch(slider: Slider) {
		dragging = null
		saveValue(slider)
	}

	private fun saveValue(slider: Slider) {
		if (slider === binding.sliderBoost) settings.readerAutoscrollBoostMultiplier = slider.value
		else settings.readerAutoscrollSpeed = slider.value
	}

	override fun onValueChange(slider: Slider, value: Float, fromUser: Boolean) {
		if (fromUser) {
			if (slider === binding.sliderBoost) scrollTimer?.previewBoost(value)
			else scrollTimer?.onSpeedChanged(value)
			if (dragging !== slider) saveValue(slider)
		}
		if (slider === binding.sliderTimer) updateDescription()
	}

	override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
		when (buttonView.id) {
			R.id.switch_hold_boost -> {
				settings.isReaderAutoscrollHoldBoostEnabled = isChecked
				updateBoostEnabled(isChecked)
			}

			else -> {
                settings.rememberScrollControl = isChecked
                scrollTimer?.setActive(isChecked)
            }
		}
	}

	override fun setVisibility(visibility: Int) {
		super.setVisibility(visibility)
		onVisibilityChangeListener?.onVisibilityChanged(this, visibility)
	}

	fun show() {
		setupVisibilityTransition()
		isVisible = true
	}

	fun hide() {
		setupVisibilityTransition()
		isVisible = false
	}

	fun showOrHide() {
		setupVisibilityTransition()
		isVisible = !isVisible
	}

	private fun setupVisibilityTransition() {
		if (context.isAnimationsEnabled) {
			val sceneRoot = parentView ?: return
			val transition = Slide()
			transition.addTarget(this)
			TransitionManager.beginDelayedTransition(sceneRoot, transition)
		}
	}

	private fun updateDescription() {
		binding.textViewDescription.text = getFormattedValue(binding.sliderTimer.value)
		binding.textViewDescription.isVisible = true
	}

	fun interface OnVisibilityChangeListener {

		fun onVisibilityChanged(v: View, visibility: Int)
	}
}
