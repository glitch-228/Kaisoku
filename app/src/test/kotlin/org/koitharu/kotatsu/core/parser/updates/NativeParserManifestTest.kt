package org.koitharu.kotatsu.core.parser.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

internal object NativeParserFixture {
    val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
    val repository = NativeParserRepository("fixture", "Fixture", "https://example.test/repository.json",
        "https://example.test/manifest.json", Base64.getEncoder().encodeToString(keys.public.encoded))

    fun payload(version: Long = 1, archive: ByteArray = byteArrayOf(1), dex: ByteArray = dex()): JSONObject = JSONObject()
        .put("format", 1).put("repository", "fixture").put("contract", "test-api").put("version", version)
        .put("archive", "https://example.test/parsers.zip").put("size", archive.size)
        .put("sha256", nativeParserSha256(archive)).put("sources", JSONArray(listOf("MANGADEX")))
        .put("dex", JSONArray().put(JSONObject().put("name", "classes.dex").put("size", dex.size)
            .put("sha256", nativeParserSha256(dex))))

    fun envelope(payload: JSONObject): ByteArray {
        val bytes = payload.toString().toByteArray()
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keys.private); signer.update(bytes)
        return JSONObject().put("payload", Base64.getEncoder().encodeToString(bytes))
            .put("signature", Base64.getEncoder().encodeToString(signer.sign())).toString().toByteArray()
    }

    // A structural dex fixture, not executable Android code. Runtime loading uses a producer-built fixture.
    fun dex(name: String = NativeParserDex.FACTORY): ByteArray {
        val descriptor = "L${name.replace('.', '/')};".toByteArray()
        return ByteArray(256).also { bytes ->
            "dex\n035\u0000".toByteArray().copyInto(bytes)
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            data.putInt(32, bytes.size); data.putInt(36, 112); data.putInt(40, 0x12345678)
            data.putInt(56, 1); data.putInt(60, 112)
            data.putInt(64, 1); data.putInt(68, 116)
            data.putInt(96, 1); data.putInt(100, 120)
            data.putInt(112, 160); data.putInt(116, 0); data.putInt(120, 0)
            bytes[160] = descriptor.size.toByte(); descriptor.copyInto(bytes, 161)
        }
    }

    fun read(payload: JSONObject = payload()): NativeParserManifest = NativeParserManifest.read(
        envelope(payload), repository, "test-api", setOf("MANGADEX"),
    )
}

class NativeParserManifestTest {
    @Test fun aSignatureBindsEveryPayloadByteAndPublisher() {
        val envelope = NativeParserFixture.envelope(NativeParserFixture.payload())
        assertEquals(setOf("MANGADEX"), NativeParserManifest.read(envelope, NativeParserFixture.repository,
            "test-api", setOf("MANGADEX")).sources)
        val wrapper = JSONObject(envelope.toString(Charsets.UTF_8))
        val edited = Base64.getDecoder().decode(wrapper.getString("payload")).toString(Charsets.UTF_8)
            .replace("parsers.zip", "tamper.zip")
        wrapper.put("payload", Base64.getEncoder().encodeToString(edited.toByteArray()))
        assertThrows(IOException::class.java) { NativeParserManifest.read(wrapper.toString().toByteArray(),
            NativeParserFixture.repository, "test-api", setOf("MANGADEX")) }
        assertThrows(IOException::class.java) { NativeParserFixture.read(NativeParserFixture.payload().put("repository", "another")) }
    }

    @Test fun contractSourceAndCounterChangesCannotBeSmuggledThrough() {
        for (payload in listOf(
            NativeParserFixture.payload().put("contract", "other-api"),
            NativeParserFixture.payload().put("sources", JSONArray(listOf("NEW_SOURCE"))),
            NativeParserFixture.payload().put("sources", JSONArray(listOf("MANGADEX", "MANGADEX"))),
            NativeParserFixture.payload().put("version", 1.5),
            NativeParserFixture.payload().put("format", 1.5),
            NativeParserFixture.payload().put("size", NativeParserManifest.MAX_ARCHIVE_BYTES + 1),
        )) assertThrows(IOException::class.java) { NativeParserFixture.read(payload) }
    }

    @Test fun dexPathsAndTransportAreStrictlyBounded() {
        for (path in listOf("../classes.dex", "classes0.dex", "/classes.dex", "classes2.dex")) {
            val payload = NativeParserFixture.payload()
            payload.getJSONArray("dex").getJSONObject(0).put("name", path)
            assertThrows(IOException::class.java) { NativeParserFixture.read(payload) }
        }
        for (url in listOf("http://example.test/x", "https://user:pass@example.test/x", "https://example.test/x#key")) {
            assertThrows(IOException::class.java) { NativeParserFixture.read(NativeParserFixture.payload().put("archive", url)) }
        }
        assertThrows(IOException::class.java) { NativeParserManifest.read(ByteArray(513 * 1024),
            NativeParserFixture.repository, "test-api", setOf("MANGADEX")) }
    }

    @Test fun repositoriesHaveAnExplicitStableSigningFingerprint() {
        val repo = NativeParserFixture.repository
        val json = repo.toJson().put("format", 1)
        assertEquals(repo, NativeParserRepository.descriptor(json.toString().toByteArray(), repo.descriptorUrl))
        assertEquals(64, repo.fingerprint.length)
        assertEquals(repo.copy(enabled = false), NativeParserRepository.stored(repo.copy(enabled = false).toJson()))
        assertThrows(IllegalArgumentException::class.java) {
            NativeParserRepository.descriptor(json.put("format", 1.5).toString().toByteArray(), repo.descriptorUrl)
        }
    }

    @Test fun dexMayDefineOnlyOwnedImplementationClasses() {
        assertEquals(setOf(NativeParserDex.FACTORY), NativeParserDex.check(NativeParserFixture.dex()))
        for (name in listOf("java.lang.System", "org.koitharu.kotatsu.parsers.MangaParser",
            "org.koitharu.kotatsu.parsers.model.Manga", "org.koitharu.kotatsu.parsers.util.LinkResolver")) {
            assertThrows(IOException::class.java) { NativeParserDex.check(NativeParserFixture.dex(name)) }
        }
        assertThrows(IOException::class.java) { NativeParserDex.check(ByteArray(128)) }
        val corrupt = NativeParserFixture.dex()
        ByteBuffer.wrap(corrupt).order(ByteOrder.LITTLE_ENDIAN).putInt(100, Int.MAX_VALUE)
        assertThrows(IOException::class.java) { NativeParserDex.check(corrupt) }
    }
}
