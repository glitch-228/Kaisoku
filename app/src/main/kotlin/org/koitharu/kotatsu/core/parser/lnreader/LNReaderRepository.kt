/*
 * Copyright 2026 Kototoro contributors (https://github.com/skepsun/kototoro)
 * Licensed under Apache License, Version 2.0. Ported to Kaisoku for
 * LNReader plugin support; storage coupling replaced with a plain
 * installation callback.
 */
package org.koitharu.kotatsu.core.parser.lnreader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Manages LNReader plugin repositories.
 *
 * Fetches the plugin index (plugins.min.json) and downloads individual JS bundles.
 * Installation into local storage is delegated to [installer].
 */
class LNReaderRepository(
	private val httpClient: OkHttpClient,
	private val installer: LNReaderPluginInstaller,
    private val onInstalled: (LNReaderPluginInfo) -> Unit = {},
) {

	companion object {
		private const val TAG = "LNReaderRepository"

		/** Official LNReader plugin repository (preset/recommended). */
		const val OFFICIAL_REPO_URL =
			"https://raw.githubusercontent.com/LNReader/lnreader-plugins/plugins/v3.0.0/.dist/plugins.min.json"

		/** Recommended repositories — always shown even if user hasn't added them. */
		val PRESET_REPOS = listOf(
			RepoEntry(
				url = OFFICIAL_REPO_URL,
				label = "LNReader Official",
			),
		)
	}

	/**
	 * Fetch and parse the plugin index from a repository URL.
	 */
    private val transport = org.koitharu.kotatsu.core.parser.updates.NativeParserTransport(
        org.koitharu.kotatsu.core.parser.updates.NativeParserTransport.strictClient(httpClient))

    suspend fun fetchPluginIndex(repoUrl: String): Result<List<LNReaderPluginInfo>> = withContext(Dispatchers.IO) {
        try {
            val bytes = transport.bytes(org.koitharu.kotatsu.core.parser.updates.checkedParserUrl(repoUrl), 6 * 1024 * 1024)
            val plugins = parsePluginIndex(bytes.toString(Charsets.UTF_8)).map { it.copy(repositoryUrl = repoUrl) }
            require(plugins.map { it.id }.distinct().size == plugins.size) { "Repository repeats a novel source identity" }
            Result.success(plugins)
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) { Result.failure(error) }
    }

    suspend fun installPlugin(plugin: LNReaderPluginInfo): Result<Long> = withContext(Dispatchers.IO) {
        try {
            val bytes = transport.bytes(org.koitharu.kotatsu.core.parser.updates.checkedParserUrl(plugin.url), 8 * 1024 * 1024)
            val code = bytes.toString(Charsets.UTF_8)
            require(LNReaderPluginMetadata.extractFromCode(code, plugin.id) != null) { "Downloaded novel plugin is not JavaScript" }
            val result = installer.install(code, LNReaderPluginMetadata(plugin.id, plugin.name, plugin.site,
                plugin.version, plugin.lang, plugin.iconUrl))
            if (result.isSuccess) onInstalled(plugin)
            result
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (error: Exception) { Result.failure(error) }
    }

	private fun parsePluginIndex(json: String): List<LNReaderPluginInfo> {
		val array = JSONArray(json)
		val plugins = mutableListOf<LNReaderPluginInfo>()

		for (i in 0 until array.length()) {
			val obj = array.optJSONObject(i) ?: continue
			plugins.add(
				LNReaderPluginInfo(
					id = obj.optString("id", ""),
					name = obj.optString("name", ""),
					site = obj.optString("site", ""),
					lang = obj.optString("lang", ""),
					version = obj.optString("version", ""),
					url = obj.optString("url", ""),
					iconUrl = obj.optString("iconUrl", ""),
				)
			)
		}

		return plugins.filter { it.id.isNotBlank() && it.url.isNotBlank() }
	}
}

fun interface LNReaderPluginInstaller {

	/**
	 * Store the downloaded JS bundle as a novel source; return the new row id.
	 */
	suspend fun install(jsContent: String, metadataOverride: LNReaderPluginMetadata): Result<Long>
}

/**
 * A single plugin entry from the repository index.
 */
data class LNReaderPluginInfo(
	val id: String,
	val name: String,
	val site: String,
	val lang: String,
	val version: String,
	val url: String,
	val iconUrl: String,
    val repositoryUrl: String? = null,
)

/**
 * A preset repository entry.
 */
data class RepoEntry(
	val url: String,
	val label: String,
)
