package org.koitharu.kotatsu.core.parser.updates

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.core.parser.lnreader.*
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.settings.sources.lnreader.LnReaderPluginReposRepository
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LnReaderAutomaticUpdates @Inject constructor(
    private val manager: LnReaderSourceManager,
    private val origins: ExtensionUpdateOrigins,
    private val repositories: LnReaderPluginReposRepository,
) {
    suspend fun refresh(settings: AppSettings): List<String> {
        val installed = manager.getInstalledSources().mapNotNull { source -> manager.findByPluginId(source.pluginId) }
        val byOrigin = installed.filterNot { origins.isDisabled("lnreader", it.pluginId) }.groupBy { origins.get("lnreader", it.pluginId) }
        val results = ArrayList<String>()
        byOrigin[null]?.takeIf { it.isNotEmpty() }?.let { results += "${it.size} novel plugins need an update repository selected in source settings" }
        for ((origin, sources) in byOrigin) {
            if (origin == null || repositories.findRepo(origin) == null) continue
            currentCoroutineContext().ensureActive()
            if (!settings.isAutoPluginsEnabled) break
            val repository = LNReaderRepository(manager.httpClient, LNReaderPluginInstaller { code, metadata ->
                val previous = sources.single { it.pluginId == metadata.id }
                check(settings.isAutoPluginsEnabled && origins.get("lnreader", metadata.id) == origin) { "Source update was disabled or changed" }
                check(manager.findByPluginId(metadata.id) == previous) { "Installed novel plugin changed during download" }
                validate(code, metadata.id)
                manager.install(code, metadata, previous) {
                    settings.isAutoPluginsEnabled && origins.get("lnreader", metadata.id) == origin
                }
            })
            try {
                val available = repository.fetchPluginIndex(origin).getOrThrow().associateBy { it.id }
                for (source in sources) {
                    currentCoroutineContext().ensureActive()
                    if (!settings.isAutoPluginsEnabled) break
                    val next = available[source.pluginId] ?: continue
                    if (!newerExtensionVersion(next.version, source.version)) continue
                    try {
                        repository.installPlugin(next).getOrThrow()
                        results += "${source.name}: updated"
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        results += "${source.name}: ${error.stackTraceToString().nativeParserDiagnostic().take(4000)}"
                    }
                }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { results += "Novel plugins: ${error.stackTraceToString().nativeParserDiagnostic().take(4000)}" }
        }
        return results
    }

    private suspend fun validate(code: String, id: String) = withTimeout(15_000) {
        // Module initialization may not browse sites, write plugin storage or invoke CAPTCHA.
        val offline = OkHttpClient.Builder().addInterceptor { throw java.io.IOException("Network unavailable during plugin validation") }.build()
        val engine = LNReaderEngine(LNReaderFetchBridge(offline, id, currentCoroutineContext()[kotlinx.coroutines.Job]))
        val context = engine.createPluginContext(code, id)
        try {
            val key = id.replace(Regex("[^a-zA-Z0-9_]"), "_")
            val compatible = context.evaluate<Boolean>("(function(){var p=globalThis.__plugin_$key; return !!p && " +
                "typeof p.parseNovel === 'function' && typeof p.parseChapter === 'function' && " +
                "typeof p.popularNovels === 'function' && typeof p.searchNovels === 'function';})()", "<update-validation>")
            require(compatible == true) { "Novel plugin requires a different host API" }
        } finally { context.close() }
    }
}
