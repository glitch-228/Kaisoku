package org.koitharu.kotatsu.settings.about.announcements

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class AnnouncementFeedTest {
    private fun item(id: String = "one") = JSONObject().put("id", id).put("title", "News")
        .put("body", "Plain <script> text stays plain.").put("publishedAt", "2026-01-01T00:00:00Z")
    private fun feed(vararg items: JSONObject) = JSONObject().put("format", 1)
        .put("announcements", JSONArray(items.toList())).toString()
    private val now = Instant.parse("2026-12-13T00:00:00Z").toEpochMilli()

    @Test
    fun `audience expiry build bounds and duplicate IDs are filtered`() {
        val result = AnnouncementFeed.parse(feed(item(), item(), item("expired").put("expiresAt", "2026-02-01T00:00:00Z"),
            item("beta").put("audience", "unstable"), item("future").put("publishedAt", "2027-01-01T00:00:00Z"),
            item("new app").put("minCode", 3000)), now, 2096, false)
        assertEquals(listOf("one"), result.map { it.id })
    }

    @Test
    fun `untrusted links are never executable and bodies remain plain text`() {
        val result = AnnouncementFeed.parse(feed(item().put("url", "javascript:alert(1)"),
            item("second").put("url", "https://github.com/glitch-228/Kaisoku")), now, 2096, false)
        assertNull(result[0].url)
        assertTrue(result[0].body.contains("<script>"))
        assertEquals("https://github.com/glitch-228/Kaisoku", result[1].url)
    }

    @Test
    fun `oversized feed and unsupported format fail without accepting partial state`() {
        assertThrows(IllegalArgumentException::class.java) {
            AnnouncementFeed.parse(" ".repeat(300_000), now, 2096, false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnnouncementFeed.parse("""{"format":9,"announcements":[]}""", now, 2096, false)
        }
        assertTrue(AnnouncementFeed.parse(feed(), now, 2096, false).isEmpty())
    }
}
