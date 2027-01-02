package org.koitharu.kotatsu.core.parser

import android.net.Uri
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.parser.lnreader.LNReaderPluginInfo
import org.koitharu.kotatsu.core.parser.lnreader.LNReaderPluginInstaller
import org.koitharu.kotatsu.core.parser.lnreader.LNReaderRepository
import org.koitharu.kotatsu.core.parser.lnreader.LnReaderMangaSource
import org.koitharu.kotatsu.core.parser.lnreader.LnReaderSourceManager
import org.koitharu.kotatsu.core.parser.lnreader.matchesNovelWebsite
import org.koitharu.kotatsu.core.parser.lnreader.isKnownRulateSourceReplacement
import org.koitharu.kotatsu.core.parser.mihon.MihonExtensionManager
import org.koitharu.kotatsu.core.parser.mihon.MihonMangaSource
import org.koitharu.kotatsu.core.parser.mihon.MihonSourceRegistry
import org.koitharu.kotatsu.core.parser.mihon.repo.MihonAvailableExtension
import org.koitharu.kotatsu.core.parser.mihon.repo.MihonExtensionRepoRepository
import org.koitharu.kotatsu.core.parser.mihon.repo.MihonPrivateExtensionStore
import org.koitharu.kotatsu.core.parser.updates.ExtensionUpdateOrigins
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.settings.sources.lnreader.LnReaderPluginReposRepository
import javax.inject.Inject
import javax.inject.Singleton

internal data class LinkSourceCandidate(
    val source: MangaSource,
    val novel: LNReaderPluginInfo? = null,
    val extension: MihonAvailableExtension? = null,
) {
    val needsInstall: Boolean get() = novel != null || extension != null
}

internal class LinkSourceRecoveryRequired(
    val uri: Uri,
    val candidates: List<LinkSourceCandidate>,
) : IllegalStateException("A source must be selected or enabled to open this link")

/** Only installed sources and repositories already configured by the user participate. */
@Singleton
class LinkSourceRecovery @Inject constructor(
    private val novels: LnReaderSourceManager,
    private val novelRepos: LnReaderPluginReposRepository,
    private val extensions: MihonExtensionManager,
    private val extensionRepos: MihonExtensionRepoRepository,
    private val sources: MangaSourcesRepository,
    private val settings: AppSettings,
    private val origins: ExtensionUpdateOrigins,
) {
    internal suspend fun installedFor(link: HttpUrl): List<MangaSource> {
        return (novels.getInstalledSources().filter { matchesNovelWebsite(link, it.site) } +
            extensions.getInstalledSources().filter {
                matchesNovelWebsite(link, MihonSourceRegistry.getDefaultReferer(it))
            }).filter(settings.sourceContentPolicy::allows).distinctBy { it.name }
    }

    internal suspend fun ensureEnabled(uri: Uri, source: MangaSource) {
        check(settings.sourceContentPolicy.allows(source)) { "This source is hidden by your content settings" }
        if (!isInstalled(source)) {
            val candidates = available(sourceName = source.name)
            if (candidates.isNotEmpty()) throw LinkSourceRecoveryRequired(uri, candidates)
            throw org.koitharu.kotatsu.parsers.exception.NotFoundException("Source is not installed", uri.toString())
        }
        if (!isEnabled(source)) throw LinkSourceRecoveryRequired(uri, listOf(LinkSourceCandidate(source)))
    }

    internal suspend fun isInstalled(source: MangaSource): Boolean = when (source) {
        is LnReaderMangaSource -> novels.findByPluginId(source.pluginId) != null
        is org.koitharu.kotatsu.core.parser.lnreader.UnresolvedLnReaderSource ->
            novels.findByPluginId(source.pluginId) != null
        is MihonMangaSource -> extensions.resolve(source)?.catalogueSource != null
        else -> true
    }

    internal suspend fun refreshNovels() = novels.reload()

    internal suspend fun isKnownReplacement(from: String?, to: String): Boolean {
        val pluginId = LnReaderMangaSource.extractPluginId(to) ?: return false
        return isKnownRulateSourceReplacement(from, to, novels.findByPluginId(pluginId)?.site)
    }

    internal suspend fun available(sourceName: String? = null, link: HttpUrl? = null): List<LinkSourceCandidate> {
        require(sourceName != null || link != null)
        val result = ArrayList<LinkSourceCandidate>()
        // Reading a configured catalogue sends no title or target link to it.
        withTimeoutOrNull(8_000L) {
            if (sourceName == null || sourceName.startsWith(LnReaderMangaSource.NAME_PREFIX)) {
                val repository = novelRepository()
                for (repo in novelRepos.snapshot().take(4)) {
                    val entries = repository.fetchPluginIndex(repo.url).getOrNull().orEmpty()
                    for (entry in entries) {
                        val source = LnReaderMangaSource(entry.id, entry.name, entry.lang, entry.site)
                        if ((sourceName == source.name || isKnownRulateSourceReplacement(sourceName, source.name, entry.site) ||
                                sourceName == null && matchesNovelWebsite(checkNotNull(link), entry.site)) &&
                            settings.sourceContentPolicy.allows(source) && !isInstalled(source)) {
                            result += LinkSourceCandidate(source, novel = entry)
                        }
                    }
                }
            }
            if (sourceName == null || sourceName.startsWith("mihon:")) {
                for (repo in extensionRepos.getRepos().take(4)) {
                    val entries = runCatchingCancellable { extensionRepos.getExtensions(repo.baseUrl) }.getOrNull().orEmpty()
                    for (descriptor in entries) for (entry in descriptor.extension.sources) {
                        val source = MihonMangaSource(descriptor.extension.pkgName, entry.id, entry.name,
                            entry.lang, descriptor.extension.isNsfw)
                        if ((sourceName == source.name || sourceName == null && matchesNovelWebsite(checkNotNull(link), entry.baseUrl)) &&
                            settings.sourceContentPolicy.allows(source) && !isInstalled(source)) {
                            result += LinkSourceCandidate(source, extension = descriptor.extension)
                        }
                    }
                }
            }
        }
        return result.distinctBy { it.source.name to (it.novel?.repositoryUrl ?: it.extension?.repo?.baseUrl) }.take(12)
    }

    /** Called only after the user chose this exact entry in the source recovery dialog. */
    internal suspend fun prepare(candidate: LinkSourceCandidate): MangaSource = prepareLinkSource(
        isAllowed = {
            settings.sourceContentPolicy.allows(candidate.source) &&
                (candidate.novel?.repositoryUrl?.let { novelRepos.findRepo(it) != null } ?: true) &&
                (candidate.extension?.repo?.baseUrl?.let { extensionRepos.findRepo(it) != null } ?: true)
        },
        install = { canCommit ->
            candidate.novel?.let { plugin ->
                checkNotNull(plugin.repositoryUrl)
                check(!isInstalled(candidate.source)) { "The selected source changed; open the link again" }
                novelRepository(expectedAbsent = true, canCommit = canCommit).installPlugin(plugin).getOrThrow()
                sources.refreshInstalledLnReaderSources()
            }
            candidate.extension?.let { extension ->
                check(!isInstalled(candidate.source)) { "The selected source changed; open the link again" }
                val previousVersion = extensionRepos.installedVersionCode(extension.pkgName)
                val result = extensionRepos.installExtension(extension) {
                    canCommit() && extensionRepos.installedVersionCode(extension.pkgName) == previousVersion
                }
                check(result == MihonPrivateExtensionStore.InstallResult.Success) { "Extension install failed: $result" }
                sources.refreshInstalledMihonSources()
            }
        },
        resolve = {
            val source = MangaSource(candidate.source.name)
            check(source.name == candidate.source.name && isInstalled(source)) { "The selected source is not installed" }
            source
        },
        enable = { source -> sources.setSourcesEnabled(listOf(source), true) },
    )

    private suspend fun isEnabled(source: MangaSource): Boolean =
        (settings.isAllSourcesEnabled && source !is org.koitharu.kotatsu.core.model.ModuleMangaSource) ||
            sources.observeIsEnabled(source).first()

    private fun novelRepository(expectedAbsent: Boolean = false, canCommit: () -> Boolean = { true }) = LNReaderRepository(
        novels.httpClient,
        LNReaderPluginInstaller { code, metadata -> novels.install(code, metadata, canCommit = canCommit, expectedAbsent = expectedAbsent) },
        onInstalled = { plugin -> plugin.repositoryUrl?.let { origins.bind("lnreader", plugin.id, it) } },
    )
}
