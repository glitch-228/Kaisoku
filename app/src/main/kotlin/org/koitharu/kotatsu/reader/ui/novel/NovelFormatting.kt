package org.koitharu.kotatsu.reader.ui.novel

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeVisitor
import java.security.MessageDigest
import java.util.IdentityHashMap

/** Style metadata only. The reader, selection, progress and speech retain the same plain text. */
data class NovelFormatting(val digest: String, val ranges: List<Range>) {
    enum class Style { BOLD, ITALIC, UNDERLINE, STRIKE, CODE, QUOTE, LIST, H1, H2, H3, H4, H5, H6 }
    data class Range(val start: Int, val end: Int, val style: Style)

    fun renderRanges(text: String): List<Range> {
        if (ranges.isEmpty() || text.length > MAX_TEXT) return emptyList()
        val canonical = canonical(text)
        if (hash(canonical.first) != digest) return emptyList()
        val positions = canonical.second
        return ranges.mapNotNull { range ->
            if (range.start !in positions.indices || range.end !in 1..positions.size || range.end <= range.start) null
            else range.copy(start = positions[range.start], end = positions[range.end - 1] + 1)
        }
    }

    companion object {
        val EMPTY = NovelFormatting("", emptyList())
        private const val MAX_TEXT = 2 * 1024 * 1024
        private const val MAX_RANGES = 2_000
        // Neither the URL in an illustration marker nor a layout placeholder is prose.
        private val images = Regex("""📷\s*\[图片:.*?]|\[(?:IMAGE_PLACEHOLDER|INLINE_IMAGE)_\d+]""")

        fun fromHtml(html: String, plainText: String): NovelFormatting {
            if (html.length > MAX_TEXT || plainText.length > MAX_TEXT) return EMPTY
            val root = Jsoup.parseBodyFragment(html).body()
            root.select("script,style,noscript,iframe,object,form").remove()
            val text = StringBuilder()
            val ranges = ArrayList<Range>()
            val starts = IdentityHashMap<Node, Pair<Int, Style>>()
            var overflow = false
            root.traverse(object : NodeVisitor {
                override fun head(node: Node, depth: Int) {
                    if (overflow) return
                    if (node is TextNode) {
                        node.wholeText.forEach { if (!it.isWhitespace() && it != '\u00a0') text.append(it) }
                    } else if (node is Element) {
                        val style = when (node.normalName()) {
                            "strong", "b" -> Style.BOLD
                            "em", "i" -> Style.ITALIC
                            "u" -> Style.UNDERLINE
                            "s", "strike", "del" -> Style.STRIKE
                            "code", "pre" -> Style.CODE
                            "blockquote" -> Style.QUOTE
                            "li" -> Style.LIST
                            "h1" -> Style.H1
                            "h2" -> Style.H2
                            "h3" -> Style.H3
                            "h4" -> Style.H4
                            "h5" -> Style.H5
                            "h6" -> Style.H6
                            else -> null
                        }
                        if (style != null) starts[node] = text.length to style
                    }
                    if (starts.size + ranges.size > MAX_RANGES || text.length > MAX_TEXT) overflow = true
                }
                override fun tail(node: Node, depth: Int) {
                    if (overflow) return
                    starts.remove(node)?.let { (start, style) ->
                        if (text.length > start) ranges += Range(start, text.length, style)
                    }
                }
            })
            if (overflow || ranges.isEmpty()) return EMPTY
            val digest = hash(text)
            // A malformed tag/entity or a plugin-specific text rewrite must never style the wrong words.
            if (hash(canonical(plainText).first) != digest) return EMPTY
            return NovelFormatting(digest, ranges)
        }

        private fun canonical(text: String): Pair<StringBuilder, IntArray> {
            val chars = StringBuilder(text.length)
            val positions = IntArray(text.length)
            var count = 0
            var cursor = 0
            fun appendUntil(end: Int) {
                while (cursor < end) {
                    val char = text[cursor]
                    if (!char.isWhitespace() && char != '\u00a0') { chars.append(char); positions[count++] = cursor }
                    cursor++
                }
            }
            images.findAll(text).forEach { match -> appendUntil(match.range.first); cursor = match.range.last + 1 }
            appendUntil(text.length)
            return chars to positions.copyOf(count)
        }
        private fun hash(text: CharSequence) = MessageDigest.getInstance("SHA-256")
            .digest(text.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
