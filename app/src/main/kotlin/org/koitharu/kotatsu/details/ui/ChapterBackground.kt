package org.koitharu.kotatsu.details.ui

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnLayout
import androidx.core.view.ancestors
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import coil3.Image
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.google.android.material.color.MaterialColors
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.QuantizerWsmeans
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.archive.ArchiveAccess
import org.koitharu.kotatsu.core.archive.ArchiveDisplaySession
import org.koitharu.kotatsu.core.archive.ArchivePrivacy
import org.koitharu.kotatsu.image.ui.CoverImageView
import org.koitharu.kotatsu.parsers.model.Manga
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

interface ChapterBackgroundOwner {
    fun attachChapterBackground(list: RecyclerView, firstItem: Int = 0): Closeable
}

/** Fixed-size palette; decorations draw only visible bands over the virtual list extent. */
internal class ChapterBackground(
    private val cover: CoverImageView,
    private val owner: LifecycleOwner,
    private val panel: View? = null,
    manga: () -> Manga?,
) : Closeable, ImageRequest.Listener, SharedPreferences.OnSharedPreferenceChangeListener {
    private val preferences = PreferenceManager.getDefaultSharedPreferences(cover.context)
    private val decorations = mutableListOf<Pair<RecyclerView, ChapterGradientDecoration>>()
    private var image: Image? = null
    private var job: Job? = null
    private var generation = 0
    private var closed = false
    private val originalPanelTint = panel?.backgroundTintList
    private var panelColor: Int? = null
    private val retired = AtomicBoolean()
    private val session = ArchiveDisplaySession(ArchiveAccess.sessions,
        { listOfNotNull(ArchivePrivacy.file(manga())) }) {
        retired.set(true)
        Handler(Looper.getMainLooper()).post { reset() }
    }
    private var colors = fallback()

    init {
        cover.addImageRequestListener(this)
        preferences.registerOnSharedPreferenceChangeListener(this)
        panel?.doOnLayout { tintPanel(if (enabled()) colors.first() else null) }
    }

    fun attach(list: RecyclerView, firstItem: Int): Closeable {
        val decoration = ChapterGradientDecoration(firstItem)
        if (panel != null && list.ancestors.any { it === panel }) {
            decoration.onTopColorChanged = ::tintPanel
        }
        decorations += list to decoration
        // Selection backgrounds and dividers must remain visible over the chapter palette.
        list.addItemDecoration(decoration, 0)
        decoration.colors = if (enabled()) colors else null
        return Closeable {
            decoration.onTopColorChanged = null
            list.removeItemDecoration(decoration)
            decorations.removeAll { it.second === decoration }
            tintPanel(if (enabled()) colors.first() else null)
        }
    }

    private fun enabled() = !closed && !retired.get() &&
        preferences.getString(KEY, "COVER") == "GRADIENT"

    override fun onStart(request: ImageRequest) { reset() }
    override fun onSuccess(request: ImageRequest, result: SuccessResult) {
        if (closed || retired.get()) return
        image = result.image
        derive()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == KEY) { publish(); derive() }
    }

    private fun reset() {
        generation++
        job?.cancel()
        job = null
        image = null
        colors = fallback()
        publish()
    }

    @SuppressLint("RestrictedApi")
    private fun fallback(): IntArray {
        val surface = MaterialColors.getColor(cover, com.google.android.material.R.attr.colorSurface)
        val accent = MaterialColors.getColor(cover, com.google.android.material.R.attr.colorSecondaryContainer)
        return tonalStops(Hct.fromInt(accent), Hct.fromInt(surface), isDarkSurface(surface))
    }

    @SuppressLint("RestrictedApi")
    private fun derive() {
        job?.cancel()
        val input = image ?: return
        if (!enabled()) return
        val token = ++generation
        val surface = MaterialColors.getColor(cover, com.google.android.material.R.attr.colorSurface)
        val dark = isDarkSurface(surface)
        val missingCoverColors = colors
        job = owner.lifecycleScope.launch {
            val palette = try { withContext(Dispatchers.Default) {
                val ratio = (96f / maxOf(input.width, input.height, 1)).coerceAtMost(1f)
                val sample = input.toBitmap((input.width * ratio).toInt().coerceIn(1, 96),
                    (input.height * ratio).toInt().coerceIn(1, 96))
                val pixels = IntArray(sample.width * sample.height)
                sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
                coverGradientColors(pixels, surface, dark)
            } } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { missingCoverColors }
            if (!closed && !retired.get() && token == generation && enabled()) {
                colors = palette
                publish()
            }
        }
    }

    private fun publish() {
        tintPanel(if (enabled()) colors.first() else null)
        for ((view, decoration) in decorations) {
            decoration.colors = if (enabled()) colors else null
            view.invalidate()
        }
    }

    private fun tintPanel(color: Int?) {
        val view = panel ?: return
        if (panelColor == color) return
        panelColor = color
        // Tint the existing Material surface so its corners, elevation and sheet motion remain native.
        view.backgroundTintList = color?.let(ColorStateList::valueOf) ?: originalPanelTint
    }

    override fun close() {
        closed = true
        reset()
        session.close()
        cover.removeImageRequestListener(this)
        preferences.unregisterOnSharedPreferenceChangeListener(this)
        decorations.forEach { (view, decoration) ->
            decoration.onTopColorChanged = null
            view.removeItemDecoration(decoration)
        }
        decorations.clear()
    }

    companion object { const val KEY = "details_chapter_background" }
}

/** No scroll-bar estimates, whole-list measurements, per-frame allocations or tall bitmaps. */
internal class ChapterGradientDecoration(private val firstItem: Int) : RecyclerView.ItemDecoration() {
    private val paint = Paint(Paint.DITHER_FLAG)
    private val transform = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    private val matrix = Matrix()
    private val bounds = Rect()
    var onTopColorChanged: ((Int?) -> Unit)? = null
    private var topColorReported = false
    var colors: IntArray? = null
        set(value) {
            field = value
            paint.shader = value?.let { LinearGradient(0f, 0f, 0f, 1f, it, null, Shader.TileMode.CLAMP) }
            onTopColorChanged?.invoke(value?.first())
        }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        if (paint.shader == null) return
        topColorReported = false
        val count = (state.itemCount - firstItem).coerceAtLeast(1)
        var top = 0f
        var start = -1
        var lastPosition = -1
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child) - firstItem
            if (position < 0) continue
            parent.getDecoratedBoundsWithMargins(child, bounds)
            val nextTop = bounds.top + child.translationY
            if (start >= 0 && nextTop > top) {
                band(canvas, parent, top, nextTop, start.toFloat() / count, position.toFloat() / count)
                start = position
                top = nextTop
            } else if (start < 0) {
                start = position
                top = nextTop
            }
            lastPosition = position
        }
        if (start >= 0) {
            val bottom = maxOf(bounds.bottom.toFloat(), top + 1)
            band(canvas, parent, top, bottom, start.toFloat() / count,
                (lastPosition + 1).toFloat() / count)
            if (bottom < parent.height) {
                // Continue the final tone through padding/empty space below the last row.
                val end = (lastPosition + 1).toFloat() / count
                band(canvas, parent, bottom, parent.height.toFloat(), end, end)
            }
        }
    }

    private fun band(canvas: Canvas, parent: RecyclerView, top: Float, bottom: Float, start: Float, end: Float) {
        if (bottom <= top || parent.width == 0) return
        if (!topColorReported && bottom > 0 && onTopColorChanged != null) {
            topColorReported = true
            val stops = checkNotNull(colors)
            val phase = (start + (end - start) * (maxOf(0f, top) - top) / (bottom - top)).coerceIn(0f, 1f)
            val position = phase * stops.lastIndex
            val index = position.toInt().coerceAtMost(stops.lastIndex - 1)
            onTopColorChanged?.invoke(ColorUtils.blendARGB(stops[index], stops[index + 1], position - index))
        }
        // Map each visible band into one vertical gradient spanning the full list.
        // Adjacent bands meet at the same color despite variable row heights or a grid.
        val height = if (end > start) (bottom - top) / (end - start) else 1f
        transform[4] = height
        transform[5] = top - height * start
        matrix.setValues(transform)
        paint.shader.setLocalMatrix(matrix)
        canvas.drawRect(0f, maxOf(0f, top), parent.width.toFloat(), minOf(parent.height.toFloat(), bottom), paint)
    }
}

/** Exact header location remains stable as short chapter rows replace the tall metadata row. */
internal class DetailsBackdropScroll(
    private val image: View,
    private val scrim: View,
    private val metadata: View,
    private val list: RecyclerView?,
) : RecyclerView.OnScrollListener(), View.OnLayoutChangeListener, Closeable {
    private var closed = false
    private var nestedOffset = 0
    init {
        list?.addOnScrollListener(this)
        metadata.addOnLayoutChangeListener(this)
        image.doOnLayout { update() }
    }
    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = update()
    override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) = update()
    fun update(scrollY: Int? = null) {
        if (closed) return
        if (scrollY != null) nestedOffset = scrollY
        val extent = (metadata.height.takeIf { it > 0 } ?: image.height).coerceAtLeast(1).toFloat()
        val offset = if (list == null) nestedOffset.toFloat()
            else if (metadata.parent === list) (list.paddingTop - metadata.top).coerceAtLeast(0).toFloat()
            else extent * 2
        val phase = (offset / extent).coerceIn(0f, 1f)
        image.translationY = -image.height * .2f * phase
        image.alpha = 1f - phase
        // Keep the theme scrim fixed and full-window; moving it exposed an abrupt bare surface.
        scrim.translationY = 0f
    }
    override fun close() {
        closed = true
        list?.removeOnScrollListener(this)
        metadata.removeOnLayoutChangeListener(this)
    }
}

@SuppressLint("RestrictedApi")
internal fun coverGradientColors(pixels: IntArray, surface: Int, dark: Boolean): IntArray {
    val count = pixels.count { Color.alpha(it) >= 192 }
    val opaque = if (count == pixels.size) pixels else IntArray(count).also { result ->
        var index = 0
        for (pixel in pixels) if (Color.alpha(pixel) >= 192) result[index++] = pixel
    }
    if (opaque.isEmpty()) return tonalStops(Hct.fromInt(surface), Hct.fromInt(surface), dark)
    // Seed from populated color bins. Wu's initial boxes can collapse distinct
    // flat artwork colors before refinement, leaving the gradient nearly monochrome.
    val bins = IntArray(4096)
    for (pixel in opaque) {
        val index = ((Color.red(pixel) shr 4) shl 8) or
            ((Color.green(pixel) shr 4) shl 4) or (Color.blue(pixel) shr 4)
        bins[index]++
    }
    val seeds = bins.indices.filter { bins[it] > 0 }.sortedByDescending { bins[it] }.take(16).map { index ->
        Color.rgb(((index shr 8) shl 4) + 8, (((index shr 4) and 15) shl 4) + 8,
            ((index and 15) shl 4) + 8)
    }.toIntArray()
    val swatches = QuantizerWsmeans.quantize(opaque, seeds, seeds.size)
        .entries.sortedByDescending { it.value }
    val dominant = swatches.firstOrNull()
    val minimumPopulation = (dominant?.value ?: 0) * .06
    val candidates = swatches.takeWhile { it.value >= minimumPopulation }.map { Hct.fromInt(it.key) }
    val primary = candidates.firstOrNull { it.chroma >= 12 } ?: Hct.fromInt(dominant?.key ?: surface)
    val secondary = candidates.firstOrNull {
        val difference = abs(it.hue - primary.hue)
        it.chroma >= 12 && minOf(difference, 360 - difference) >= 32
    } ?: primary
    return tonalStops(primary, secondary, dark)
}

private fun isDarkSurface(surface: Int) = ColorUtils.calculateLuminance(surface) < .18

@SuppressLint("RestrictedApi")
private fun tonalStops(primary: Hct, secondary: Hct, dark: Boolean): IntArray {
    // Lift one edge into the midtones and reserve the deeper tones for the opposite
    // edge. Very pale or grayscale covers keep their own neutral character.
    fun tone(seed: Hct, shade: Double, chroma: Double) =
        Hct.from(seed.hue, seed.chroma.coerceAtMost(chroma), shade).toInt()
    return if (dark) intArrayOf(
        tone(primary, 36.0, 40.0), tone(primary, 8.0, 20.0),
        tone(secondary, 36.0, 38.0), tone(secondary, 4.0, 18.0),
    ) else intArrayOf(
        tone(primary, 78.0, 38.0), tone(primary, 97.0, 14.0),
        tone(secondary, 80.0, 34.0), tone(secondary, 98.0, 12.0),
    )
}
