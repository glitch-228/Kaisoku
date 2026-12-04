package org.koitharu.kotatsu.core.parser.updates

import org.koitharu.kotatsu.core.model.MangaSourceRegistry
import org.koitharu.kotatsu.core.model.ModuleMangaSource
import org.koitharu.kotatsu.core.parser.novel.NativeNovelSource
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import org.koitharu.kotatsu.parsers.modules.api.SourceDescriptor

/** Verified catalogue metadata survives evictable DEX; never invents readable code or enables a source. */
internal object NativeModuleCatalogue {
    private val bundledIds by lazy { MangaParserSource.entries.mapTo(HashSet()) { it.name } + NativeNovelSource.entries.map { it.name } }
    @Volatile private var descriptors = emptyMap<String, SourceDescriptor>()
    fun get(id: String) = descriptors[id]
    fun publish(catalogue: List<SourceDescriptor>) {
        descriptors = catalogue.associateBy { it.id }
        MangaSourceRegistry.replace("native-modules", catalogue.filterNot { it.id in bundledIds }.map(::ModuleMangaSource), revision = catalogue.toList())
    }
}
