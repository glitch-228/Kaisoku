package org.koitharu.kotatsu.reader.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class HiddenPageContent(val hash: String, val size: Long, val fingerprint: HiddenPageFingerprint?)

/** Owns only derived decisions for already-loaded files. Rule changes never fetch a page. */
internal class HiddenPageScanner(
    private val store: HiddenPagesStore,
    scope: CoroutineScope,
    private val enabled: () -> Boolean,
    policyChanges: Flow<Unit>,
    private val read: suspend (String, Boolean) -> HiddenPageContent?,
) {
    private val mutex = Mutex()
    private val references = LinkedHashMap<Long, String>()
    private val decisionLock = Any()
    private val owners = HashMap<Long, String>()
    private val hidden = MutableStateFlow<Set<Long>>(emptySet())
    val ids = hidden.asStateFlow()
    private val updates = MutableStateFlow(0L)
    val changes = updates.asStateFlow()
    @Volatile private var generation = 0L

    init {
        scope.launch {
            merge(store.revision.map { Unit }, policyChanges).collectLatest {
                generation++
                val active = if (enabled()) store.all().mapTo(HashSet()) { it.hash } else emptySet()
                synchronized(decisionLock) {
                    val keep = if (enabled()) hidden.value.filterTo(HashSet()) { owners[it] in active } else emptySet()
                    owners.keys.retainAll(keep)
                    hidden.value = keep
                    updates.update { it + 1 }
                }
                val known = synchronized(references) { references.toList() }
                if (enabled()) for ((id, uri) in known) {
                    try {
                        check(id, uri)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: java.io.IOException) {
                        // One unavailable cached file must not kill future rule/settings observation.
                    }
                }
            }
        }
    }

    suspend fun check(pageId: Long, uri: String): Boolean {
        synchronized(references) {
            references.remove(pageId)
            references[pageId] = uri
            while (references.size > 256) references.remove(references.keys.first())
        }
        return mutex.withLock {
            if (!enabled()) return@withLock publish(pageId, null)
            val token = generation
            val (revision, rules) = store.snapshot()
            if (!enabled() || rules.isEmpty()) return@withLock publish(pageId, null)
            var content = read(uri, false) ?: return@withLock publish(pageId, null)
            var rule = rules.firstOrNull { it.hash == content.hash && it.sizeBytes == content.size }
            if ((rule != null && rule.fingerprint == null) || (rule == null && rules.any { it.fingerprint != null })) {
                val enriched = read(uri, true)
                if (enriched != null) {
                    if (enriched.hash != content.hash || enriched.size != content.size) return@withLock publish(pageId, null)
                    content = enriched
                }
            }
            val visualContent = content.fingerprint
            if (rule == null && visualContent != null) {
                rule = rules.firstOrNull { it.fingerprint?.let { visual ->
                    HiddenPageArtwork.matches(visual, visualContent)
                } == true }
            }
            store.atRevision(revision) {
                if (token != generation || !enabled()) return@atRevision false
                // The compare and upgrade share the store lock: a removed rule cannot be resurrected.
                if (rule != null && rule.fingerprint == null && content.fingerprint != null) {
                    store.add(rule.copy(fingerprint = content.fingerprint))
                    false // Recheck under the new revision before publishing a decision.
                } else publish(pageId, rule?.hash)
            }
        }
    }

    suspend fun hide(pageId: Long, uri: String, label: String): Boolean = mutex.withLock {
        val content = read(uri, true) ?: return@withLock false
        store.add(HiddenPage(content.hash, content.size, System.currentTimeMillis(), label, content.fingerprint))
        synchronized(references) { references[pageId] = uri }
        true
    }

    private fun publish(pageId: Long, rule: String?): Boolean = synchronized(decisionLock) {
        val before = hidden.value
        if (rule == null) owners.remove(pageId) else owners[pageId] = rule
        val after = if (rule != null) before + pageId else before - pageId
        if (after != before) {
            hidden.value = after
            updates.update { it + 1 }
        }
        rule != null
    }
}
