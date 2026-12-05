package org.koitharu.kotatsu.core.parser.updates

import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.parsers.NativeModuleApiV2

/** Official updates already built into this APK must not override it or request another download/restart. */
internal object BundledSourceUpdates {
    fun version(repository: NativeParserRepository, contract: String): Long = when {
        contract != NativeModuleApiV2.CONTRACT || contract != BuildConfig.BUNDLED_SOURCE_CONTRACT -> 0
        matches(repository, OfficialSourceFeed.sources) -> BuildConfig.BUNDLED_SOURCES_VERSION
        matches(repository, OfficialSourceFeed.protection) -> BuildConfig.BUNDLED_PROTECTION_VERSION
        else -> 0
    }

    fun covers(repository: NativeParserRepository, manifest: NativeParserManifest): Boolean {
        val bundled = version(repository, manifest.contract)
        if (bundled <= 0 || manifest.version > bundled) return false
        if (manifest.version == bundled) {
            val payload = if (repository.kind == "sources") BuildConfig.BUNDLED_SOURCES_PAYLOAD
                else BuildConfig.BUNDLED_PROTECTION_PAYLOAD
            require(manifest.payloadSha256 == payload) { "The publisher reused a bundled source version with different content" }
        }
        return true
    }

    private fun matches(candidate: NativeParserRepository, official: NativeParserRepository): Boolean =
        candidate.id == official.id && candidate.fingerprint == official.fingerprint &&
            candidate.format == official.format && candidate.kind == official.kind
}
