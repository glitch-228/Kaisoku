package org.koitharu.kotatsu.core.parser.updates

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NativeParserStoreTest {
    @Test fun startupCheckCanFindANewReleaseWithinThePeriodicIntervalWithoutIgnoringCooldowns() {
        val store = store()
        store.trust(repo)
        assertTrue(store.beginCheck(repo, 1_000_000L, false))
        assertFalse(store.beginCheck(repo, 1_030_000L, true))
        assertFalse(store.beginCheck(repo, 1_900_000L, false))
        assertTrue(store.beginCheck(repo, 1_900_000L, true))
        store.defer(repo, 1_900_000L, 300_000L)
        assertFalse(store.beginCheck(repo, 2_000_000L, true))
    }
    @get:Rule val folder = TemporaryFolder()
    private val repo get() = NativeParserFixture.repository
    private fun store() = NativeParserStore(File(folder.root, "code"), File(folder.root, "private/state.json"))

    private fun install(store: NativeParserStore, version: Long = 1, extras: Map<String, ByteArray> = emptyMap()): NativeParserManifest {
        val dex = NativeParserFixture.dex()
        val archive = folder.newFile("parsers-$version-${System.nanoTime()}.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for ((name, bytes) in mapOf("classes.dex" to dex) + extras) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
        val payload = NativeParserFixture.payload(version, archive.readBytes(), dex)
        val manifest = NativeParserFixture.read(payload)
        store.install(repo, manifest, NativeParserFixture.envelope(payload), archive)
        return manifest
    }

    @Test fun signedUpdatesMigrateOutOfCodeCacheAndSurviveAnApkUpgradeWithoutNetwork() {
        val cache = File(folder.root, "code-cache")
        val state = File(folder.root, "private/state.json")
        val legacy = NativeParserStore(cache, state)
        legacy.trust(repo)
        install(legacy, 1)
        legacy.pendingAttempt(repo, "test-api", 1)
        legacy.healthy(repo, "test-api")
        install(legacy, 2)
        val original = legacy.installed(repo, "test-api")!!.second.single()
        File(original.parentFile, "unrelated").writeText("must not migrate")
        val root = File(folder.root, "private/native-parsers")
        val persistent = NativeParserStore(root, state, legacyCodeRoot = cache)
        val files = persistent.installed(repo, "test-api")!!.second
        assertEquals(2L, persistent.installed(repo, "test-api")!!.first.version)
        assertTrue(original.exists())
        assertTrue(files.single().canonicalPath.startsWith(root.canonicalPath))
        assertFalse(File(files.single().parentFile, "unrelated").exists())
        cache.deleteRecursively() // Android clears this location during an APK/platform update.
        val upgraded = NativeParserStore(root, state, legacyCodeRoot = cache)
        assertEquals(2L, upgraded.installed(repo, "test-api")!!.first.version)
        upgraded.rejected(repo, "test-api", 2)
        assertEquals(1L, upgraded.installed(repo, "test-api")!!.first.version)
        assertThrows(IllegalArgumentException::class.java) { install(upgraded, 1) }
        assertThrows(IllegalArgumentException::class.java) { install(upgraded, 2) }
    }

    @Test fun damagedLegacyCodeIsNotMigratedOrAccepted() {
        val cache = File(folder.root, "code-cache")
        val state = File(folder.root, "private/state.json")
        val legacy = NativeParserStore(cache, state)
        legacy.trust(repo); install(legacy)
        legacy.installed(repo, "test-api")!!.second.single().also { it.setWritable(true); it.writeBytes(byteArrayOf(1)) }
        val root = File(folder.root, "private/native-parsers")
        val persistent = NativeParserStore(root, state, legacyCodeRoot = cache)
        assertThrows(IllegalArgumentException::class.java) { persistent.installed(repo, "test-api") }
        assertFalse(root.exists())
    }

    @Test fun failedMigrationPreservesTheOriginalAndTrustReceipt() {
        val cache = File(folder.root, "code-cache")
        val state = File(folder.root, "private/state.json")
        val legacy = NativeParserStore(cache, state)
        legacy.trust(repo); install(legacy)
        val root = File(folder.root, "private/native-parsers").apply { writeText("blocks directory creation") }
        val persistent = NativeParserStore(root, state, legacyCodeRoot = cache)
        assertThrows(java.io.IOException::class.java) { persistent.installed(repo, "test-api") }
        assertEquals(1L, legacy.installed(repo, "test-api")!!.first.version)
        assertEquals(listOf(repo), NativeParserStore(cache, state).repositories())
    }

    @Test fun signedV2CatalogueSurvivesCodeEvictionAndPrunesSupersededMetadata() {
        val repository = repo.copy(format = 2)
        val store = store()
        store.trust(repository)
        val dex = NativeParserFixture.dex(NativeParserDex.SOURCE_MODULE)
        for (version in 1L..8L) {
            val archive = folder.newFile("module-$version.zip")
            ZipOutputStream(archive.outputStream()).use { it.putNextEntry(ZipEntry("classes.dex")); it.write(dex); it.closeEntry() }
            val descriptor = org.json.JSONObject().put("id", "UNSHIPPED_SOURCE").put("title", "Catalogue $version")
                .put("locale", "en").put("contentType", "MANGA").put("domains", org.json.JSONArray())
                .put("isBroken", false).put("isTextNovel", false).put("audience", "SAFE")
            val payload = NativeParserFixture.payload(version, archive.readBytes(), dex).put("format", 2).put("kind", "sources")
                .put("sources", org.json.JSONArray(listOf("UNSHIPPED_SOURCE")))
                .put("catalogue", org.json.JSONArray().put(descriptor))
            val envelope = NativeParserFixture.envelope(payload)
            val manifest = NativeParserManifest.read(envelope, repository, "test-api", emptySet())
            store.install(repository, manifest, envelope, archive)
            if (version == 1L) {
                assertTrue(store.pendingAttempt(repository, "test-api", version))
                store.healthy(repository, "test-api")
            }
            store.prune("test-api")
        }
        val catalogueRoot = File(folder.root, "private/native-source-catalogue")
        assertEquals(2, catalogueRoot.walkTopDown().count { it.isFile })
        File(folder.root, "code").deleteRecursively()
        assertNull(store().installed(repository, "test-api"))
        val recovered = store().catalogue(repository, "test-api").single()
        assertEquals("UNSHIPPED_SOURCE", recovered.id)
        assertEquals("Catalogue 8", recovered.title)
        assertTrue(store().catalogue(repository, "test-api", afterVersion = 8).isEmpty())
        assertEquals(recovered, store().catalogue(repository, "test-api", afterVersion = 7).single())
    }

    @Test fun signedInstallSurvivesRecreationAndDetectsPrivateCacheDamage() {
        val store = store(); store.trust(repo); install(store)
        val restored = store().installed(repo, "test-api")!!
        assertEquals(1L, restored.first.version)
        assertEquals(setOf("MANGADEX"), restored.first.sources)
        restored.second.single().also { it.setWritable(true); it.writeBytes(ByteArray(256)) }
        assertThrows(IllegalArgumentException::class.java) { store().installed(repo, "test-api") }
    }

    @Test fun trustRemovalPriorityAndDisabledFeedsAreDurable() {
        val store = store(); val other = repo.copy(id = "other", title = "Other")
        store.trust(repo); store.trust(other); store.prioritize(other.id)
        assertEquals(listOf("other", "fixture"), store().repositories().map { it.id })
        store.trust(other.copy(enabled = false))
        assertFalse(store().repositories().first().enabled)
        store.remove(repo.id)
        assertThrows(IllegalArgumentException::class.java) { install(store) }
    }

    @Test fun olderOrRejectedVersionsDoNotReplaceSuccessfulUpdates() {
        val store = store(); store.trust(repo); install(store, 2)
        assertThrows(IllegalArgumentException::class.java) { install(store, 1) }
        store.rejected(repo, "test-api", 2)
        assertNull(store().installed(repo, "test-api"))
        assertThrows(IllegalArgumentException::class.java) { install(store, 2) }
        install(store, 3)
        assertEquals(3L, store().installed(repo, "test-api")!!.first.version)
    }

    @Test fun unexpectedZipEntriesAreRejectedAndLeaveNoInstalledSelection() {
        val store = store(); store.trust(repo)
        assertThrows(IllegalArgumentException::class.java) { install(store, extras = mapOf("../escape" to byteArrayOf(1))) }
        assertNull(store.installed(repo, "test-api"))
        assertFalse(File(folder.root, "escape").exists())
    }

    @Test fun interruptedStartupQuarantinesOnlyThatVersion() {
        val store = store(); store.trust(repo); install(store)
        assertTrue(store.pendingAttempt(repo, "test-api", 1))
        assertTrue(store().pendingAttempt(repo, "test-api", 1))
        assertFalse(store().pendingAttempt(repo, "test-api", 1))
        assertNull(store().installed(repo, "test-api"))
        install(store, 2)
        store.healthy(repo, "test-api")
        assertTrue(store().pendingAttempt(repo, "test-api", 2))
    }

    @Test fun cacheEvictionCanRepairTheSameSignedVersionButNeverOverwriteMappedCode() {
        val store = store(); store.trust(repo)
        val manifest = install(store)
        val archive = folder.root.listFiles()!!.single { it.extension == "zip" }
        val files = store.installed(repo, "test-api")!!.second
        val envelope = File(files.single().parentFile, "manifest.json").readBytes()
        files.single().delete()
        store.install(repo, manifest, envelope, archive)
        assertNotNull(store().installed(repo, "test-api"))
        files.single().delete()
        val mapped = NativeParserStore(File(folder.root, "code"), File(folder.root, "private/state.json")) { true }
        assertThrows(java.io.IOException::class.java) { mapped.install(repo, manifest, envelope, archive) }
    }

    @Test fun disabledOrRemovedRepositoryCannotCommitAnInflightDownload() {
        val store = store(); store.trust(repo)
        store.trust(repo.copy(enabled = false))
        assertThrows(IllegalArgumentException::class.java) { install(store) }
        assertNull(store.installed(repo, "test-api"))
        store.remove(repo.id)
        assertThrows(IllegalArgumentException::class.java) { install(store) }
    }

    @Test fun throttlesSurviveRestartAndCorruptTrustStateFailsClosed() {
        val store = store(); store.trust(repo)
        assertTrue(store.beginCheck(repo, 0, false))
        assertFalse(store().beginCheck(repo, 59_999, true))
        assertTrue(store().beginCheck(repo, 60_000, true))
        assertFalse(store().beginCheck(repo, 120_000, false))
        assertTrue(store().beginCheck(repo, 60_000 + 6 * 60 * 60_000L, false))
        File(folder.root, "private/state.json").writeText("damaged")
        assertThrows(java.io.IOException::class.java) { store().repositories() }
        assertThrows(java.io.IOException::class.java) { store().installed(repo, "test-api") }
    }

    @Test fun anAtomicSaveFailureDoesNotClaimOrPersistANewTrustDecision() {
        val store = store(); store.trust(repo)
        val temporary = File(folder.root, "private/state.json.tmp").apply { mkdir() }
        File(temporary, "fixture").writeText("blocks replacing the temporary file")
        assertThrows(java.io.IOException::class.java) { store.trust(repo.copy(id = "another")) }
        assertEquals(listOf(repo), store.repositories())
        assertEquals(listOf(repo), store().repositories())
    }

    @Test fun reusingAVersionWithDifferentSignedMetadataIsRejectedBeforeAnyDownload() {
        val store = store(); store.trust(repo); install(store)
        val archive = folder.root.listFiles()!!.single { it.extension == "zip" }
        val payload = NativeParserFixture.payload(1, archive.readBytes())
            .put("archive", "https://other.example.test/same-code.zip")
        val changed = NativeParserFixture.read(payload)
        assertThrows(IllegalArgumentException::class.java) { store.validateCandidate(repo, changed) }
        assertEquals("https://example.test/parsers.zip", store().installed(repo, "test-api")!!.first.archive)
    }

    @Test fun unsignedEnvelopeFormattingDoesNotChangeItsVerifiedPayloadIdentity() {
        val store = store(); store.trust(repo)
        val manifest = install(store)
        val archive = folder.root.listFiles()!!.single { it.extension == "zip" }
        val installed = store.installed(repo, "test-api")!!
        val envelope = org.json.JSONObject(File(installed.second.single().parentFile, "manifest.json").readText())
            .toString(4).toByteArray()
        store.install(repo, manifest, envelope, archive)
        assertEquals(manifest, store().installed(repo, "test-api")!!.first)
    }
    @Test fun quarantinedLatestReturnsOnlyPreviouslyHealthyCodeWithoutLoweringReplayState() {
        val store = store(); store.trust(repo)
        install(store, 1)
        assertTrue(store.pendingAttempt(repo, "test-api", 1))
        store.healthy(repo, "test-api")
        install(store, 2)
        store.rejected(repo, "test-api", 2)
        assertEquals(1L, store().installed(repo, "test-api")!!.first.version)
        store.prune(setOf("test-api", "second-contract"))
        assertEquals(1L, store().installed(repo, "test-api")!!.first.version)
        assertThrows(IllegalArgumentException::class.java) { install(store, 1) }
        install(store, 3)
        assertEquals(3L, store().installed(repo, "test-api")!!.first.version)
    }

    @Test fun untestedIntermediateVersionsNeverDisplaceTheLastHealthyFallback() {
        val store = store(); store.trust(repo)
        install(store, 1); store.pendingAttempt(repo, "test-api", 1); store.healthy(repo, "test-api")
        install(store, 2); install(store, 3)
        store.rejected(repo, "test-api", 3)
        assertEquals(1L, store().installed(repo, "test-api")!!.first.version)
        store.rejected(repo, "test-api", 1)
        assertNull(store().installed(repo, "test-api"))
    }

}
