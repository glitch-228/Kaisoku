package org.koitharu.kotatsu.settings.sources.manage.plugins

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.koitharu.kotatsu.core.parser.updates.nativeParserDiagnostic as orgDiagnostic
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.parser.DynamicParserManager
import org.koitharu.kotatsu.core.parser.PluginFileLoader
import org.koitharu.kotatsu.core.parser.mihon.repo.MihonExtensionRepoRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UpdatePluginsProvider @Inject constructor(
	@ApplicationContext private val context: Context,
	@BaseHttpClient private val okHttpClient: OkHttpClient,
	private val mihonRepoRepository: MihonExtensionRepoRepository,
    private val origins: org.koitharu.kotatsu.core.parser.updates.ExtensionUpdateOrigins,
    private val novelUpdates: org.koitharu.kotatsu.core.parser.updates.LnReaderAutomaticUpdates,
) {
	private val mutex = Mutex()
	private val prefs by lazy {
		context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
	}

	suspend fun runAutoUpdate(settings: AppSettings, force: Boolean = false): List<String> {
        val reports = ArrayList<String>()
		if (!settings.isAutoPluginsEnabled || !mutex.tryLock()) return emptyList()
		try {
			withContext(Dispatchers.IO) {
				val now = System.currentTimeMillis()
				if (now - settings.lastAutoPlugins < (if (force) 60_000L else COOLDOWN)) return@withContext
				settings.lastAutoPlugins = now
				val installed = DynamicParserManager.getInstalledPlugins(context).toSet()
				if (installed.isNotEmpty()) {
					val meta = readAndCleanDto(installed)
                    val unknown = installed.count { it !in meta }
                    if (unknown > 0) reports += "$unknown JAR plugins need an update repository selected in Manage plugins"
					if (meta.isNotEmpty()) {
						val pluginsDir = PluginFileLoader.pluginsDir(context)
                        // Bound metadata/download work; publication remains serialized by AtomicCodeFile.
                        val permits = kotlinx.coroutines.sync.Semaphore(2)
						val results = installed.map { jarName ->
							async { permits.withPermit {
								val info = meta[jarName] ?: return@withPermit null
								val release = requestRelease(info.repository, jarName) ?: return@withPermit null
								if (release.tag == info.tag) return@withPermit null
								if (replacePlugin(release.downloadUrl, File(pluginsDir, jarName)) {
                                    settings.isAutoPluginsEnabled && readDto()[jarName] == info
                                }) {
									jarName to RemoteReleaseDto(repository = info.repository, tag = release.tag)
								} else {
									null
								}
                            } }
						}.awaitAll().filterNotNull()
						if (results.isNotEmpty()) {
							results.forEach { (name, dto) -> meta[name] = dto }
							writeDto(meta)
							reloadPlugins(pluginsDir)
						}
					}
				}
                if (settings.isAutoPluginsEnabled) reports += updateInstalledMihonExtensions(settings)
                if (settings.isAutoPluginsEnabled) reports += novelUpdates.refresh(settings)
			}
		} finally {
			mutex.unlock()
		}
        return reports
	}

	/**
	 * Auto-update also covers installed Mihon-style APK extensions: for each configured repo, fetch
	 * its index and install any entry whose version is newer than what is already on the device.
	 * Repos and individual extensions that fail are skipped rather than aborting the run.
	 */
    private suspend fun updateInstalledMihonExtensions(settings: AppSettings): List<String> {
        val reports = ArrayList<String>()
        val seen = HashSet<String>()
        for (repo in mihonRepoRepository.getRepos()) {
            if (!settings.isAutoPluginsEnabled) break
            val descriptors = runCatchingCancellable { mihonRepoRepository.getExtensions(repo.baseUrl) }.getOrElse {
                reports += "${repo.name}: ${it.stackTraceToString().orgDiagnostic()}"
                emptyList()
            }
            for (descriptor in descriptors) {
                if (!settings.isAutoPluginsEnabled) break
                if (!descriptor.isInstalledPrivately && !(descriptor.isInstalledExternally && settings.useAndroidInstalledExtensions)) continue
                val id = descriptor.extension.pkgName
                val origin = origins.get("mihon", id)
                if (origins.isDisabled("mihon", id)) continue
                if (origin == null) {
                    if (seen.add(id)) reports += "${descriptor.extension.name}: choose an update repository in source settings"
                    continue
                }
                if (!descriptor.hasUpdate || origin != repo.baseUrl) continue
                val previous = mihonRepoRepository.installedVersionCode(id)
                runCatchingCancellable {
                    val result = mihonRepoRepository.installExtension(descriptor.extension) {
                        settings.isAutoPluginsEnabled && origins.get("mihon", id) == origin &&
                            mihonRepoRepository.findRepo(origin) != null && mihonRepoRepository.installedVersionCode(id) == previous
                    }
                    check(result == org.koitharu.kotatsu.core.parser.mihon.repo.MihonPrivateExtensionStore.InstallResult.Success) {
                        "Extension installation failed: $result"
                    }
                    reports += "${descriptor.extension.name}: updated"
                }.onFailure { reports += "${descriptor.extension.name}: ${it.stackTraceToString().orgDiagnostic()}" }
            }
        }
        return reports
    }

	suspend fun installPlugin(release: ExternalPluginDto, fileName: String): Boolean =
		withContext(Dispatchers.Default) {
			runCatchingCancellable {
				val pluginsDir = PluginFileLoader.pluginsDir(context)
				val outFile = File(pluginsDir, fileName)
				val ok = replacePlugin(release.downloadUrl, outFile)
				if (!ok) throw IOException()
				saveDto(fileName, release.repository, release.tag)
				reloadPlugins(pluginsDir)
			}.isSuccess
		}

	private fun reloadPlugins(pluginsDir: File) {
		DynamicParserManager.loadParsersFromDirectory(context, pluginsDir)
	}

	suspend fun requestRelease(repository: String): ExternalPluginDto? {
		val tag = requestTag(repository) ?: return null
		return requestPlugin(repository, tag)
	}

	/** The latest release asset for an installed jar: the one with the same file name, or the only one. */
	suspend fun requestRelease(repository: String, jarName: String): ExternalPluginDto? {
		val tag = requestTag(repository) ?: return null
		val assets = requestPlugins(repository, tag)
		return assets.firstOrNull { it.fileName.equals(jarName, ignoreCase = true) }
	}

	suspend fun requestPlugins(repository: String, tag: String): List<ExternalPluginDto> {
		return runCatchingCancellable {
			val (owner, repoName) = splitRepository(repository) ?: return emptyList()
			val url = HttpUrl.Builder()
				.scheme("https")
				.host("api.github.com")
				.addPathSegments("repos/$owner/$repoName/releases/tags/$tag")
				.build()
			okHttpClient.newCall(Request.Builder().get().url(url).build()).await().use { response ->
				if (!response.isSuccessful) return emptyList()
				val body = response.body.string()
				if (body.isBlank()) return emptyList()
				findJarAssets(JSONObject(body).optJSONArray("assets")).map { (name, downloadUrl) ->
					ExternalPluginDto(repository, tag, name, downloadUrl)
				}
			}
		}.getOrDefault(emptyList())
	}

	suspend fun requestTag(repository: String): String? {
		return runCatchingCancellable {
			val request = Request.Builder()
				.get()
				.url("https://github.com/$repository/releases/latest")
				.build()
			okHttpClient.newCall(request).await().use { response ->
				if (!response.isSuccessful) return null
				val pathSegments = response.request.url.pathSegments
				val tagIndex = pathSegments.indexOf("tag")
				val tag = if (tagIndex >= 0) pathSegments.getOrNull(tagIndex + 1)
				else pathSegments.lastOrNull()
				tag?.takeIf { it.isNotBlank() }
			}
		}.getOrNull()
	}

	suspend fun requestPlugin(repository: String, tag: String): ExternalPluginDto? {
		return runCatchingCancellable {
			val (owner, repoName) = splitRepository(repository) ?: return null
			val url = HttpUrl.Builder()
				.scheme("https")
				.host("api.github.com")
				.addPathSegments("repos/$owner/$repoName/releases/tags/$tag")
				.build()
			val request = Request.Builder()
				.get().url(url)
				.build()
			okHttpClient.newCall(request).await().use { response ->
				if (!response.isSuccessful) return null
				val body = response.body.string()
				if (body.isBlank()) return null
				val json = JSONObject(body)
				val asset = findPlugin(json.optJSONArray("assets")) ?: return null
				ExternalPluginDto(repository, tag, asset.first, asset.second)
			}
		}.getOrNull()
	}

	fun normalizeRepository(input: String): String? {
		val trimmed = input.trim().takeIf { it.isNotEmpty() } ?: return null
		return (GITHUB_URL_REGEX.matchEntire(trimmed) ?: REPOSITORY_REGEX.matchEntire(trimmed))
			?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }
	}

	fun splitRepository(repository: String): Pair<String, String>? {
		val parts = repository.split('/', limit = 2)
		if (parts.size < 2) return null
		val owner = parts[0].trim()
		val repo = parts[1].trim()
		if (owner.isBlank() || repo.isBlank()) return null
		return owner to repo
	}

	fun findPlugin(assets: JSONArray?): Pair<String, String>? {
		assets ?: return null
		for (i in 0 until assets.length()) {
			val asset = assets.optJSONObject(i) ?: continue
			val name = asset.optString("name")
			val url = asset.optString("browser_download_url")
			if (name.endsWith(".jar", true) && url.isNotBlank()) {
				return name to url
			}
		}
		return null
	}

	suspend fun replacePlugin(url: String, dest: File, canCommit: () -> Boolean = { true }): Boolean {
		return runCatchingCancellable {
			val request = Request.Builder().get().url(url).build()
			okHttpClient.newCall(request).await().use { response ->
				if (!response.isSuccessful) throw IOException()
				PluginFileLoader.copyFromStream(dest, response.body.byteStream(), canCommit)
			}
		}.isSuccess
	}

	fun readAndCleanDto(installedFiles: Set<String>): MutableMap<String, RemoteReleaseDto> {
		val meta = readDto()
		if (meta.keys.retainAll(installedFiles)) {
			writeDto(meta)
		}
		return meta
	}

	fun saveDto(fileName: String, repository: String, tag: String) {
		updateDto {
			it[fileName] = RemoteReleaseDto(repository, tag)
		}
	}

	fun clearDto(fileName: String) {
		updateDto {
			it.remove(fileName)
		}
	}

	private fun updateDto(block: (MutableMap<String, RemoteReleaseDto>) -> Unit) {
		val meta = readDto()
		block(meta)
		writeDto(meta)
	}

	fun readDto(): MutableMap<String, RemoteReleaseDto> {
		val raw = prefs.getString(PREFS_KEY, null).orEmpty()
		if (raw.isBlank()) {
			return LinkedHashMap()
		}
		return runCatching {
			val json = JSONObject(raw)
			val out = LinkedHashMap<String, RemoteReleaseDto>(json.length())
			val keys = json.keys()
			while (keys.hasNext()) {
				val key = keys.next()
				val obj = json.optJSONObject(key) ?: continue
				val repository = obj.optString(KEY_REPOSITORY)
				val tag = obj.optString(KEY_TAG)
				if (repository.isNotBlank() && tag.isNotBlank()) {
					out[key] = RemoteReleaseDto(repository, tag)
				}
			}
			out
		}.getOrElse { LinkedHashMap() }
	}

	fun writeDto(meta: Map<String, RemoteReleaseDto>) {
		val json = JSONObject()
		meta.forEach { (fileName, value) ->
			json.put(
				fileName,
				JSONObject()
					.put(KEY_REPOSITORY, value.repository)
					.put(KEY_TAG, value.tag),
			)
		}
		prefs.edit {
			putString(PREFS_KEY, json.toString())
		}
	}

	companion object {

		fun findJarAssets(assets: JSONArray?): List<Pair<String, String>> {
			assets ?: return emptyList()
			return (0 until assets.length()).mapNotNull { i ->
				val asset = assets.optJSONObject(i) ?: return@mapNotNull null
				val name = asset.optString("name")
				val url = asset.optString("browser_download_url")
				(name to url).takeIf { name.endsWith(".jar", ignoreCase = true) && url.isNotBlank() }
			}
		}

		private const val PREFS_NAME = "plugins_manage"
		private const val PREFS_KEY = "github_meta"
		private const val KEY_REPOSITORY = "repository"
		private const val KEY_TAG = "tag"
		private const val COOLDOWN = 6L * 60 * 60 * 1000 // shared source-update cadence
		val REPOSITORY_REGEX = Regex("""^\s*([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\.git)?\s*$""")
		val GITHUB_URL_REGEX = Regex(
			"""(?i)^\s*(?:https?://)?(?:www\.)?github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\.git)?(?:/.*)?\s*$""",
		)
	}
}
