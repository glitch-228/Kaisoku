package org.koitharu.kotatsu.sync.vault

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.sync.drive.DriveReplica
import org.koitharu.kotatsu.sync.drive.DriveReplicaRecord
import org.koitharu.kotatsu.sync.drive.DriveReplicaMerge
import javax.crypto.AEADBadTagException

class VaultSnapshotTest {
    private val crypto = ZeroKnowledgeCrypto(Argon2KeyDeriver())
    @Test fun javaArgonMatchesTheIndependentLibargon2Fixture() = runBlocking {
        val result = Argon2KeyDeriver().deriveMasterKey("password".toByteArray(), "0123456789abcdef".toByteArray(), 65536, 3, 1)
        assertEquals("daf16780dcb73e862146297fa17b81b86b480f33c0b67daef0f2c7c809c5797b", result.joinToString("") { "%02x".format(it) })
    }
    @Test fun encryptedReplicasPreserveDeletionAndCannotBeOpenedUnderAnotherAccount() {
        val codec = VaultSnapshotCodec(crypto)
        val key = crypto.generateVaultKey()
        val old = DriveReplicaRecord("history", "7", 1, "a", JsonPrimitive("position"))
        val deleted = old.copy(version = 2, author = "b", value = null)
        val a = VaultSnapshot(library = DriveReplica(device = "a", sections = setOf("history"), records = listOf(old)))
        val b = a.copy(library = a.library.copy(device = "b", records = listOf(deleted)))
        val first = codec.encode(a, key, "owner")
        val second = codec.encode(b, key, "owner")
        val merged = DriveReplicaMerge.merge(listOf(codec.decode(first, key, "owner").library, codec.decode(second, key, "owner").library))
        assertEquals(deleted, merged["history" to "7"])
        assertThrows(AEADBadTagException::class.java) { codec.decode(first, key, "other") }
        first[first.lastIndex] = (first.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { codec.decode(first, key, "owner") }
        val foreign = crypto.encryptSnapshotBlob(key, byteArrayOf(1,2,3), "owner")
        assertThrows(IllegalArgumentException::class.java) { codec.decode(foreign, key, "owner") }
    }
    @Test fun excessiveKdfWorkIsRejectedBeforeAllocating() = runBlocking {
        try { Argon2KeyDeriver().deriveMasterKey(byteArrayOf(1), ByteArray(16), 1_000_000, 32, 8); fail() }
        catch (_: IllegalArgumentException) { }
    }
}
