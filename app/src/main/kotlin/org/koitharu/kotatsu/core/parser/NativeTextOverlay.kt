package org.koitharu.kotatsu.core.parser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** MangaTek's page dialogue, in the site's original image pixel coordinates. */
internal object NativeTextOverlay {
    const val PREFIX = "kaisoku-text-v1:"
    const val RENDERED_HEADER = "X-Kaisoku-Text-Rendered"

    internal data class Bubble(
        val text: String,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val angle: Float,
        val color: String,
        val strokeColor: String,
        val fontSize: Float,
        val lineHeight: Float,
        val strokeWidth: Float,
    )

    fun parse(fragment: String): List<Bubble> {
        require(fragment.startsWith(PREFIX) && fragment.length <= 262_144) { "Invalid dialogue payload" }
        val array = JSONArray(fragment.substring(PREFIX.length))
        require(array.length() in 1..128) { "Too many dialogue bubbles" }
        var characters = 0
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            val text = item.getString("text")
            characters += text.length
            require(text.length <= 16_384 && characters <= 65_536) { "Dialogue text is too large" }
            Bubble(
                text = text,
                x = item.number("x", 0f, -65_536f..65_536f),
                y = item.number("y", 0f, -65_536f..65_536f),
                width = item.number("w", 0f, 1f..65_536f),
                height = item.number("h", 0f, 1f..65_536f),
                angle = item.number(if (item.isNull("rotate")) "angle" else "rotate", 0f, -360f..360f),
                color = item.optString("color", "#000000").takeIf { it.length <= 32 } ?: "#000000",
                strokeColor = item.optString("stroke_color", "#ffffff").takeIf { it.length <= 32 } ?: "#ffffff",
                fontSize = item.number("font_size_px", 37.3f, 1f..512f),
                lineHeight = item.number("line_height", 1.1f, 0.5f..4f),
                strokeWidth = item.number("stroke_width_px", 3f, 0f..32f),
            )
        }
    }

    fun draw(bitmap: Bitmap, bubbles: List<Bubble>) {
        val canvas = Canvas(bitmap)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        for (bubble in bubbles) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            if (bubble.text.isBlank()) continue
            require(bubble.x < bitmap.width && bubble.y < bitmap.height &&
                bubble.x + bubble.width > 0 && bubble.y + bubble.height > 0) { "Dialogue is outside the page" }
            paint.color = color(bubble.color, Color.BLACK)
            paint.style = Paint.Style.FILL
            fun layout(size: Float): StaticLayout {
                paint.textSize = size
                return StaticLayout.Builder.obtain(bubble.text, 0, bubble.text.length, paint, bubble.width.toInt())
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
                    .setIncludePad(true)
                    .setLineSpacing(0f, bubble.lineHeight)
                    .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                    .build()
            }
            var fitted = layout(bubble.fontSize)
            if (fitted.height > bubble.height) {
                var low = 1f
                var high = bubble.fontSize
                fitted = layout(low)
                if (fitted.height > bubble.height) throw IOException("Dialogue does not fit its box")
                repeat(10) {
                    val middle = (low + high) / 2f
                    val candidate = layout(middle)
                    if (candidate.height <= bubble.height) {
                        low = middle
                        fitted = candidate
                    } else high = middle
                }
                paint.textSize = low
            }
            val saved = canvas.save()
            try {
                canvas.translate(bubble.x, bubble.y)
                canvas.rotate(bubble.angle)
                canvas.translate(0f, (bubble.height - fitted.height).coerceAtLeast(0f) / 2f)
                if (bubble.strokeWidth > 0) {
                    paint.color = color(bubble.strokeColor, Color.WHITE)
                    paint.style = Paint.Style.FILL_AND_STROKE
                    paint.strokeWidth = bubble.strokeWidth
                    fitted.draw(canvas)
                }
                paint.color = color(bubble.color, Color.BLACK)
                paint.style = Paint.Style.FILL
                paint.strokeWidth = 0f
                fitted.draw(canvas)
            } finally {
                canvas.restoreToCount(saved)
            }
        }
    }

    private fun JSONObject.number(key: String, default: Float, range: ClosedFloatingPointRange<Float>): Float {
        val value = if (isNull(key)) default else getDouble(key).toFloat()
        require(value.isFinite() && value in range) { "Invalid dialogue $key" }
        return value
    }

    private fun color(value: String, fallback: Int): Int = try {
        require(value.length <= 32)
        Color.parseColor(value)
    } catch (_: IllegalArgumentException) {
        fallback
    }
}
