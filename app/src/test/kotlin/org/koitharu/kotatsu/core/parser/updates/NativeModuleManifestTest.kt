package org.koitharu.kotatsu.core.parser.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NativeModuleManifestTest {
    private val repository get() = NativeParserFixture.repository.copy(format = 2)
    private fun payload(): JSONObject = NativeParserFixture.payload().put("format", 2).put("kind", "sources")
        .put("sources", JSONArray(listOf("UNSHIPPED_SOURCE", "native-novel:UNSHIPPED_NOVEL")))
        .put("catalogue", JSONArray().put(descriptor("UNSHIPPED_SOURCE", false)).put(descriptor("native-novel:UNSHIPPED_NOVEL", true)))
    private fun descriptor(id: String, novel: Boolean) = JSONObject().put("id", id).put("title", "Fixture")
        .put("locale", "en").put("contentType", if (novel) "NOVEL" else "MANGA")
        .put("domains", JSONArray(listOf("fixture.example.test"))).put("isBroken", false)
        .put("isTextNovel", novel).put("audience", if (novel) "MIXED" else "SAFE")
    private fun read(value: JSONObject) = NativeParserManifest.read(NativeParserFixture.envelope(value), repository, "test-api", emptySet())

    @Test fun newMangaAndNovelIdentitiesAreBoundToSignedDescriptorsNotTheHostEnum() {
        val result = read(payload())
        assertEquals(setOf("UNSHIPPED_SOURCE", "native-novel:UNSHIPPED_NOVEL"), result.sources)
        assertFalse(result.catalogue.first().isTextNovel)
        assertTrue(result.catalogue.last().isTextNovel)
        assertEquals(repository, NativeParserRepository.stored(repository.toJson()))
    }
    @Test fun invalidCoverageAndUnsafeOrDuplicateIdentitiesAreRejected() {
        for (identity in listOf("LOCAL", "UNKNOWN", "TEST", "mihon:fake/1", "../../escape", "UNSHIPPED SOURCE")) {
            assertThrows(IOException::class.java) { read(payload().put("sources", JSONArray(listOf(identity)))) }
        }
        val mismatched = payload().apply { getJSONArray("catalogue").getJSONObject(0).put("id", "MANGADEX") }
        assertThrows(IOException::class.java) { read(mismatched) }
        assertThrows(IOException::class.java) { read(payload().put("catalogue", JSONArray())) }
        val duplicate = payload().apply { getJSONArray("catalogue").put(1, getJSONArray("catalogue").getJSONObject(0)) }
        assertThrows(IOException::class.java) { read(duplicate) }
    }
    @Test fun newIdentitiesCannotInheritAnotherNativesSavedConfiguration() {
        val value = payload().put("sources", JSONArray(listOf("MANGADEX", "native-novel:MANGADEX")))
            .put("catalogue", JSONArray().put(descriptor("MANGADEX", false)).put(descriptor("native-novel:MANGADEX", true)))
        assertThrows(IOException::class.java) { read(value) }
        val existingNovel = payload().put("sources", JSONArray(listOf("NOVELROLL")))
            .put("catalogue", JSONArray().put(descriptor("NOVELROLL", false)))
        assertThrows(IOException::class.java) { read(existingNovel) }
    }

    @Test fun customSourceKeysCannotBecomeProtectionPublishers() {
        val other = repository.copy(kind = "protection")
        assertThrows(IllegalArgumentException::class.java) {
            NativeParserRepository.descriptor(other.toJson().toString().toByteArray(), other.descriptorUrl)
        }
        assertThrows(IllegalArgumentException::class.java) { OfficialSourceFeed.requirePermitted(other) }
        OfficialSourceFeed.requirePermitted(OfficialSourceFeed.protection)
        assertThrows(IllegalArgumentException::class.java) {
            OfficialSourceFeed.requirePermitted(OfficialSourceFeed.sources.copy(publicKey = repository.publicKey))
        }
    }
    @Test fun dexRolesKeepSdkModelsDependenciesAndExtensionClassesParentOwned() {
        val prefix = "org.koitharu.kotatsu.parsers."
        for (name in listOf(prefix + "MangaParser", prefix + "MangaLoaderContext", prefix + "model.MangaParserSource",
            prefix + "util.LinkResolver", NativeParserDex.SOURCE_MODULE, prefix + "site.en.Example")) {
            assertTrue(NativeParserDex.owns(name, 2, "sources"))
            assertEquals(setOf(name), NativeParserDex.check(NativeParserFixture.dex(name), 2, "sources"))
            assertFalse(NativeParserDex.owns(name, 2, "protection"))
        }
        for (name in listOf(prefix + "model.Manga", prefix + "config.ConfigKey", prefix + "modules.api.SourceModuleV2",
            "okhttp3.OkHttpClient", "eu.kanade.tachiyomi.source.Source", "java.lang.System")) {
            assertThrows(IOException::class.java) { NativeParserDex.check(NativeParserFixture.dex(name), 2, "sources") }
            assertThrows(IOException::class.java) { NativeParserDex.check(NativeParserFixture.dex(name), 2, "protection") }
        }
        assertTrue(NativeParserDex.owns(NativeParserDex.PROTECTION_MODULE, 2, "protection"))
        assertFalse(NativeParserDex.owns(NativeParserDex.PROTECTION_MODULE, 2, "sources"))
    }
}
