package org.koitharu.kotatsu.settings.sources

import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.parser.updates.ExtensionUpdateOrigins
import org.koitharu.kotatsu.core.parser.lnreader.LnReaderMangaSource
import org.koitharu.kotatsu.core.parser.lnreader.UnresolvedLnReaderSource
import org.koitharu.kotatsu.core.parser.mihon.MihonMangaSource
import org.koitharu.kotatsu.core.parser.mihon.repo.MihonExtensionRepoRepository
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.settings.sources.lnreader.LnReaderPluginReposRepository

internal fun SourceSettingsFragment.extensionOriginPreference(
    source: MangaSource, origins: ExtensionUpdateOrigins,
    novels: LnReaderPluginReposRepository, manga: MihonExtensionRepoRepository,
): Preference? {
    val key = when (source) {
        is LnReaderMangaSource -> "lnreader" to source.pluginId
        is UnresolvedLnReaderSource -> "lnreader" to source.pluginId
        is MihonMangaSource -> "mihon" to source.packageName
        else -> return null
    }
    fun summary(): String = if (origins.isDisabled(key.first, key.second)) getString(R.string.disabled)
        else origins.get(key.first, key.second) ?: getString(R.string.source_update_origin_choose)
    return Preference(requireContext()).apply {
        isPersistent = false
        setTitle(R.string.source_update_origin)
        summary = summary()
        setOnPreferenceClickListener {
            val choices = if (key.first == "lnreader") novelsRepos(novels) else manga.getRepos().map { it.name to it.baseUrl }
            val preference = this
            fun save(index: Int) {
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            if (index == choices.size) origins.remove(key.first, key.second)
                            else origins.bind(key.first, key.second, choices[index].second)
                        }
                        if (view != null) preference.summary = summary()
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        if (view != null) MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.error)
                            .setMessage(error.message).setPositiveButton(android.R.string.ok, null).show()
                    }
                }
            }
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.source_update_origin)
                .setItems((choices.map { it.first } + getString(R.string.disable)).toTypedArray()) { _, index ->
                    if (index == choices.size) save(index)
                    else MaterialAlertDialogBuilder(requireContext()).setTitle(choices[index].first)
                        .setMessage(getString(R.string.source_update_origin_consent) + "\n\n" + choices[index].second)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ -> if (view != null) save(index) }.show()
                }.setNegativeButton(android.R.string.cancel, null).show()
            true
        }
    }
}

private fun novelsRepos(repository: LnReaderPluginReposRepository): List<Pair<String, String>> = repository.snapshot().map { it.label to it.url }
