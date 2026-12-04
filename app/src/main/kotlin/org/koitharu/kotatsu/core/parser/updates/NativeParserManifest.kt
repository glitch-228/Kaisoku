package org.koitharu.kotatsu.core.parser.updates

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.IOException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** A repository is a publisher trust decision. URLs alone never authorize executable code. */
internal data class NativeParserRepository(
    val id: String,
    val title: String,
    val descriptorUrl: String,
    val manifestUrl: String,
    val publicKey: String,
    val enabled: Boolean = true,
) {
    fun key(): PublicKey = NativeParserManifest.readKey(publicKey)
    val fingerprint: String get() = nativeParserSha256(key().encoded)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title)
        .put("descriptor", descriptorUrl).put("manifest", manifestUrl).put("key", publicKey).put("enabled", enabled)

    companion object {
        fun descriptor(bytes: ByteArray, url: String): NativeParserRepository {
            require(bytes.size <= 64 * 1024) { "Parser repository descriptor is too large" }
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            require(json.opt("format") == 1) { "Unsupported parser repository format" }
            val id = json.getString("id")
            require(id.matches(Regex("[a-z0-9][a-z0-9._-]{2,63}"))) { "Invalid parser repository identity" }
            val title = json.getString("title").trim()
            require(title.length in 1..100) { "Invalid parser repository title" }
            checkedParserUrl(url)
            val manifest = checkedParserUrl(json.getString("manifest")).toString()
            return NativeParserRepository(id, title, url, manifest, json.getString("key")).also { it.key() }
        }

        fun stored(json: JSONObject): NativeParserRepository = descriptor(
            JSONObject().put("format", 1).put("id", json.getString("id")).put("title", json.getString("title"))
                .put("manifest", json.getString("manifest")).put("key", json.getString("key"))
                .toString().toByteArray(), json.getString("descriptor"),
        ).copy(enabled = json.optBoolean("enabled", true))
    }
}

internal data class NativeParserManifest(
    val repositoryId: String,
    val contract: String,
    val version: Long,
    val archive: String,
    val size: Long,
    val sha256: String,
    val sources: Set<String>,
    val dex: List<Dex>,
    val payloadSha256: String,
) {
    data class Dex(val name: String, val size: Long, val sha256: String)

    companion object {
        const val MAX_MANIFEST_BYTES = 512 * 1024
        const val MAX_ARCHIVE_BYTES = 16L * 1024 * 1024
        const val MAX_DEX_BYTES = 32L * 1024 * 1024

        fun read(
            envelope: ByteArray,
            repository: NativeParserRepository,
            contract: String,
            knownSources: Set<String>,
        ): NativeParserManifest {
            try {
                require(envelope.size <= MAX_MANIFEST_BYTES) { "Parser manifest is too large" }
                val wrapper = JSONObject(envelope.toString(Charsets.UTF_8))
                val payload = Base64.getDecoder().decode(wrapper.getString("payload"))
                val signature = Base64.getDecoder().decode(wrapper.getString("signature"))
                require(signature.size in 384..512) { "Invalid parser signature length" }
                val verifier = Signature.getInstance("SHA256withRSA")
                verifier.initVerify(repository.key())
                verifier.update(payload)
                require(verifier.verify(signature)) { "Parser manifest signature does not match the trusted publisher" }
                val json = JSONObject(payload.toString(Charsets.UTF_8))
                require(json.opt("format") == 1) { "Unsupported parser bundle format" }
                require(json.getString("repository") == repository.id) { "Parser repository identity changed" }
                require(json.getString("contract") == contract) { "Parser update requires a matching Kaisoku APK" }
                val version = positiveInteger(json, "version", Long.MAX_VALUE)
                val size = positiveInteger(json, "size", MAX_ARCHIVE_BYTES)
                val archive = checkedParserUrl(json.getString("archive")).toString()
                val hash = checkedHash(json.getString("sha256"))
                val sourceArray = json.getJSONArray("sources")
                require(sourceArray.length() in 1..knownSources.size) { "Invalid parser source count" }
                val sources = LinkedHashSet<String>()
                repeat(sourceArray.length()) {
                    val source = sourceArray.getString(it)
                    require(source in knownSources && sources.add(source)) { "Unknown or repeated parser source: $source" }
                }
                val files = json.getJSONArray("dex")
                require(files.length() in 1..8) { "Invalid parser dex count" }
                var total = 0L
                val dex = List(files.length()) { index ->
                    val file = files.getJSONObject(index)
                    val expectedName = if (index == 0) "classes.dex" else "classes${index + 1}.dex"
                    require(file.getString("name") == expectedName) { "Invalid parser dex filename" }
                    val bytes = positiveInteger(file, "size", MAX_DEX_BYTES)
                    total += bytes
                    require(total <= MAX_DEX_BYTES) { "Parser dex exceeds the unpacked-byte limit" }
                    Dex(expectedName, bytes, checkedHash(file.getString("sha256")))
                }
                return NativeParserManifest(repository.id, contract, version, archive, size, hash, sources, dex, nativeParserSha256(payload))
            } catch (error: IOException) {
                throw error
            } catch (error: Exception) {
                throw IOException(error.message ?: "Invalid signed parser manifest", error)
            }
        }

        fun readKey(encoded: String): PublicKey {
            require(encoded.length <= 2048) { "Parser key is too large" }
            val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(encoded)))
            require(key is RSAPublicKey && key.modulus.bitLength() in 3072..4096) { "Parser signing key must be RSA 3072–4096" }
            return key
        }

        private fun positiveInteger(json: JSONObject, name: String, limit: Long): Long {
            val value = json.get(name)
            require(value is Int || value is Long) { "Parser $name must be an integer" }
            return (value as Number).toLong().also { require(it in 1..limit) { "Parser $name exceeds its limit" } }
        }

        private fun checkedHash(value: String): String = value.also {
            require(it.matches(Regex("[0-9a-f]{64}"))) { "Invalid parser content hash" }
        }
    }
}

internal fun checkedParserUrl(value: String): HttpUrl = value.toHttpUrl().also {
    require(value.length <= 4096 && it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null) {
        "Parser repositories require HTTPS URLs without credentials or fragments"
    }
}

internal fun nativeParserSha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
