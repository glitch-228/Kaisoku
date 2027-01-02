package org.koitharu.kotatsu.settings.sources

import org.junit.Assert.*
import org.junit.Test

class RepositoryLinksTest {

    private val mihon = "https://repository.invalid/custom/index.json"
    private val novel = "https://repository.invalid/custom/plugins.min.json"

    @Test
    fun supportedWebsiteButtonsResolveToTheRightRepositoryFamily() {
        for (scheme in listOf("kaisoku", "kotatsu", "tachiyomi")) {
            assertEquals(mihon, RepositoryLinks.incoming("$scheme://add-repo?url=${encode(mihon)}", RepositoryKind.MIHON))
        }
        assertEquals(mihon, RepositoryLinks.incoming("mihon://extension-store?url=${encode(mihon)}", RepositoryKind.MIHON))
        assertEquals(novel, RepositoryLinks.incoming("lnreader://repo/add?url=${encode(novel)}", RepositoryKind.LNREADER))
        assertNull(RepositoryLinks.incoming("lnreader://repo/add?url=${encode(novel)}", RepositoryKind.MIHON))
        assertNull(RepositoryLinks.incoming("mihon://extension-store?url=${encode(mihon)}", RepositoryKind.LNREADER))
    }

    @Test
    fun rejectsAmbiguousOrUnregisteredRoutesBeforeAnyNetworkCall() {
        for (link in listOf(
            "mihon://add-repo?url=${encode(mihon)}",
            "kotatsu://extension-store?url=${encode(mihon)}",
            "mihon://extension-store/extra?url=${encode(mihon)}",
            "mihon://extension-store?url=${encode(mihon)}&url=${encode(mihon)}",
            "mihon://extension-store?url=${encode(mihon)}&install=true",
            "mihon://extension-store?other=${encode(mihon)}",
            "mihon://user@extension-store?url=${encode(mihon)}",
            "mihon://extension-store?url=${encode(mihon)}#trusted",
        )) assertNull(link, RepositoryLinks.incoming(link, RepositoryKind.MIHON))
        assertNull(RepositoryLinks.incoming("lnreader://repo/extra?url=${encode(novel)}", RepositoryKind.LNREADER))
    }

    @Test
    fun repositoryIndexesMustUseUnambiguousHttpsWithoutCredentials() {
        for (url in listOf(
            "http://repository.invalid/index.json",
            "https://user:password@repository.invalid/index.json",
            "https://repository.invalid/index.json?install=true",
            "https://repository.invalid/index.json#fragment",
            "file:///index.json",
            "https://repository.invalid/extension.apk",
            "https://repository.invalid/index.json\n",
        )) assertNull(url, RepositoryLinks.index(url, RepositoryKind.MIHON))
        assertEquals(mihon, RepositoryLinks.index(mihon, RepositoryKind.MIHON))
        assertEquals(novel, RepositoryLinks.index(novel, RepositoryKind.LNREADER))
    }

    @Test
    fun sharedTextPrefillsOneValidatedRepositoryAndRejectsConflictingLinks() {
        assertEquals(mihon, RepositoryLinks.sharedText("Add this repository: ($mihon).", RepositoryKind.MIHON))
        assertEquals(mihon, RepositoryLinks.sharedText("$mihon $mihon", RepositoryKind.MIHON))
        assertNull(RepositoryLinks.sharedText("$mihon https://other.invalid/index.json", RepositoryKind.MIHON))
        assertNull(RepositoryLinks.sharedText("x".repeat(8193), RepositoryKind.MIHON))
    }

    @Test
    fun existingKeiyoushiRoutesKeepTheirCurrentPreset() {
        val add = RepositoryLinks.incoming("https://keiyoushi.github.io/add-repo", RepositoryKind.MIHON)
        assertNotNull(add)
        assertEquals(add, RepositoryLinks.incoming(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json", RepositoryKind.MIHON))
    }

    private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
}
