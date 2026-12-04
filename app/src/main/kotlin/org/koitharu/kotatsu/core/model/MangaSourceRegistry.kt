package org.koitharu.kotatsu.core.model

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.koitharu.kotatsu.parsers.model.MangaSource

object MangaSourceRegistry {
    private val contributors = LinkedHashMap<String, List<MangaSource>>()
    private val revisions = HashMap<String, Any?>()
    @Volatile private var snapshot = emptyList<MangaSource>()
    @Volatile private var byName = emptyMap<String, MangaSource>()
    @Volatile var version: Int = 0
        private set
    val entries: List<MangaSource> get() = snapshot
    val updates = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun replaceAll(value: Collection<MangaSource>) = replace("plugins", value)

    @Synchronized fun replace(contributor: String, value: Collection<MangaSource>, revision: Any? = null) {
        val next = value.toList()
        val changedMetadata = revisions[contributor] != revision
        if (same(contributors[contributor], next) && !changedMetadata) return
        revisions[contributor] = revision
        contributors[contributor] = next
        val merged = LinkedHashMap<String, MangaSource>()
        contributors.values.forEach { sources -> sources.forEach { merged.putIfAbsent(it.name, it) } }
        val list = merged.values.toList()
        if (same(snapshot, list) && !changedMetadata) return
        byName = merged
        snapshot = list
        version++
        updates.tryEmit(Unit)
    }

    private fun same(first: List<MangaSource>?, second: List<MangaSource>): Boolean = first != null &&
        first.size == second.size && first.indices.all { index ->
            val a = first[index]; val b = second[index]
            if (a is ModuleMangaSource && b is ModuleMangaSource) a.descriptor == b.descriptor else a == b
        }

    fun resolve(name: String): MangaSource? {
        byName[name]?.let { return it }
        val list = snapshot
        list.firstOrNull { it is PluginMangaSource && it.sourceName == name }?.let { return it }
        if (':' in name) {
            val shortName = name.substringAfter(':')
            // Legacy aliases belong only to plugin identities, never to dynamic native IDs.
            list.firstOrNull { it is PluginMangaSource && (it.name == shortName || it.sourceName == shortName) }?.let { return it }
        }
        return null
    }
}
