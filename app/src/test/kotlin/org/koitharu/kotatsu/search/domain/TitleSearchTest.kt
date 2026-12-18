package org.koitharu.kotatsu.search.domain

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TitleSearchTest {
    @Test fun matchingWorkAndDeduplication() {
        val baka = JSONObject("""{"data":[{"state":"active","content_rating":"safe",
            "titles":[{"title":"星","language":"ja"},{"title":"Star","language":"en"},
                {"title":"Звезда","language":"ru","is_primary":true}],
            "links":[{"type":"webplatform","url":"https://reader.example/book/star"}]}]}""")
        val web = JSONObject("""{"Results":[{"FirstURL":"https://reader.example/book/star"}]}""")
        val found = discoverTitles("star", baka, web)
        assertEquals("Звезда", found.alternate("star", "ru"))
        assertEquals(1, found.links.size)
        assertTrue(discoverTitles("Star II", baka, null).names.isEmpty())
        assertTrue(discoverTitles("Star", null, web).names.isEmpty())
    }

    @Test fun rejectUnsafeLinks() {
        for (link in listOf("file:///data", "https://127.0.0.1/title", "https://reader.example/",
            "https://reader.example:123/book", "https://user@reader.example/book", "https://reader.example/go?url=https://another.example")) {
            assertNull(link, readingUrl(link))
        }
    }
}
