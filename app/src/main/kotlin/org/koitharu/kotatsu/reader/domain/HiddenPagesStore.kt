package org.koitharu.kotatsu.reader.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** A page the reader asked never to see again, known only by what its file contains. */
data class HiddenPage(
    /** SHA-256 of the page file, in hex. */
    val hash: String,
    val sizeBytes: Long,
    val addedAt: Long,
    /** Where it was hidden, for the list the pages can be shown again from. */
    val label: String,
    val fingerprint: HiddenPageFingerprint? = null,
)

/**
 * Pages hidden by exact content or conservatively verified whole artwork. Kept in a file of its own, outside the library database and
 * the settings (nothing here goes into backups or sync), and bounded.
 */
@Singleton
class HiddenPagesStore internal constructor(private val file: File) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.filesDir, FILE_NAME))

    private val lock = Any()
    private var pages: List<HiddenPage>? = null
    private val revisionFlow = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val revision: kotlinx.coroutines.flow.StateFlow<Long> = revisionFlow.asStateFlow()
    private val changesFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Emits whenever the set of hidden pages changes, so pages on screen can be checked again. */
    val changes: SharedFlow<Unit> = changesFlow.asSharedFlow()

    fun isEmpty(): Boolean = synchronized(lock) { load().isEmpty() }

    fun all(): List<HiddenPage> = synchronized(lock) { load() }

    /** Whether a page with this content and size is hidden. */
    fun contains(hash: String, sizeBytes: Long): Boolean = synchronized(lock) {
        load().any { it.hash == hash && it.sizeBytes == sizeBytes }
    }

    internal fun atRevision(expected: Long, action: () -> Boolean): Boolean = synchronized(lock) {
        revision.value == expected && action()
    }

    fun snapshot(): Pair<Long, List<HiddenPage>> = synchronized(lock) { revision.value to load() }

    fun add(page: HiddenPage) {
        synchronized(lock) {
            val updated = (listOf(page) + load().filterNot { it.hash == page.hash }).take(MAX_PAGES)
            save(updated)
            revisionFlow.value += 1
        }
        changesFlow.tryEmit(Unit)
    }

    fun remove(hashes: Collection<String>) {
        synchronized(lock) {
            save(load().filterNot { it.hash in hashes })
            revisionFlow.value += 1
        }
        changesFlow.tryEmit(Unit)
    }

    fun clear() {
        synchronized(lock) {
            save(emptyList())
            revisionFlow.value += 1
        }
        changesFlow.tryEmit(Unit)
    }

    private fun load(): List<HiddenPage> {
        pages?.let { return it }
        val loaded = runCatching {
            if (!file.exists()) {
                emptyList()
            } else {
                val array = JSONArray(file.readText())
                List(minOf(array.length(), MAX_PAGES)) { index ->
                    val item = array.getJSONObject(index)
                    HiddenPage(
                        hash = item.getString("hash"),
                        sizeBytes = item.getLong("size"),
                        addedAt = item.optLong("at"),
                        label = item.optString("label"),
                        fingerprint = item.optJSONObject("visual")?.let { visual ->
                            runCatching {
                                HiddenPageFingerprint(visual.getInt("v"), visual.getDouble("aspect"),
                                    java.util.Base64.getDecoder().decode(visual.getString("samples")))
                                    .takeIf { it.isValid() }
                            }.getOrNull()
                        },
                    )
                }
            }
        }.getOrDefault(emptyList())
        pages = loaded
        return loaded
    }

    private fun save(value: List<HiddenPage>) {
        val array = JSONArray()
        value.forEach { page ->
            val item = JSONObject().put("hash", page.hash).put("size", page.sizeBytes)
                .put("at", page.addedAt).put("label", page.label)
            page.fingerprint?.let { visual ->
                item.put("visual", JSONObject().put("v", visual.version).put("aspect", visual.aspect)
                    .put("samples", java.util.Base64.getEncoder().encodeToString(visual.samples)))
            }
            array.put(item)
        }
        file.parentFile?.let {
            if (!it.isDirectory && !it.mkdirs()) throw java.io.IOException("Cannot create hidden-pages directory")
        }
        val temporary = File(file.parentFile, "${file.name}.tmp")
        try {
            java.io.FileOutputStream(temporary).use { stream ->
                stream.write(array.toString().toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            java.nio.file.Files.move(temporary.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            pages = value
        } finally {
            temporary.delete()
        }
    }

    private companion object {
        const val FILE_NAME = "hidden_pages.json"
        const val MAX_PAGES = 500
    }
}
