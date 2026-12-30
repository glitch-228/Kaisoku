package org.koitharu.kotatsu.reader.ui.pager.webtoon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import org.koitharu.kotatsu.reader.ui.pager.displaySourceWidth
import org.koitharu.kotatsu.reader.ui.pager.displaySourceHeight
import android.graphics.PointF
import android.util.AttributeSet
import androidx.core.view.ancestors
import androidx.recyclerview.widget.RecyclerView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import org.koitharu.kotatsu.core.util.ext.resolveDp
import kotlin.math.roundToInt

class WebtoonImageView @JvmOverloads constructor(
	context: Context,
	attr: AttributeSet? = null,
) : SubsamplingScaleImageView(context, attr) {

	private val ct = PointF()

	private var scrollPos = 0
	private var placeholderSize: WebtoonImageSize? = null
	private var useCompactPlaceholder = false
	private var debugPaint: Paint? = null

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		if (isDebugDrawingEnabled) {
			drawDebug(canvas)
		}
	}

	fun scrollBy(delta: Int) {
		val maxScroll = getScrollRange()
		if (maxScroll == 0) {
			return
		}
		val newScroll = scrollPos + delta
		scrollToInternal(newScroll.coerceIn(0, maxScroll))
	}

	fun scrollTo(y: Int) {
		val maxScroll = getScrollRange()
		if (maxScroll == 0) {
			scrollToInternal(0)
			return
		}
		scrollToInternal(y.coerceIn(0, maxScroll))
	}

	fun getScroll() = scrollPos

	internal fun setPlaceholderSize(size: WebtoonImageSize?) {
		if (placeholderSize != size) {
			placeholderSize = size
			if (!isReady) {
				requestLayout()
			}
		}
	}

	internal fun setCompactPlaceholderEnabled(enabled: Boolean) {
		if (useCompactPlaceholder != enabled) {
			useCompactPlaceholder = enabled
			if (!isReady && placeholderSize == null) {
				requestLayout()
			}
		}
	}

	fun getScrollRange(): Int {
		if (!isReady) {
			return 0
		}
		return calculateScaledPageScrollRange(displaySourceWidth, displaySourceHeight, width, height)
	}

	override fun recycle() {
		scrollPos = 0
		placeholderSize = null
		useCompactPlaceholder = false
		super.recycle()
	}

	override fun getSuggestedMinimumHeight(): Int {
		var desiredHeight = super.getSuggestedMinimumHeight()
		if (displaySourceHeight == 0 && placeholderSize == null) {
			val unresolvedHeight = unresolvedPageHeight()
			if (desiredHeight < unresolvedHeight) {
				desiredHeight = unresolvedHeight
			}
		}
		return desiredHeight
	}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		val widthSpecMode = MeasureSpec.getMode(widthMeasureSpec)
		val heightSpecMode = MeasureSpec.getMode(heightMeasureSpec)
		val parentWidth = MeasureSpec.getSize(widthMeasureSpec)
		val parentHeight = MeasureSpec.getSize(heightMeasureSpec)
		val viewportHeight = parentHeight()
		val maximumHeight = minOf(
			viewportHeight.takeIf { it > 0 } ?: Int.MAX_VALUE,
			if (heightSpecMode == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else parentHeight,
		)
		val resizeWidth = widthSpecMode != MeasureSpec.EXACTLY
		val resizeHeight = heightSpecMode != MeasureSpec.EXACTLY
		var desiredWidth = parentWidth
		val sourceWidth = displaySourceWidth.takeIf { it > 0 } ?: placeholderSize?.width ?: 0
		val sourceHeight = displaySourceHeight.takeIf { it > 0 } ?: placeholderSize?.height ?: 0
		var desiredHeight = if (sourceWidth > 0 && sourceHeight > 0) {
			parentHeight
		} else {
			unresolvedPageHeight()
		}
		if (sourceWidth > 0 && sourceHeight > 0) {
			if (resizeWidth && resizeHeight) {
				desiredWidth = sourceWidth
				desiredHeight = sourceHeight
			} else if (resizeHeight) {
				desiredHeight = calculateScaledPageHeight(
					sourceWidth,
					sourceHeight,
					desiredWidth,
					maximumHeight,
				)
			} else if (resizeWidth) {
				desiredWidth = (sourceWidth.toDouble() / sourceHeight.toDouble() * desiredHeight).toInt()
			}
		}
		desiredWidth = desiredWidth.coerceAtLeast(suggestedMinimumWidth)
		desiredHeight = desiredHeight.coerceAtLeast(suggestedMinimumHeight)
		// A page is never taller than the viewport - it scrolls internally instead - but only cap
		// when the viewport height is actually known. parentHeight() is 0 whenever this view is
		// measured without a RecyclerView above it (detached, or before being attached), and capping
		// to that collapses the page to zero height, which reads as two pages running into each other.
		if (viewportHeight > 0) {
			desiredHeight = desiredHeight.coerceAtMost(viewportHeight)
		}
		setMeasuredDimension(desiredWidth, desiredHeight)
	}

	override fun onDownSamplingChanged() {
		super.onDownSamplingChanged()
		if (isReady) {
			val savedScroll = scrollPos
			adjustScale()
			// Re-apply saved scroll to prevent position loss during downsampling change
			scrollToInternal(savedScroll.coerceIn(0, getScrollRange().coerceAtLeast(0)))
			// Do NOT call onImageEventListener.onReady() here — that triggers
			// WebtoonHolder.onReady() which overrides the scroll we just restored
		}
	}

	override fun onReady() {
		super.onReady()
		adjustScale()
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		super.onSizeChanged(w, h, oldw, oldh)
		if (w > 0 && h > 0 && isReady) {
			// A narrower page or taller viewport can reduce the internal scroll range. Normalize
			// here so the next gesture cannot report that correction as opposite scroll consumption.
			scrollToInternal(scrollPos.coerceIn(0, getScrollRange()))
		}
	}

	/**
	 * [getScrollRange] reports `0` both for an image shorter than the view and for one that has not
	 * been decoded yet, and callers cannot tell those apart. Without this guard the second case
	 * divides by `displaySourceWidth == 0`: float division yields `Infinity` rather than throwing, so `minScale`
	 * and `maxScale` both become infinite, and SSIV clamps the image to that scale as soon as it does
	 * decode - the page then renders as a hugely magnified crop, silently and only in webtoon mode.
	 */
	private fun canScale(): Boolean = isReady && displaySourceWidth > 0 && displaySourceHeight > 0 && width > 0

	private fun scrollToInternal(pos: Int) {
		if (!canScale()) {
			scrollPos = 0
			return
		}
		minScale = width / displaySourceWidth.toFloat()
		maxScale = minScale * DEFAULT_MAX_SCALE_MULTIPLIER
		scrollPos = pos
		ct.set(displaySourceWidth / 2f, (height / 2f + pos.toFloat()) / minScale)
		setScaleAndCenter(minScale, ct)
	}

	internal fun adjustScale() {
		if (!canScale()) {
			return
		}
		minScale = width / displaySourceWidth.toFloat()
		maxScale = minScale * DEFAULT_MAX_SCALE_MULTIPLIER
		minimumScaleType = SCALE_TYPE_CUSTOM
		requestLayout()
	}

	private fun parentHeight(): Int {
		return ancestors.firstNotNullOfOrNull { it as? RecyclerView }?.height ?: 0
	}

	private fun unresolvedPageHeight(): Int = calculateUnresolvedPageHeight(
		viewportHeight = parentHeight(),
		compactHeight = context.resources.resolveDp(COMPACT_ERROR_HEIGHT_DP).roundToInt(),
		useCompactHeight = useCompactPlaceholder,
	)

	private fun drawDebug(canvas: Canvas) {
		val paint = debugPaint ?: Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = android.graphics.Color.RED
			strokeWidth = context.resources.resolveDp(2f)
			textAlign = Paint.Align.LEFT
			textSize = context.resources.resolveDp(14f)
			debugPaint = this
		}
		paint.style = Paint.Style.STROKE
		canvas.drawRect(1f, 1f, width.toFloat() - 1f, height.toFloat() - 1f, paint)
		paint.style = Paint.Style.FILL
		canvas.drawText("${getScroll()} / ${getScrollRange()}", 100f, 100f, paint)
	}

	private companion object {
		const val DEFAULT_MAX_SCALE_MULTIPLIER = 2f
		const val COMPACT_ERROR_HEIGHT_DP = 320f
	}
}
