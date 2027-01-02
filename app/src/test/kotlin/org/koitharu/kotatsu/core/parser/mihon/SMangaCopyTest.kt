package org.koitharu.kotatsu.core.parser.mihon

import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class SMangaCopyTest {

    @Test
    fun copyRetainsSourcePrivateMetadataAndVisibleDetails() {
        val original = fixture()

        val copied = original.copy()

        assertNotSame(original, copied)
        assertEquals(original.url, copied.url)
        assertEquals(original.title, copied.title)
        assertSame(original.memo, copied.memo)
    }

    @Test
    fun replacingCopiedMetadataLeavesTheOriginalIntact() {
        val original = fixture()
        val copied = original.copy()

        copied.memo = JsonObject(emptyMap())

        assertEquals(JsonPrimitive("/fixture/chapters"), original.memo["readerPath"])
        assertEquals(JsonPrimitive(2), original.memo["edition"])
    }

    @Test
    fun legacyDefaultForwarderAlsoRetainsSourcePrivateMetadata() {
        val original = fixture()
        val forwarder = Class.forName(SManga::class.java.name + "\$DefaultImpls")
            .getMethod("copy", SManga::class.java)

        val copied = forwarder.invoke(null, original) as SManga

        assertNotSame(original, copied)
        assertSame(original.memo, copied.memo)
    }

    private fun fixture(): SManga = SManga.create().apply {
        url = "https://example.invalid/title"
        title = "Fixture"
        memo = JsonObject(
            mapOf(
                "readerPath" to JsonPrimitive("/fixture/chapters"),
                "edition" to JsonPrimitive(2),
            ),
        )
    }
}
