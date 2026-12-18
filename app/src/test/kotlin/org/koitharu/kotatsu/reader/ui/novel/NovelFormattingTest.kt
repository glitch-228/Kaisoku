package org.koitharu.kotatsu.reader.ui.novel

import org.junit.Assert.*
import org.junit.Test

class NovelFormattingTest {
    @Test fun headingsNestedEmphasisAndListsKeepExistingPlainText() {
        val html = "<h2>Chapter One</h2><p>A <b>bold <i>word</i></b> here.</p><blockquote>A quote.</blockquote><ul><li>First</li></ul>"
        val text = NovelHtml.toPlainText(html)
        assertEquals("Chapter One\n\nA bold word here.\n\nA quote.\n\nFirst", text)
        val ranges = NovelFormatting.fromHtml(html, text).renderRanges(text)
        assertEquals("Chapter One", ranges.first { it.style == NovelFormatting.Style.H2 }.let { text.substring(it.start, it.end) })
        assertEquals("bold word", ranges.first { it.style == NovelFormatting.Style.BOLD }.let { text.substring(it.start, it.end) })
        assertEquals("word", ranges.first { it.style == NovelFormatting.Style.ITALIC }.let { text.substring(it.start, it.end) })
        assertTrue(ranges.any { it.style == NovelFormatting.Style.LIST })
    }

    @Test fun layoutSpacingAndImagePlaceholdersDoNotShiftWordStyles() {
        val html = "<p>First <b>bold</b></p><img src='https://example.org/a.jpg'><p>Next <i>word</i></p>"
        val text = NovelHtml.toPlainText(html)
        val formatting = NovelFormatting.fromHtml(html, text)
        val processed = "　　First  bold\n\n[IMAGE_PLACEHOLDER_0]\n　　Next word"
        val ranges = formatting.renderRanges(processed)
        assertEquals("bold", ranges.first { it.style == NovelFormatting.Style.BOLD }.let { processed.substring(it.start, it.end) })
        assertEquals("word", ranges.first { it.style == NovelFormatting.Style.ITALIC }.let { processed.substring(it.start, it.end) })
    }

    @Test fun translationMalformedContentAndOversizedInputCannotReuseStyles() {
        val html = "<b>Original</b>"
        val formatting = NovelFormatting.fromHtml(html, NovelHtml.toPlainText(html))
        assertTrue(formatting.renderRanges("Translated").isEmpty())
        assertEquals(NovelFormatting.EMPTY, NovelFormatting.fromHtml("<b>word</b>", "different"))
        assertEquals(NovelFormatting.EMPTY, NovelFormatting.fromHtml("<b>" + "x".repeat(2_100_000), "x"))
    }

    @Test fun scriptsAndCssDoNotProduceStylesOrText() {
        val html = "<script><b>secret</b></script><style>b {color:red}</style><p><u>Visible &amp; safe</u></p>"
        val text = NovelHtml.toPlainText(html)
        assertEquals("Visible & safe", text)
        val ranges = NovelFormatting.fromHtml(html, text).renderRanges(text)
        assertEquals(1, ranges.size)
        assertEquals(text, text.substring(ranges.single().start, ranges.single().end))
    }
}
