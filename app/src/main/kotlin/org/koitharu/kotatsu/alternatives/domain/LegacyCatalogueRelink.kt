package org.koitharu.kotatsu.alternatives.domain

import java.net.URI

/** Same-source search is manual only; old catalogue records are never automatic matching candidates. */
internal object LegacyCatalogueRelink {
    fun isAllowed(sourceId: String, url: String): Boolean = sourceId == "TOONKOTSU" && try {
        URI(url).path?.startsWith("/title/") == true
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: java.net.URISyntaxException) {
        false
    }
}
