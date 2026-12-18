package org.koitharu.kotatsu.core.parser.updates

import org.koitharu.kotatsu.core.model.MangaSourceRegistry
import org.koitharu.kotatsu.core.model.ModuleMangaSource
import org.koitharu.kotatsu.core.parser.novel.NativeNovelSource
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import org.koitharu.kotatsu.parsers.modules.api.SourceDescriptor
import org.koitharu.kotatsu.parsers.modules.impl.NativeSourceModuleV2

/** Verified downloaded metadata overrides the compiled catalogue; metadata never supplies executable code. */
internal object NativeModuleCatalogue {
    private val legacyIds by lazy {
        MangaParserSource.entries.mapTo(HashSet()) { it.name } + NativeNovelSource.entries.map { it.name }
    }
    val bundledText by lazy { NativeSourceModuleV2.bundledTextCatalogue().associateBy { it.id } }
    @Volatile private var descriptors = emptyMap<String, SourceDescriptor>()
    fun get(id: String) = descriptors[id] ?: bundledText[id]
    fun publish(catalogue: List<SourceDescriptor>) {
        val combined = bundledText + catalogue.associateBy { it.id }
        descriptors = combined
        MangaSourceRegistry.replace("native-modules", combined.values.filterNot { it.id in legacyIds }
            .map(::ModuleMangaSource), revision = combined)
    }
}
