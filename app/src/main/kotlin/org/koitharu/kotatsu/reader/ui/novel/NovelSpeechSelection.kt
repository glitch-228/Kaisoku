package org.koitharu.kotatsu.reader.ui.novel

import android.text.Layout
import java.text.BreakIterator
import java.util.Locale

internal fun Layout.speechOffset(x: Float, y: Float): Int? {
    if (y < 0 || y >= height) return null
    val line = getLineForVertical(y.toInt())
    val start = getLineStart(line)
    val end = getLineVisibleEnd(line)
    if (start >= end || x < getLineLeft(line) || x > getLineRight(line)) return null
    return getOffsetForHorizontal(line, x).coerceIn(start, end - 1).takeUnless { text[it].isWhitespace() }
}

// Keep the rendered character coordinates. Typography and image spacing may change raw offsets.
internal class NovelSpeechSelection(
    val original: String,
    val rendered: String,
    val offset: Int,
) {
    fun fromSentence(locale: Locale): String {
        if (offset !in rendered.indices) return ""
        val start = rendered.lastIndexOf('\n', offset - 1) + 1
        val end = rendered.indexOf('\n', offset).takeIf { it >= 0 } ?: rendered.length
        val iterator = BreakIterator.getSentenceInstance(locale)
        iterator.setText(rendered.substring(start, end))
        val boundary = iterator.preceding(offset - start + 1).coerceAtLeast(0)
        return rendered.substring(start + boundary).trimStart()
    }
}
