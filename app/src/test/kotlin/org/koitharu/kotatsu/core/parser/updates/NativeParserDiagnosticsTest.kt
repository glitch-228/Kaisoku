package org.koitharu.kotatsu.core.parser.updates

import org.junit.Assert.*
import org.junit.Test

class NativeParserDiagnosticsTest {
    @Test fun signedHostingQueriesAndCredentialsAreNotCopiedOrPersisted() {
        val safe = ("Request https://user:password@host.test/parsers.zip?X-Amz-Signature=secret&custom=credential " +
            "failed; Authorization: Bearer private-token").nativeParserDiagnostic()
        assertTrue(safe.contains("https://host.test/parsers.zip"))
        for (secret in listOf("password", "Signature", "secret", "credential", "private-token")) {
            assertFalse(secret, safe.contains(secret))
        }
    }

    @Test fun reportsRemainBounded() {
        assertEquals(32 * 1024, "x".repeat(100 * 1024).nativeParserDiagnostic().length)
    }
}
