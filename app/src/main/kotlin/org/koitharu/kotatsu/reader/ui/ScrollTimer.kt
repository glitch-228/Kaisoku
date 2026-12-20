package org.koitharu.kotatsu.reader.ui

import android.content.res.Resources
import android.os.SystemClock
import android.view.MotionEvent
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.util.ext.resolveDp
import kotlin.math.roundToLong

private const val MAX_SWITCH_DELAY = 10_000L
private const val MIN_SWITCH_DELAY = 300L
private const val INTERACTION_SKIP_MS = 2_000L
private const val BASE_SCROLL_DELAY_MS = 32f
private const val SPEED_FACTOR_CHANGE_PER_SEC = 0.65f
private const val HOLD_THRESHOLD_MS = 250L

class ScrollTimer @AssistedInject constructor(
	@Assisted resources: Resources,
	@Assisted private val listener: ReaderControlDelegate.OnInteractionListener,
	@Assisted lifecycleOwner: LifecycleOwner,
	settings: AppSettings,
) {

	private val lifecycle = lifecycleOwner.lifecycle
	private val coroutineScope = lifecycleOwner.lifecycleScope
    var onVelocityChanged: ((Float) -> Unit)? = null
    private var lastVelocity = 0f
    private fun reportVelocity(velocity: Float) {
        if (lastVelocity == velocity) return
        lastVelocity = velocity
        onVelocityChanged?.invoke(velocity)
    }

	private var job: Job? = null
	private var scrollSpeedMultiplier: Float = MIN_MULTIPLIER
	var pageSwitchDelay: Long = 100L
		private set
	private var resumeAt = 0L
	private val isTouchDown = MutableStateFlow(false)
	private val isRunning = MutableStateFlow(false)
	private val isBoost = MutableStateFlow(false)
	private val scrollDelta = resources.resolveDp(1)
	private val baseScrollSpeedPxPerSec = (scrollDelta * 1000f) / BASE_SCROLL_DELAY_MS
	private val touchSlopPx = resources.resolveDp(8).toFloat()

	// "Hold to speed up" (opt-in). While the finger is held still past HOLD_THRESHOLD_MS the
	// autoscroll speed is multiplied by boostMultiplier instead of pausing. Updated from settings.
	@Volatile
	private var holdBoostEnabled = settings.isReaderAutoscrollHoldBoostEnabled
	@Volatile
	private var boostMultiplier = settings.readerAutoscrollBoostMultiplier
	@Volatile
	private var downAtMs = 0L
	private var downX = 0f
	private var downY = 0f
	@Volatile
	private var movedBeyondSlop = false
	private var holdDirection = 0

	fun startHold(direction: Int) {
		if (direction == 0 || !listener.isReaderResumed() || movedBeyondSlop) return
		holdDirection = direction.coerceIn(-1, 1)
		restartJob()
	}

	fun stopHold() {
		if (holdDirection == 0) return
		holdDirection = 0
		restartJob()
	}

	val isActive: StateFlow<Boolean>
		get() = isRunning

	val isBoosting: StateFlow<Boolean>
		get() = isBoost

	val boostMultiplierValue: Float
		get() = boostMultiplier

	init {
		// Seed synchronously: the flow below delivers on another dispatcher, and until it does the
		// multiplier stays at its minimum — restored controls re-arm the timer during layout before
		// any flow emission. Mirrors the page-delay seeding contract.
		onSpeedChanged(settings.readerAutoscrollSpeed)
		// Register once. Only the automatic timer survives a pause, never a held gesture.
		lifecycle.addObserver(object : DefaultLifecycleObserver {
			override fun onResume(owner: LifecycleOwner) {
				restartJob()
			}

			override fun onPause(owner: LifecycleOwner) {
				holdDirection = 0
				clearTouch()
				stopJob()
			}
		})
		settings.observeAsFlow(AppSettings.KEY_READER_AUTOSCROLL_SPEED) {
			readerAutoscrollSpeed
		}.flowOn(Dispatchers.Default)
			.onEach {
				onSpeedChanged(it)
			}.launchIn(coroutineScope)
		settings.observeAsFlow(AppSettings.KEY_READER_AUTOSCROLL_HOLD) {
			isReaderAutoscrollHoldBoostEnabled
		}.flowOn(Dispatchers.Default)
			.onEach {
				holdBoostEnabled = it
			}.launchIn(coroutineScope)
		settings.observeAsFlow(AppSettings.KEY_READER_AUTOSCROLL_BOOST) {
			readerAutoscrollBoostMultiplier
		}.flowOn(Dispatchers.Default)
			.onEach {
				boostMultiplier = it
			}.launchIn(coroutineScope)
	}

	fun setActive(value: Boolean) {
		if (isRunning.value != value) {
			isRunning.value = value
			restartJob()
		}
	}

	fun onUserInteraction() {
		resumeAt = SystemClock.elapsedRealtime() + INTERACTION_SKIP_MS
	}

	fun onTouchEvent(event: MotionEvent) {
		when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				downAtMs = SystemClock.elapsedRealtime()
				downX = event.x
				downY = event.y
				movedBeyondSlop = false
				isTouchDown.value = true
			}

			// A second pointer (pinch/zoom) is not a hold: cancel any pending boost.
			MotionEvent.ACTION_POINTER_DOWN -> {
				movedBeyondSlop = true
				stopHold()
			}

			MotionEvent.ACTION_MOVE -> {
				if (!movedBeyondSlop) {
					val dx = event.x - downX
					val dy = event.y - downY
					if (dx * dx + dy * dy > touchSlopPx * touchSlopPx) {
						movedBeyondSlop = true
						stopHold()
					}
				}
			}

			MotionEvent.ACTION_UP,
			MotionEvent.ACTION_CANCEL -> {
				clearTouch()
				stopHold()
			}
		}
	}

	private fun clearTouch() {
		isTouchDown.value = false
		movedBeyondSlop = false
	}

	// A boost engages only when enabled and the finger is held still past the threshold; any drag
	// (movedBeyondSlop) or pinch keeps the existing pause behaviour instead.
	fun isBoostActive(): Boolean {
		return isRunning.value && holdBoostEnabled &&
			isTouchDown.value &&
			!movedBeyondSlop &&
			SystemClock.elapsedRealtime() - downAtMs >= HOLD_THRESHOLD_MS
	}

	internal fun previewBoost(multiplier: Float) {
		boostMultiplier = multiplier
	}

	internal fun onSpeedChanged(speed: Float) {
		scrollSpeedMultiplier = speedToMultiplier(speed)
		pageSwitchDelay = delayForSpeed(speed)
	}

	private fun stopJob() {
		job?.cancel()
		job = null
		isBoost.value = false
		reportVelocity(0f)
	}

	private fun restartJob() {
		stopJob()
		resumeAt = 0L
		if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
		if (isRunning.value || holdDirection != 0) {
			job = coroutineScope.launch { runTimer() }
		}
	}

	private suspend fun runTimer() = kotlinx.coroutines.coroutineScope {
		val clock = PageClock()
		var scrollAccumulator = 0f
		var speedFactor = 1f
		var lastTick = SystemClock.elapsedRealtime()
		while (isActive) {
			awaitFrame()
			val now = SystemClock.elapsedRealtime()
			val elapsed = (now - lastTick).coerceIn(0L, 64L)
			lastTick = now
			if (!listener.isReaderResumed()) {
				reportVelocity(0f)
				isBoost.value = false
				continue
			}
			val holding = holdDirection != 0
			val direction = if (holding) holdDirection else 1
			val boosting = !holding && isBoostActive()
			isBoost.value = boosting
			val step = SPEED_FACTOR_CHANGE_PER_SEC * elapsed / 1000f
			speedFactor = when {
				boosting -> 1f
				!holding && isPaused() -> (speedFactor - step).coerceAtLeast(0f)
				else -> (speedFactor + step).coerceAtMost(1f)
			}
			if (speedFactor == 0f) {
				reportVelocity(0f)
				delayUntilResumed()
				lastTick = SystemClock.elapsedRealtime()
				continue
			}
			val boost = if (boosting) boostMultiplier else 1f
			val speed = if (holding) scrollSpeedMultiplier.coerceAtLeast(2f) else scrollSpeedMultiplier
			val velocity = baseScrollSpeedPxPerSec * speed * speedFactor * boost
			reportVelocity(velocity)
			scrollAccumulator += velocity * elapsed / 1000f
			val pixels = scrollAccumulator.toInt()
			scrollAccumulator -= pixels
			// Count time even on subpixel frames. A successful scroll resets the page clock.
			val scrolled = pixels > 0 && listener.scrollBy(pixels * direction, false)
			val interval = if (holding) pageSwitchDelay.coerceAtMost(800L) else pageSwitchDelay
			if (clock.advance(elapsed, interval, boost, speedFactor, scrolled, pixels > 0)) {
				listener.switchPageBy(direction)
			}
		}
	}

	private fun isPaused(): Boolean {
		return isTouchDown.value || resumeAt > SystemClock.elapsedRealtime()
	}

	private suspend fun delayUntilResumed() {
		while (isPaused() && !isBoostActive()) {
			val now = SystemClock.elapsedRealtime()
			if (!isTouchDown.value) {
				withTimeoutOrNull(resumeAt - now) { isTouchDown.first { it } }
			} else if (holdBoostEnabled && !movedBeyondSlop) {
				withTimeoutOrNull(HOLD_THRESHOLD_MS - (now - downAtMs)) { isTouchDown.first { !it } }
			} else {
				isTouchDown.first { !it }
			}
		}
	}

	@AssistedFactory
	interface Factory {

		fun create(
			resources: Resources,
			lifecycleOwner: LifecycleOwner,
			listener: ReaderControlDelegate.OnInteractionListener,
		): ScrollTimer
	}

	companion object {

		private const val MIN_MULTIPLIER = 0.1f
		private const val MAX_MULTIPLIER = 10.0f

		fun delayForSpeed(speed: Float): Long = (MAX_SWITCH_DELAY / speedToMultiplier(speed))
			.roundToLong().coerceIn(MIN_SWITCH_DELAY, MAX_SWITCH_DELAY)

		fun speedToMultiplier(speed: Float): Float {
			return (MIN_MULTIPLIER + (MAX_MULTIPLIER - MIN_MULTIPLIER) * speed.coerceIn(0f, 1f))
				.coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER)
		}
	}
}

internal class PageClock {
	private var fraction = 0.0

	fun advance(elapsed: Long, interval: Long, boost: Float, speedFactor: Float, scrolled: Boolean, canTurn: Boolean): Boolean {
		if (scrolled) {
			fraction = 0.0
			return false
		}
		fraction += elapsed * speedFactor.toDouble() / (interval / boost).coerceAtLeast(MIN_SWITCH_DELAY.toFloat())
		if (!canTurn || fraction < 1.0) return false
		fraction -= 1.0
		return true
	}
}
