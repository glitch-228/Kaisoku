package org.koitharu.kotatsu.sync.vault

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.sync.drive.DriveReplica
import org.koitharu.kotatsu.sync.drive.DriveReplicaMerge
import org.koitharu.kotatsu.sync.drive.DriveReplicaCodec.readBounded
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@Serializable
internal data class VaultSnapshot(
    val format: String = "kaisoku-v1",
    val library: DriveReplica,
    val extended: Map<String, String> = emptyMap(),
)

internal class VaultSnapshotCodec(private val crypto: ZeroKnowledgeCrypto) {
    private val json = Json { encodeDefaults = true }
    fun encode(snapshot: VaultSnapshot, key: ByteArray, user: String): ByteArray {
        require(snapshot.format == "kaisoku-v1")
        val plain = json.encodeToString(VaultSnapshot.serializer(), snapshot).toByteArray(Charsets.UTF_8)
        require(plain.size <= MAX_BYTES) { "Encrypted vault is too large" }
        val compressed = try { ByteArrayOutputStream().use { buffer ->
            GZIPOutputStream(buffer).use { it.write(plain) }; buffer.toByteArray()
        } } finally { plain.fill(0) }
        return try { crypto.encryptSnapshotBlob(key, compressed, user).also { it[0] = 'K'.code.toByte() } }
        finally { compressed.fill(0) }
    }

    fun decode(bytes: ByteArray, key: ByteArray, user: String): VaultSnapshot {
        require(bytes.size in 32..VaultServerApi.MAX_VAULT_BYTES && bytes[0] == 'K'.code.toByte()) {
            "This account contains another app's vault; it will not be replaced"
        }
        val canonical = bytes.copyOf().also { it[0] = 'F'.code.toByte() }
        val compressed = try { crypto.decryptSnapshotBlob(key, canonical, user) } finally { canonical.fill(0) }
        val plain = try { GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBounded(MAX_BYTES) } }
        finally { compressed.fill(0) }
        return try {
            json.decodeFromString(VaultSnapshot.serializer(), plain.toString(Charsets.UTF_8)).also {
                require(it.format == "kaisoku-v1" && it.library.records.size <= 100_000 && it.extended.size <= 8) { "Unsupported encrypted vault format" }
                DriveReplicaMerge.merge(listOf(it.library))
            }
        } finally { plain.fill(0) }
    }

    companion object { const val MAX_BYTES = 32 * 1024 * 1024 }
}
