package org.koitharu.kotatsu.core.parser.updates

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Device-local signed code and trust/rollback state. Call on IO, never on the UI thread. */
internal class NativeParserStore(
    private val codeRoot: File,
    private val stateFile: File,
    private val legacyCodeRoot: File? = null,
    private val isMapped: (File) -> Boolean = { false },
) {
    private var state: JSONObject? = null

    @Synchronized
    fun repositories(): List<NativeParserRepository> {
        val array = state().optJSONArray("repositories") ?: JSONArray()
        return List(array.length()) { NativeParserRepository.stored(array.getJSONObject(it)) }
    }

    @Synchronized
    fun trust(repository: NativeParserRepository) {
        OfficialSourceFeed.requirePermitted(repository)
        val all = repositories().toMutableList()
        val index = all.indexOfFirst { it.id == repository.id }
        if (index >= 0) {
            require(all[index].fingerprint == repository.fingerprint) { "Repository signing key changed; remove and review it explicitly" }
            all[index] = repository
        } else {
            require(all.size < 8) { "At most eight native-parser repositories are supported" }
            all += repository
        }
        saveRepositories(all)
    }

    @Synchronized
    fun remove(id: String) = saveRepositories(repositories().filterNot { it.id == id })

    @Synchronized
    fun prioritize(id: String) {
        val all = repositories()
        val chosen = all.firstOrNull { it.id == id } ?: return
        saveRepositories(listOf(chosen) + all.filterNot { it.id == id })
    }

    @Synchronized
    fun install(repository: NativeParserRepository, manifest: NativeParserManifest, envelope: ByteArray, archive: File) {
        validateCandidate(repository, manifest)
        val previous = receipt(repository, manifest.contract)
        if (archive.length() != manifest.size || sha256(archive) != manifest.sha256) {
            throw IOException("Parser archive does not match its signed size/hash")
        }
        val destination = directory(repository, manifest.contract, manifest.version)
        val staging = File(destination.parentFile, destination.name + ".staging")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("Cannot create private parser staging directory")
        try {
            ZipFile(archive).use { zip ->
                val entries = zip.entries().asSequence().toList()
                require(entries.size == manifest.dex.size && entries.map { it.name }.toSet() == manifest.dex.map { it.name }.toSet()) {
                    "Parser archive contains repeated, missing or unexpected files"
                }
                val definitions = HashSet<String>()
                for (dex in manifest.dex) {
                    val entry = zip.getEntry(dex.name)
                    require(!entry.isDirectory && entry.size == dex.size) { "Invalid parser dex size" }
                    val target = File(staging, dex.name)
                    val digest = MessageDigest.getInstance("SHA-256")
                    var copied = 0L
                    FileOutputStream(target).use { output ->
                        zip.getInputStream(entry).use { input ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                interrupted()
                                val count = input.read(buffer)
                                if (count < 0) break
                                copied += count
                                if (count == 0 || copied > dex.size) throw IOException("Parser dex exceeded signed bounds")
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                        }
                        output.fd.sync()
                    }
                    require(copied == dex.size && digest.digest().toHex() == dex.sha256) { "Parser dex content hash mismatch" }
                    for (name in NativeParserDex.check(target.readBytes(), manifest.format, manifest.kind)) {
                        require(definitions.add(name)) { "Parser class is defined in more than one dex: $name" }
                    }
                    if (!target.setReadOnly()) throw IOException("Cannot protect downloaded parser code")
                }
                require(NativeParserDex.entryPoint(manifest.format, manifest.kind) in definitions) { "Parser bundle has no native factory" }
            }
            FileOutputStream(File(staging, "manifest.json")).use { it.write(envelope); it.fd.sync() }
            // Versions already mapped by this process are never overwritten or removed.
            interrupted()
            if (destination.exists()) {
                val existing = try { readInstalled(repository, manifest.contract, manifest.version) }
                catch (_: IOException) { interrupted(); null }
                catch (_: IllegalArgumentException) { interrupted(); null }
                if (existing == null) {
                    if (isMapped(destination)) throw IOException("Restart Kaisoku before repairing mapped parser files")
                    if (!destination.deleteRecursively()) throw IOException("Cannot clear damaged parser files")
                } else require(existing.first.payloadSha256 == manifest.payloadSha256) { "Installed parser version differs" }
            }
            if (!destination.exists()) {
                Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            val updated = copyState()
            val receipts = updated.optJSONObject("receipts") ?: JSONObject().also { updated.put("receipts", it) }
            val next = JSONObject(previous.toString())
            val healthy = previous.optLong("healthy", 0)
            if (healthy > 0 && healthy != manifest.version && !isRejected(repository, manifest.contract, healthy)) {
                next.put("previousHealthy", healthy).put("previousPayloadSha256", previous.optString("healthyPayloadSha256"))
            }
            receipts.put(key(repository, manifest.contract), next
                .put("highest", manifest.version).put("sha256", manifest.sha256).put("payloadSha256", manifest.payloadSha256).put("installed", manifest.version))
            if (manifest.format == 2 && manifest.kind == "sources") {
                val metadata = catalogueFile(repository, manifest.contract, manifest.version)
                atomicWrite(metadata, envelope)
            }
            save(updated)
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Reject rollback/reused metadata before downloading an archive, and recheck at commit time. */
    @Synchronized
    fun validateCandidate(repository: NativeParserRepository, manifest: NativeParserManifest) {
        checkTrusted(repository)
        require(repositories().any { it.id == repository.id && it.fingerprint == repository.fingerprint && it.enabled }) { "Parser repository was disabled during its update" }
        val previous = receipt(repository, manifest.contract)
        val highest = previous.optLong("highest", 0)
        require(manifest.version >= highest) { "An older parser update cannot replace a newer one" }
        require(manifest.version != highest || previous.optString("payloadSha256") == manifest.payloadSha256) {
            "The publisher reused a parser version with different content"
        }
        require(!isRejected(repository, manifest.contract, manifest.version)) { "This parser update was rejected after a load failure" }
    }

    @Synchronized
    fun installed(repository: NativeParserRepository, contract: String): Pair<NativeParserManifest, List<File>>? {
        checkTrusted(repository)
        val committed = receipt(repository, contract)
        val current = committed.optLong("installed", 0)
        val previous = committed.optLong("previousHealthy", 0)
        if (current > 0 && !isRejected(repository, contract, current)) {
            try {
                readInstalled(repository, contract, current)?.let { return it }
            } catch (error: ParserStorageMigrationException) {
                throw error // Storage failures must not quarantine an otherwise valid signed generation.
            } catch (error: IOException) {
                if (previous <= 0) throw error
                rejected(repository, contract, current)
            } catch (error: IllegalArgumentException) {
                if (previous <= 0) throw error
                rejected(repository, contract, current)
            }
        }
        return if (previous > 0 && !isRejected(repository, contract, previous)) {
            readInstalled(repository, contract, previous)
        } else null
    }

    @Synchronized
    fun rejected(repository: NativeParserRepository, contract: String, version: Long) {
        val updated = copyState()
        val receipts = updated.optJSONObject("receipts") ?: JSONObject().also { updated.put("receipts", it) }
        val receipt = JSONObject(receipt(repository, contract).toString())
        val rejected = receipt.optJSONArray("rejected") ?: JSONArray()
        val versions = (List(rejected.length()) { rejected.getLong(it) } + version).distinct().takeLast(16)
        receipt.put("rejected", JSONArray(versions))
        receipts.put(key(repository, contract), receipt)
        save(updated)
    }

    @Synchronized
    fun pendingAttempt(repository: NativeParserRepository, contract: String, version: Long): Boolean {
        val updated = copyState()
        val attempts = updated.optJSONObject("attempts") ?: JSONObject().also { updated.put("attempts", it) }
        val key = key(repository, contract)
        val old = attempts.optJSONObject(key)
        val count = if (old?.optLong("version") == version) old.optInt("count") + 1 else 1
        attempts.put(key, JSONObject().put("version", version).put("count", count))
        save(updated)
        if (count > 2) {
            rejected(repository, contract, version)
            return false
        }
        return true
    }

    @Synchronized
    fun healthy(repository: NativeParserRepository, contract: String) {
        val updated = copyState()
        val token = key(repository, contract)
        val attempts = updated.optJSONObject("attempts")
        val version = attempts?.optJSONObject(token)?.optLong("version", 0) ?: 0
        attempts?.remove(token)
        if (version > 0 && !isRejected(repository, contract, version)) {
            val receipts = updated.optJSONObject("receipts") ?: JSONObject().also { updated.put("receipts", it) }
            val committed = JSONObject(receipt(repository, contract).toString())
            if (version == committed.optLong("installed", 0)) {
                committed.put("healthy", version).put("healthyPayloadSha256", committed.optString("payloadSha256"))
                receipts.put(token, committed)
            }
        }
        save(updated)
    }

    @Synchronized
    fun beginCheck(repository: NativeParserRepository, now: Long, force: Boolean): Boolean {
        val token = "${repository.id}:${repository.fingerprint}"
        val checks = state().optJSONObject("checks") ?: JSONObject()
        val deferred = state().optJSONObject("deferred")?.optLong(token, 0) ?: 0
        if (deferred - now in 1..(24L * 60 * 60 * 1000)) return false
        val previous = checks.optLong(token, -1)
        val elapsed = now - previous
        val delay = if (force) 60_000L else 6L * 60 * 60 * 1000
        if (previous >= 0 && elapsed in 0 until delay) return false
        val updated = copyState()
        val next = updated.optJSONObject("checks") ?: JSONObject().also { updated.put("checks", it) }
        next.put(token, now)
        save(updated)
        return true
    }

    @Synchronized
    fun defer(repository: NativeParserRepository, now: Long, delay: Long) {
        val updated = copyState()
        val entries = updated.optJSONObject("deferred") ?: JSONObject().also { updated.put("deferred", it) }
        entries.put("${repository.id}:${repository.fingerprint}", now + delay.coerceIn(60_000, 24L * 60 * 60 * 1000))
        save(updated)
    }

    @Synchronized
    fun recordReport(message: String) { save(copyState().put("report", message.take(32 * 1024))) }

    @Synchronized
    fun report(): String = state().optString("report")

    /** Only app-owned version directories; a live classloader's files are retained until process exit. */
    @Synchronized
    fun prune(contract: String) = prune(setOf(contract))

    @Synchronized
    fun prune(contracts: Set<String>) {
        val keep = repositories().flatMap { repository -> contracts.flatMap { contract ->
            val committed = receipt(repository, contract)
            listOf(committed.optLong("installed", 0), committed.optLong("previousHealthy", 0))
                .filter { it > 0 }.map { directory(repository, contract, it).canonicalFile }
        } }.toSet()
        val metadataKeep = repositories().flatMap { repository -> contracts.flatMap { contract ->
            val receipt = receipt(repository, contract)
            listOf(receipt.optLong("highest", 0), receipt.optLong("installed", 0), receipt.optLong("previousHealthy", 0))
                .filter { it > 0 }.map { catalogueFile(repository, contract, it).canonicalFile }
        } }.toSet()
        File(stateFile.parentFile, "native-source-catalogue").listFiles()
            ?.filter { it.isDirectory && it.name.matches(Regex("[0-9a-f]{64}")) }?.forEach { repository ->
                repository.listFiles()?.filter { it.name.matches(Regex("v[0-9]+\\.json(\\.tmp)?")) }?.forEach { file ->
                    if (file.canonicalFile !in metadataKeep) file.delete()
                }
            }
        codeRoot.listFiles()?.filter { it.isDirectory && it.name.matches(Regex("[0-9a-f]{64}")) }?.forEach { repo ->
            repo.listFiles()?.filter { it.name.matches(Regex("v[0-9]+(\\.staging|\\.migrating)?")) }?.forEach { version ->
                if (version.canonicalFile !in keep && !isMapped(version)) version.deleteRecursively()
            }
        }
    }

    private fun readInstalled(repository: NativeParserRepository, contract: String, version: Long): Pair<NativeParserManifest, List<File>>? {
        val dir = directory(repository, contract, version)
        if (!File(dir, "manifest.json").exists() && !dir.exists()) {
            val legacy = legacyCodeRoot?.let { File(it, "${key(repository, contract)}/v$version") }
            if (legacy != null) {
                // Only a receipt-backed, signed and hash-checked version may leave the old cache.
                val old = readInstalledDirectory(repository, contract, version, legacy)
                if (old != null) try {
                    val previous = receipt(repository, contract).optLong("previousHealthy", 0)
                    if (previous > 0 && previous != version && !isRejected(repository, contract, previous)) {
                        val previousDestination = directory(repository, contract, previous)
                        val previousLegacy = File(requireNotNull(legacyCodeRoot), "${key(repository, contract)}/v$previous")
                        if (!previousDestination.exists()) {
                            readInstalledDirectory(repository, contract, previous, previousLegacy)?.let {
                                migrate(previousLegacy, previousDestination, it.second)
                            }
                        }
                    }
                    migrate(legacy, dir, old.second)
                } catch (error: Exception) {
                    throw ParserStorageMigrationException(error)
                }
            }
        }
        return readInstalledDirectory(repository, contract, version, dir)
    }

    private fun migrate(legacy: File, destination: File, dex: List<File>) {
        val staging = File(destination.parentFile, destination.name + ".migrating")
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("Cannot create persistent parser storage")
        try {
            // Copy instead of moving: an older classloader may still have the original mapped.
            for (file in dex + File(legacy, "manifest.json")) {
                interrupted()
                val target = File(staging, file.name)
                FileOutputStream(target).use { output ->
                    file.inputStream().use { input ->
                        NativeParserTransport.copyBounded(input, file.length()) { bytes, count ->
                            interrupted()
                            output.write(bytes, 0, count)
                        }
                    }
                    output.fd.sync()
                }
                if (!target.setReadOnly()) throw IOException("Cannot protect persistent parser code")
            }
            interrupted()
            Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally { staging.deleteRecursively() }
    }

    private fun readInstalledDirectory(repository: NativeParserRepository, contract: String, version: Long,
                                       dir: File): Pair<NativeParserManifest, List<File>>? {
        val envelope = File(dir, "manifest.json")
        if (!envelope.isFile) return null
        require(envelope.length() <= NativeParserManifest.MAX_MANIFEST_BYTES)
        val manifest = NativeParserManifest.read(envelope.readBytes(), repository, contract,
            org.koitharu.kotatsu.parsers.model.MangaParserSource.entries.mapTo(HashSet()) { it.name })
        require(manifest.version == version)
        val committed = receipt(repository, contract)
        if (committed.optLong("installed") == version) {
            require(committed.optString("payloadSha256") == manifest.payloadSha256) { "Cached parser metadata differs from its committed version" }
        } else {
            require(committed.optLong("previousHealthy") == version &&
                committed.optString("previousPayloadSha256") == manifest.payloadSha256) { "Previous parser metadata differs" }
        }
        val files = manifest.dex.map { dex ->
            File(dir, dex.name).also { file ->
                require(file.isFile && file.length() == dex.size && sha256(file) == dex.sha256) { "Cached parser code is damaged" }
                require(file.setReadOnly()) { "Cached parser code cannot be protected" }
            }
        }
        return manifest to files
    }

    @Synchronized
    fun catalogue(repository: NativeParserRepository, contract: String, afterVersion: Long = 0): List<org.koitharu.kotatsu.parsers.modules.api.SourceDescriptor> {
        checkTrusted(repository)
        val version = receipt(repository, contract).optLong("highest", 0)
        if (version <= afterVersion) return emptyList()
        val file = catalogueFile(repository, contract, version)
        if (!file.isFile) return emptyList()
        require(file.length() <= NativeParserManifest.MAX_MANIFEST_BYTES)
        val manifest = NativeParserManifest.read(file.readBytes(), repository, contract, emptySet())
        val committed = receipt(repository, contract)
        require(manifest.version == committed.optLong("highest") && manifest.payloadSha256 == committed.optString("payloadSha256"))
        return manifest.catalogue
    }

    private fun catalogueFile(repository: NativeParserRepository, contract: String, version: Long): File =
        File(stateFile.parentFile, "native-source-catalogue/${key(repository, contract)}/v$version.json")

    private fun atomicWrite(file: File, bytes: ByteArray) {
        val parent = requireNotNull(file.parentFile)
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create private module metadata directory")
        val temporary = File(parent, file.name + ".tmp")
        try {
            FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }

    private fun isRejected(repository: NativeParserRepository, contract: String, version: Long): Boolean {
        val rejected = receipt(repository, contract).optJSONArray("rejected") ?: return false
        return (0 until rejected.length()).any { rejected.getLong(it) == version }
    }

    private fun receipt(repository: NativeParserRepository, contract: String): JSONObject =
        state().optJSONObject("receipts")?.optJSONObject(key(repository, contract)) ?: JSONObject()

    private fun checkTrusted(repository: NativeParserRepository) {
        OfficialSourceFeed.requirePermitted(repository)
        require(repositories().any { it.id == repository.id && it.fingerprint == repository.fingerprint }) {
            "Parser repository is no longer trusted"
        }
    }

    private fun key(repository: NativeParserRepository, contract: String): String =
        nativeParserSha256("${repository.id}:${repository.fingerprint}:$contract".toByteArray())

    private fun directory(repository: NativeParserRepository, contract: String, version: Long): File =
        File(codeRoot, "${key(repository, contract)}/v$version")

    private fun state(): JSONObject = state ?: try {
        if (!stateFile.exists()) JSONObject() else {
            require(stateFile.length() <= 256 * 1024) { "Parser trust state exceeds its limit" }
            JSONObject(stateFile.readText()).also { require(it.opt("format") == 1) { "Invalid parser trust-state format" } }
        }
    } catch (error: Exception) {
        throw IOException("Cannot read parser trust state; downloaded code stays disabled", error)
    }.also { state = it }

    private fun copyState() = JSONObject(state().toString())

    private fun saveRepositories(repositories: List<NativeParserRepository>) {
        val updated = copyState().put("repositories", JSONArray(repositories.map { it.toJson() }))
        save(updated)
    }

    private fun save(updated: JSONObject) {
        updated.put("format", 1)
        val parent = stateFile.parentFile ?: throw IOException("Missing parser trust directory")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create parser trust directory")
        val bytes = updated.toString().toByteArray()
        if (bytes.size > 256 * 1024) throw IOException("Parser trust state reached its private storage limit")
        val temporary = File(parent, stateFile.name + ".tmp")
        try {
            FileOutputStream(temporary).use { output -> output.write(bytes); output.fd.sync() }
            Files.move(temporary.toPath(), stateFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            state = updated
        } finally { temporary.delete() }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                interrupted()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) throw IOException("Parser file made no progress")
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHex()
    }

    private fun interrupted() {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Parser installation cancelled")
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

private class ParserStorageMigrationException(cause: Exception) : IOException("Cannot preserve downloaded source updates", cause)
