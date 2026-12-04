package org.koitharu.kotatsu.core.parser

import okhttp3.Headers
import okhttp3.Interceptor
import org.koitharu.kotatsu.core.prefs.SourceSettings
import org.koitharu.kotatsu.parsers.MangaParserAuthProvider
import org.koitharu.kotatsu.parsers.config.ConfigKey
import org.koitharu.kotatsu.parsers.model.Favicons

/** Host presentation/network capability shared by bundled and updateable native sources. */
interface NativeSourceRepository : MangaRepository, Interceptor, MirrorableRepository {
    override val source: org.koitharu.kotatsu.parsers.model.MangaSource
    fun invalidateSourceCache() { (this as? CachingMangaRepository)?.invalidateCache() }
    fun getConfig(): SourceSettings
    fun getConfigKeys(): List<ConfigKey<*>>
    fun getRequestHeaders(): Headers
    fun getAuthProvider(): MangaParserAuthProvider?
    suspend fun getFavicons(): Favicons
    fun getAvailableMirrors(): List<String>
    fun isSlowdownEnabled(): Boolean = getConfig().isSlowdownEnabled
}
