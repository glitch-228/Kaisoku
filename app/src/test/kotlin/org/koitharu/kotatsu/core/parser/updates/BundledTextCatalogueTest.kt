package org.koitharu.kotatsu.core.parser.updates

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.ModuleMangaSource
import org.koitharu.kotatsu.core.parser.hasChapterText

class BundledTextCatalogueTest {
    @Test fun newBundledNovelsResolveWithoutAnInstalledUpdate() {
        NativeModuleCatalogue.publish(emptyList())
        for (id in listOf("native-novel:NOVELPING", "native-novel:CHIKARI_NOVELS")) {
            val source = MangaSource(id)
            assertTrue(source is ModuleMangaSource)
            assertEquals(id, source.name)
            assertTrue(source.hasChapterText())
            assertTrue(NativeModuleCatalogue.bundledText.containsKey(id))
        }
        assertFalse(NativeModuleCatalogue.bundledText.containsKey("native-novel:UNSHIPPED"))
    }

    @Test fun updatedMetadataOverridesBundledMetadataWithoutLosingOfflineSources() {
        val original = NativeModuleCatalogue.bundledText.getValue("native-novel:NOVELPING")
        try {
            NativeModuleCatalogue.publish(listOf(original.copy(title = "New title")))
            assertEquals("New title", NativeModuleCatalogue.get(original.id)?.title)
            assertNotNull(NativeModuleCatalogue.get("native-novel:CHIKARI_NOVELS"))
            assertTrue(MangaSource(original.id).hasChapterText())
        } finally { NativeModuleCatalogue.publish(emptyList()) }
    }
}
