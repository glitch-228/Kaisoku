package org.koitharu.kotatsu.core.parser

import org.junit.Assert.*
import org.junit.Test

class NativeTextOverlayTest {
    @Test
    fun `site pixel geometry Arabic text and style are retained`() {
        val bubble = NativeTextOverlay.parse(NativeTextOverlay.PREFIX + """[{"text":"مرحبا بالعالم","x":10.5,"y":20,"w":200,"h":100,
            "rotate":-5,"angle":0,"font_size_px":37.3,"line_height":1.1,"stroke_width_px":3,
            "color":"#112233","stroke_color":"#ffffff"}]""").single()
        assertEquals("مرحبا بالعالم",bubble.text)
        assertEquals(10.5f,bubble.x,0f)
        assertEquals(200f,bubble.width,0f)
        assertEquals(-5f,bubble.angle,0f)
        assertEquals("#112233",bubble.color)
        assertEquals(3f,bubble.strokeWidth,0f)
    }

    @Test
    fun `unbounded geometry and unsupported payload fail before bitmap allocation`() {
        for (payload in listOf("[]", "[{\"text\":\"a\",\"w\":0,\"h\":20}]",
            "[{\"text\":\"a\",\"w\":200,\"h\":20,\"font_size_px\":99999}]")) {
            assertThrows(IllegalArgumentException::class.java) { NativeTextOverlay.parse(NativeTextOverlay.PREFIX + payload) }
        }
        assertThrows(IllegalArgumentException::class.java) { NativeTextOverlay.parse("unrelated:[]") }
    }

    @Test
    fun `dialogue has bounded count and total text`() {
        val row = """{"text":"test","w":100,"h":100}"""
        assertThrows(IllegalArgumentException::class.java) {
            NativeTextOverlay.parse(NativeTextOverlay.PREFIX + List(129) { row }.joinToString(",","[","]"))
        }
        val large = """{"text":"${"x".repeat(16_385)}","w":100,"h":100}"""
        assertThrows(IllegalArgumentException::class.java) { NativeTextOverlay.parse(NativeTextOverlay.PREFIX + "[$large]") }
    }
}
