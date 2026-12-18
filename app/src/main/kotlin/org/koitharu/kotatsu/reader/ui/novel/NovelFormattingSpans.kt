package org.koitharu.kotatsu.reader.ui.novel

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.*

internal fun NovelFormatting.applyTo(text: String): CharSequence {
    val ranges = renderRanges(text)
    if (ranges.isEmpty()) return text
    return SpannableStringBuilder(text).apply {
        for (range in ranges) {
            val span = when (range.style) {
                NovelFormatting.Style.BOLD -> StyleSpan(Typeface.BOLD)
                NovelFormatting.Style.ITALIC, NovelFormatting.Style.QUOTE -> StyleSpan(Typeface.ITALIC)
                NovelFormatting.Style.UNDERLINE -> UnderlineSpan()
                NovelFormatting.Style.STRIKE -> StrikethroughSpan()
                NovelFormatting.Style.CODE -> TypefaceSpan("monospace")
                NovelFormatting.Style.LIST -> BulletSpan(12)
                else -> RelativeSizeSpan(when (range.style) {
                    NovelFormatting.Style.H1 -> 1.4f
                    NovelFormatting.Style.H2 -> 1.3f
                    else -> 1.15f
                })
            }
            setSpan(span, range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
