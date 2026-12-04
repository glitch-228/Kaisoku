package org.koitharu.kotatsu.core.model

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.modules.api.SourceDescriptor

class MangaSourceRegistryTest {
    @Test fun independentContributorReplacementPreservesOtherSourcesAndIgnoresNoOps() {
        val first = ModuleMangaSource(SourceDescriptor("REGISTRY_FIRST", "First", "en", ContentType.MANGA, emptyList()))
        val second = ModuleMangaSource(SourceDescriptor("REGISTRY_SECOND", "Second", "en", ContentType.MANGA, emptyList()))
        try {
            MangaSourceRegistry.replace("registry-fixture-a", listOf(first))
            MangaSourceRegistry.replace("registry-fixture-b", listOf(second))
            assertSame(first, MangaSourceRegistry.resolve(first.name))
            assertSame(second, MangaSourceRegistry.resolve(second.name))
            val version = MangaSourceRegistry.version
            MangaSourceRegistry.replace("registry-fixture-a", listOf(first))
            assertEquals(version, MangaSourceRegistry.version)
            MangaSourceRegistry.replace("registry-fixture-a", emptyList())
            assertNull(MangaSourceRegistry.resolve(first.name))
            assertSame(second, MangaSourceRegistry.resolve(second.name))
        } finally {
            MangaSourceRegistry.replace("registry-fixture-a", emptyList())
            MangaSourceRegistry.replace("registry-fixture-b", emptyList())
        }
    }
    @Test fun metadataRefreshNotifiesWithoutChangingDurableIdentity() {
        val original = ModuleMangaSource(SourceDescriptor("REGISTRY_CHANGED", "Old", "en", ContentType.MANGA, emptyList()))
        val updated = ModuleMangaSource(original.descriptor.copy(title = "New"))
        try {
            MangaSourceRegistry.replace("registry-fixture-c", listOf(original))
            val version = MangaSourceRegistry.version
            MangaSourceRegistry.replace("registry-fixture-c", listOf(updated))
            assertEquals(original, updated)
            assertTrue(MangaSourceRegistry.version > version)
            assertSame(updated, MangaSourceRegistry.resolve(updated.name))
        } finally { MangaSourceRegistry.replace("registry-fixture-c", emptyList()) }
    }
}
