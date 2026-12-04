package org.koitharu.kotatsu.sync.vault

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class Argon2KeyDeriver @Inject constructor() {
    private val gate = Semaphore(1)
    open suspend fun deriveMasterKey(password: ByteArray, salt: ByteArray, memoryKb: Int, iterations: Int, parallelism: Int): ByteArray = gate.withPermit {
        require(memoryKb in 65536..minOf(131072L, Runtime.getRuntime().maxMemory() / 3072).toInt() && iterations in 3..6 && parallelism in 1..4) {
            "Vault key derivation exceeds this device's memory or processing limit"
        }
        val runtime = Runtime.getRuntime()
        require(argon2MemoryFits(memoryKb, runtime.maxMemory(), runtime.totalMemory() - runtime.freeMemory())) {
            "Not enough free memory to unlock the vault; close the reader and try again"
        }
        withContext(Dispatchers.Default) {
            currentCoroutineContext().ensureActive()
            val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13).withSalt(salt)
                .withMemoryAsKB(memoryKb).withIterations(iterations).withParallelism(parallelism).build()
            try {
                val result = ByteArray(32)
                Argon2BytesGenerator().apply { init(parameters) }.generateBytes(password, result)
                try { currentCoroutineContext().ensureActive(); result } catch (error: Throwable) { result.fill(0); throw error }
            } finally { parameters.clear() }
        }
    }
}

/** Includes Java block overhead and leaves headroom for the app's active reader/network work. */
internal fun argon2MemoryFits(memoryKb: Int, maximum: Long, used: Long): Boolean {
    val allocation = memoryKb.toLong() * 1024 * 5 / 4
    val reserve = maxOf(32L * 1024 * 1024, maximum / 8)
    return memoryKb > 0 && used >= 0 && used <= maximum && allocation <= maximum - used - reserve
}
