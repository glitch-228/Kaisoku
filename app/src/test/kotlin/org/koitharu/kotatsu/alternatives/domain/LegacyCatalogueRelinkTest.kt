package org.koitharu.kotatsu.alternatives.domain

import org.junit.Assert.*
import org.junit.Test

class LegacyCatalogueRelinkTest {
    @Test
    fun `only old Toonkotsu records can search the same source manually`() {
        assertTrue(LegacyCatalogueRelink.isAllowed("TOONKOTSU","/title/old-hid"))
        assertTrue(LegacyCatalogueRelink.isAllowed("TOONKOTSU","https://toonkotsu.com/title/old-hid"))
        assertFalse(LegacyCatalogueRelink.isAllowed("TOONKOTSU","/manga/new-id"))
        assertFalse(LegacyCatalogueRelink.isAllowed("OTHER","/title/old-hid"))
        assertFalse(LegacyCatalogueRelink.isAllowed("TOONKOTSU","invalid URI"))
    }
}
