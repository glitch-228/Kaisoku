package org.koitharu.kotatsu.details.translation

import org.junit.Assert.*
import org.junit.Test

class SynopsisOverrideTextTest {
    @Test fun preservesPlainUnicodeAndEscapesHtmlWithoutAddingTranslationLabels() {
        assertEquals("我的书 &amp; مرحبا &lt;3<br>Second &gt; first", synopsisOverrideHtml("我的书 & مرحبا <3\nSecond > first"))
        assertEquals("line<br>two<br>three", synopsisOverrideHtml("line\r\ntwo\rthree"))
        assertEquals("  indented  ", synopsisOverrideHtml("  indented  "))
    }
    @Test fun emptyInputMeansExplicitReset() {
        assertNull(synopsisOverrideHtml(""))
        assertNull(synopsisOverrideHtml(" \n\t"))
    }
    @Test fun oversizedInputIsRejectedWithoutTruncation() {
        try { synopsisOverrideHtml("x".repeat(65_537)); fail("Must reject oversized input") }
        catch (_: IllegalArgumentException) { }
        assertEquals(65_536, synopsisOverrideHtml("x".repeat(65_536))!!.length)
    }
}
