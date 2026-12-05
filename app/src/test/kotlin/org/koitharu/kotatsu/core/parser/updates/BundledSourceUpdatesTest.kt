package org.koitharu.kotatsu.core.parser.updates

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.parsers.NativeModuleApiV2

class BundledSourceUpdatesTest {
    private fun manifest(repository: NativeParserRepository, version: Long, payload: String) =
        NativeParserFixture.read(NativeParserFixture.payload()).copy(
            repositoryId = repository.id, format = 2, kind = repository.kind,
            contract = NativeModuleApiV2.CONTRACT, version = version, payloadSha256 = payload,
        )

    @Test fun pinnedParsersIncludeTheSameSdkAsTheSignedSourceBaseline() {
        assertEquals(NativeModuleApiV2.CONTRACT, BuildConfig.BUNDLED_SOURCE_CONTRACT)
        assertTrue(BuildConfig.BUNDLED_SOURCES_VERSION > 0)
        assertTrue(BuildConfig.BUNDLED_PROTECTION_VERSION > 0)
    }

    @Test fun anAppUpgradeNeedsNeitherRedownloadNorRestartForBundledOfficialGenerations() {
        for ((repository, version, payload) in listOf(
            Triple(OfficialSourceFeed.sources, BuildConfig.BUNDLED_SOURCES_VERSION, BuildConfig.BUNDLED_SOURCES_PAYLOAD),
            Triple(OfficialSourceFeed.protection, BuildConfig.BUNDLED_PROTECTION_VERSION, BuildConfig.BUNDLED_PROTECTION_PAYLOAD),
        )) {
            val current = manifest(repository, version, payload)
            assertTrue(BundledSourceUpdates.covers(repository, current))
            assertTrue(BundledSourceUpdates.covers(repository, current.copy(version = version - 1)))
            assertFalse(BundledSourceUpdates.covers(repository, current.copy(version = version + 1)))
            assertThrows(IllegalArgumentException::class.java) {
                BundledSourceUpdates.covers(repository, current.copy(payloadSha256 = "f".repeat(64)))
            }
        }
    }

    @Test fun customPublishersAndDifferentSdkContractsNeverInheritTheOfficialBaseline() {
        val repository = OfficialSourceFeed.sources
        val current = manifest(repository, BuildConfig.BUNDLED_SOURCES_VERSION, BuildConfig.BUNDLED_SOURCES_PAYLOAD)
        assertFalse(BundledSourceUpdates.covers(NativeParserFixture.repository.copy(format = 2), current))
        assertFalse(BundledSourceUpdates.covers(repository.copy(publicKey = NativeParserFixture.repository.publicKey), current))
        assertFalse(BundledSourceUpdates.covers(repository, current.copy(contract = "different-sdk")))
    }
}
