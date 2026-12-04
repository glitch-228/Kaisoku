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
import org.koitharu.kotatsu.parsers.modules.api.SourceDescriptor
import org.koitharu.kotatsu.parsers.model.ContentType

/** A repository is a publisher trust decision. URLs alone never authorize executable code. */
internal data class NativeParserRepository(
    val id: String,
    val title: String,
    val descriptorUrl: String,
    val manifestUrl: String,
    val publicKey: String,
    val enabled: Boolean = true,
    val format: Int = 1,
    val kind: String = "sources",
) {
    fun key(): PublicKey = NativeParserManifest.readKey(publicKey)
    val fingerprint: String get() = nativeParserSha256(key().encoded)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title)
        .put("descriptor", descriptorUrl).put("manifest", manifestUrl).put("key", publicKey).put("enabled", enabled)
        .put("format", format).put("kind", kind)

    companion object {
        fun descriptor(bytes: ByteArray, url: String): NativeParserRepository {
            require(bytes.size <= 64 * 1024) { "Parser repository descriptor is too large" }
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            val rawFormat = json.opt("format") ?: 1
            require(rawFormat is Int || rawFormat is Long) { "Repository format must be an integer" }
            val format = (rawFormat as Number).toInt()
            require(rawFormat.toLong() in 1..2) { "Unsupported parser repository format" }
            val kind = json.optString("kind", "sources")
            require(kind == "sources" || (format == 2 && kind == "protection")) { "Invalid module kind" }
            val id = json.getString("id")
            require(id.matches(Regex("[a-z0-9][a-z0-9._-]{2,63}"))) { "Invalid parser repository identity" }
            val title = json.getString("title").trim()
            require(title.length in 1..100) { "Invalid parser repository title" }
            checkedParserUrl(url)
            val manifest = checkedParserUrl(json.getString("manifest")).toString()
            return NativeParserRepository(id, title, url, manifest, json.getString("key"), format = format, kind = kind)
                .also { it.key(); OfficialSourceFeed.requirePermitted(it) }
        }

        fun stored(json: JSONObject): NativeParserRepository = descriptor(
            JSONObject().put("format", json.optInt("format", 1)).put("kind", json.optString("kind", "sources"))
                .put("id", json.getString("id")).put("title", json.getString("title"))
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
    val format: Int = 1,
    val kind: String = "sources",
    val catalogue: List<SourceDescriptor> = emptyList(),
) {
    data class Dex(val name: String, val size: Long, val sha256: String)

    companion object {
        const val MAX_MANIFEST_BYTES = 2 * 1024 * 1024
        const val MAX_ARCHIVE_BYTES = 16L * 1024 * 1024
        const val MAX_DEX_BYTES = 32L * 1024 * 1024

        fun read(
            envelope: ByteArray,
            repository: NativeParserRepository,
            contract: String,
            knownSources: Set<String>,
        ): NativeParserManifest {
            try {
                OfficialSourceFeed.requirePermitted(repository)
                require(envelope.size <= (if (repository.format == 1) 512 * 1024 else MAX_MANIFEST_BYTES)) { "Parser manifest is too large" }
                val wrapper = JSONObject(envelope.toString(Charsets.UTF_8))
                val payload = Base64.getDecoder().decode(wrapper.getString("payload"))
                val signature = Base64.getDecoder().decode(wrapper.getString("signature"))
                require(signature.size in 384..512) { "Invalid parser signature length" }
                val verifier = Signature.getInstance("SHA256withRSA")
                verifier.initVerify(repository.key())
                verifier.update(payload)
                require(verifier.verify(signature)) { "Parser manifest signature does not match the trusted publisher" }
                val json = JSONObject(payload.toString(Charsets.UTF_8))
                require(json.opt("format") == repository.format) { "Unsupported parser bundle format" }
                val kind = json.optString("kind", "sources")
                require(kind == repository.kind) { "Module kind changed" }
                require(json.getString("repository") == repository.id) { "Parser repository identity changed" }
                require(json.getString("contract") == contract) { "Parser update requires a matching Kaisoku APK" }
                val version = positiveInteger(json, "version", Long.MAX_VALUE)
                val size = positiveInteger(json, "size", MAX_ARCHIVE_BYTES)
                val archive = checkedParserUrl(json.getString("archive")).toString()
                val hash = checkedHash(json.getString("sha256"))
                val sourceArray = json.getJSONArray("sources")
                val minimum = if (repository.format == 2 && kind == "protection") 0 else 1
                require(sourceArray.length() in minimum..(if (repository.format == 1) knownSources.size else 10_000)) {
                    "Invalid parser source count"
                }
                val sources = LinkedHashSet<String>()
                repeat(sourceArray.length()) {
                    val source = sourceArray.getString(it)
                    require((if (repository.format == 1) source in knownSources else validModuleSourceId(source)) &&
                        sources.add(source)) { "Unknown or repeated parser source: $source" }
                }
                if (repository.format == 2 && kind == "sources") {
                    // SourceSettings keeps legacy short names. A genuinely new ID must not reuse
                    // another native source's configuration namespace or inherit its credentials.
                    val settingsOwners = HashMap<String, String>()
                    val existing = org.koitharu.kotatsu.parsers.model.MangaParserSource.entries.map { it.name } +
                        org.koitharu.kotatsu.core.parser.novel.NativeNovelSource.entries.map { it.name }
                    for (id in existing + sources) {
                        val previous = settingsOwners.putIfAbsent(id.substringAfter(':'), id)
                        require(previous == null || previous == id) { "Source configuration identity conflicts with $previous" }
                    }
                }
                val catalogue = if (repository.format == 2 && kind == "sources") {
                    val array = json.getJSONArray("catalogue")
                    require(array.length() == sources.size) { "Module source catalogue differs from coverage" }
                    val seen = HashSet<String>()
                    List(array.length()) { index ->
                        val item = array.getJSONObject(index)
                        val id = item.getString("id")
                        require(id in sources && seen.add(id)) { "Repeated or unexpected catalogue identity" }
                        val title = item.getString("title").also { require(it.length in 1..200) }
                        val locale = item.getString("locale").also { require(it.length <= 32) }
                        val domains = item.getJSONArray("domains")
                        require(domains.length() <= 32)
                        SourceDescriptor(id, title, locale, ContentType.valueOf(item.getString("contentType")),
                            List(domains.length()) { domains.getString(it).also { domain ->
                                require(domain.length in 1..253 && domain.none { it.isWhitespace() || it in "/@:#?" })
                            } }, item.getBoolean("isBroken"), item.getBoolean("isTextNovel"),
                            org.koitharu.kotatsu.parsers.modules.api.SourceAudienceV2.valueOf(item.getString("audience")))
                    }
                } else emptyList()
                require(kind != "protection" || (sources.isEmpty() && repository.format == 2))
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
                return NativeParserManifest(repository.id, contract, version, archive, size, hash, sources, dex,
                    nativeParserSha256(payload), repository.format, kind, catalogue)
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

private val RESERVED_MODULE_IDS = setOf("LOCAL", "UNKNOWN", "TEST")
private val MODULE_ID = Regex("(?:[A-Z][A-Z0-9_]*|native-novel:[A-Z][A-Z0-9_]*)")
internal fun validModuleSourceId(value: String): Boolean = value.length <= 160 &&
    value !in RESERVED_MODULE_IDS && MODULE_ID.matches(value)

internal fun checkedParserUrl(value: String): HttpUrl = value.toHttpUrl().also {
    require(value.length <= 4096 && it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null) {
        "Parser repositories require HTTPS URLs without credentials or fragments"
    }
}

internal fun nativeParserSha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
