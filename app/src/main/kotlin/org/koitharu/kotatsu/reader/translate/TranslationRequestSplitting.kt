package org.koitharu.kotatsu.reader.translate

import kotlin.math.sqrt
import java.text.BreakIterator
import java.util.Locale

/** Bounded request plans; zero keeps each provider's existing automatic policy. */
internal object TranslationRequestSplitting {
    const val MAX_PARTS = 20
    private const val MAX_TEXT_CHARS = 64_000
    private const val GOOGLE_TEXT_CHARS = 5_000

    data class Tile(val y0: Int, val y1: Int)
    data class ImageSize(val width: Int, val height: Int)

    fun textParts(text: String, requested: Int, google: Boolean = false): List<NovelTextTranslation.Part> {
        if (requested <= 0) return NovelTextTranslation.parts(text)
        // Local image references remain separate and never reach a provider. Extremely long input
        // still needs bounded requests even when the requested number is one.
        val result = NovelTextTranslation.parts(text, if (google) GOOGLE_TEXT_CHARS else MAX_TEXT_CHARS).toMutableList()
        val target = requested.coerceIn(1, MAX_PARTS)
        val indivisible = HashSet<String>()
        while (result.count { it.translate } < target) {
            val index = result.indices.filter {
                result[it].translate && result[it].text !in indivisible &&
                    result[it].text.length > Character.charCount(result[it].text.codePointAt(0))
            }
                .maxByOrNull { result[it].text.length } ?: break
            val value = result[index].text
            var split = value.length / 2
            val radius = value.length / 4
            val whitespace = (split - radius..split + radius).filter { it > 0 && it < value.lastIndex && value[it].isWhitespace() }
                .minByOrNull { kotlin.math.abs(it - split) }
            if (whitespace != null) split = whitespace
            else if (value[split].isLowSurrogate() && value[split - 1].isHighSurrogate()) split--
            // A two-code-unit scalar cannot be divided; the code-point check above excludes it.
            if (split == 0) split = Character.charCount(value.codePointAt(0))
            val characters = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(value) }
            if (!characters.isBoundary(split)) {
                split = characters.preceding(split).takeIf { it > 0 } ?: characters.following(split)
            }
            if (split <= 0 || split >= value.length) {
                indivisible += value
                continue
            }
            val left = value.substring(0, split).trimEnd()
            val right = value.substring(split).trimStart()
            if (left.isEmpty() || right.isEmpty()) break
            val separator = value.substring(left.length, value.length - right.length)
            result.removeAt(index)
            result.addAll(index, buildList {
                add(NovelTextTranslation.Part(left, true))
                if (separator.isNotEmpty()) add(NovelTextTranslation.Part(separator, false))
                add(NovelTextTranslation.Part(right, true))
            })
        }
        return result
    }

    fun imageTiles(height: Int, automatic: Int, requested: Int, overlapFraction: Float): List<Tile> {
        require(height > 0)
        val count = (if (requested <= 0) automatic else requested.coerceIn(1, MAX_PARTS)).coerceIn(1, height)
        val step = height / count
        val overlap = (step * overlapFraction).toInt()
        return (0 until count).map { index ->
            Tile(
                (index * step - overlap).coerceAtLeast(0),
                if (index == count - 1) height else ((index + 1) * step + overlap).coerceAtMost(height),
            )
        }
    }

    /** A manual single-part tall page must not allocate an unbounded scaled upload bitmap. */
    fun imageSize(width: Int, height: Int, targetWidth: Int): ImageSize {
        require(width > 0 && height > 0 && targetWidth > 0)
        val scale = minOf(
            1.0, targetWidth.toDouble() / width, 8192.0 / height,
            sqrt(8_388_608.0 / (width.toDouble() * height)),
        )
        return ImageSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
    }
}
