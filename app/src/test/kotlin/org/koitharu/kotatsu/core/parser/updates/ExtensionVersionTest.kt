package org.koitharu.kotatsu.core.parser.updates

import org.junit.Assert.*
import org.junit.Test

class ExtensionVersionTest {
    @Test fun comparesNumericComponentsWithoutFloatingPointOrLexicalOrdering() {
        assertTrue(newerExtensionVersion("1.10.0", "1.9.9"))
        assertTrue(newerExtensionVersion("2", "1.999999999"))
        assertFalse(newerExtensionVersion("1.9.9", "1.10.0"))
        assertFalse(newerExtensionVersion("1.0.0", "1"))
    }
    @Test fun unknownAndMalformedVersionsRequireManualReview() {
        for (value in listOf("", "latest", "v1.2", "1.2-rc1", "1..2", "-1", "99999999999999999999999")) {
            assertFalse(newerExtensionVersion(value, "1"))
            assertFalse(newerExtensionVersion("2", value))
        }
    }
    @Test fun retryAfterIsBoundedAndAcceptsSecondsOrAnHttpDate() {
        assertEquals(60_000L, sourceRetryAfterMillis("0", 0))
        assertEquals(120_000L, sourceRetryAfterMillis("120", 0))
        assertEquals(86_400_000L, sourceRetryAfterMillis("99999999999", 0))
        assertEquals(900_000L, sourceRetryAfterMillis("invalid", 0))
        assertEquals(120_000L, sourceRetryAfterMillis("Thu, 01 Jan 1970 00:02:00 GMT", 0))
    }

}
