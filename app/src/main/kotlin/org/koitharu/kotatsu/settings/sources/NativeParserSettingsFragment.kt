package org.koitharu.kotatsu.settings.sources

import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.parser.updates.NativeParserRepository
import org.koitharu.kotatsu.core.parser.updates.NativeParserUpdates
import org.koitharu.kotatsu.core.parser.updates.SourceUpdateRestartActivity
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.core.parser.updates.nativeParserDiagnostic
import javax.inject.Inject

@AndroidEntryPoint
class NativeParserSettingsFragment : BasePreferenceFragment(R.string.native_parsers_title) {
    @Inject lateinit var updates: NativeParserUpdates
    private lateinit var repositories: PreferenceCategory
    private lateinit var diagnostics: Preference
    private lateinit var check: Preference
    private lateinit var restart: Preference
    private val jobs = ArrayList<Job>()
    private var dialog: AlertDialog? = null
    private var generation = 0
    private var previewGeneration = 0

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(context)
        preferenceScreen.addPreference(SwitchPreferenceCompat(context).apply {
            key = AppSettings.KEY_NATIVE_PARSER_UPDATES
            setTitle(R.string.native_parsers_enable)
            setSummary(if (Build.VERSION.SDK_INT >= 26) R.string.native_parsers_summary else R.string.native_parsers_android)
            setDefaultValue(true)
            isEnabled = Build.VERSION.SDK_INT >= 26
            setOnPreferenceChangeListener { _, value ->
                check.isEnabled = value == true || settings.isAutoPluginsEnabled
                true
            }
        })
        preferenceScreen.addPreference(SwitchPreferenceCompat(context).apply {
            key = AppSettings.KEY_UPDATE_CHECKS_WIFI
            setTitle(R.string.wifi_only)
            setSummary(R.string.update_checks_wifi_summary)
            setDefaultValue(settings.isUpdateChecksWifiOnly)
            isEnabled = Build.VERSION.SDK_INT >= 26 || settings.isAutoPluginsEnabled
        })
        preferenceScreen.addPreference(Preference(context).apply {
            setTitle(R.string.native_parsers_add)
            isEnabled = Build.VERSION.SDK_INT >= 26
            setOnPreferenceClickListener { addRepository(); true }
        })
        check = Preference(context).apply {
            setTitle(R.string.native_parsers_check)
            setSummary(R.string.native_parsers_check_summary)
            isEnabled = (Build.VERSION.SDK_INT >= 26 && settings.isNativeParserUpdatesEnabled) || settings.isAutoPluginsEnabled
            setOnPreferenceClickListener { updates.checkNow(); true }
        }
        preferenceScreen.addPreference(check)
        restart = Preference(context).apply {
            setTitle(R.string.native_parsers_restart_button)
            isVisible = updates.restartRequired.value
            setOnPreferenceClickListener { SourceUpdateRestartActivity.restart(requireContext()); true }
        }
        preferenceScreen.addPreference(restart)
        repositories = PreferenceCategory(context).apply {
            setTitle(R.string.native_parsers_repositories)
            setSummary(R.string.native_parsers_priority_summary)
        }
        preferenceScreen.addPreference(repositories)
        diagnostics = Preference(context).apply {
            setTitle(R.string.native_parsers_diagnostics)
            setSummary(R.string.native_parsers_no_diagnostics)
            setOnPreferenceClickListener {
                val text = updates.report.value.ifBlank { getString(R.string.native_parsers_no_diagnostics) }
                details(getString(R.string.native_parsers_diagnostics), text)
                true
            }
        }
        preferenceScreen.addPreference(diagnostics)
        preferenceScreen.addPreference(Preference(context).apply {
            setTitle(R.string.native_parsers_reset)
            setSummary(R.string.native_parsers_restart)
            setOnPreferenceClickListener {
                settings.isNativeParserUpdatesEnabled = false
                findPreference<SwitchPreferenceCompat>(AppSettings.KEY_NATIVE_PARSER_UPDATES)?.isChecked = false
                check.isEnabled = settings.isAutoPluginsEnabled
                true
            }
        })
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        reload()
        jobs += viewLifecycleOwner.lifecycleScope.launch {
            updates.restartRequired.collect { restart.isVisible = it }
        }
        jobs += viewLifecycleOwner.lifecycleScope.launch {
            updates.report.collect { text ->
                diagnostics.summary = text.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.native_parsers_no_diagnostics)
            }
        }
    }

    override fun onDestroyView() {
        generation++
        previewGeneration++
        jobs.forEach { it.cancel() }; jobs.clear()
        dialog?.dismiss(); dialog = null
        super.onDestroyView()
    }

    private fun reload() = action {
        val all = updates.repositories()
        val context = requireContext()
        repositories.removeAll()
        for ((index, repository) in all.withIndex()) repositories.addPreference(Preference(context).apply {
            title = "${index + 1}. ${repository.title}"
            summary = (if (repository.enabled) getString(R.string.enabled) else getString(R.string.disabled)) +
                " · ${repository.descriptorUrl}\n${repository.fingerprint.take(16)}…"
            setOnPreferenceClickListener { manage(repository); true }
        })
    }

    private fun addRepository() {
        val preview = ++previewGeneration
        val context = requireContext()
        val input = EditText(context).apply { setSingleLine(); hint = "https://"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI }
        dialog?.dismiss()
        dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.native_parsers_add).setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.next) { _, _ ->
                val url = input.text.toString().trim()
                action {
                    val (repository, manifest) = updates.preview(url)
                    if (view == null || preview != previewGeneration) return@action
                    dialog = MaterialAlertDialogBuilder(context).setTitle(repository.title)
                        .setMessage(getString(R.string.native_parsers_trust_message, manifest.sources.size, repository.fingerprint))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.native_parsers_trust) { _, _ -> action { updates.trust(repository); reload() } }
                        .show()
                }
            }.show()
    }

    private fun manage(repository: NativeParserRepository) {
        val previewToken = ++previewGeneration
        val context = requireContext()
        dialog?.dismiss()
        val actions = arrayOf(getString(R.string.native_parsers_prioritize),
            getString(if (repository.enabled) R.string.disable else R.string.enable),
            getString(R.string.native_parsers_show_sources), getString(R.string.remove))
        dialog = MaterialAlertDialogBuilder(context).setTitle(repository.title).setItems(actions) { _, selected ->
            action {
                when (selected) {
                    0 -> updates.prioritize(repository)
                    1 -> updates.trust(repository.copy(enabled = !repository.enabled))
                    2 -> {
                        val (preview, manifest) = updates.preview(repository.descriptorUrl)
                        require(preview.fingerprint == repository.fingerprint) { "Repository signing key changed" }
                        if (view != null && previewToken == previewGeneration) details(repository.title, manifest.sources.sorted().joinToString("\n"))
                    }
                    3 -> updates.remove(repository)
                }
                reload()
            }
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun details(title: String, text: String) {
        val context = requireContext()
        val safe = text.nativeParserDiagnostic()
        dialog?.dismiss()
        dialog = MaterialAlertDialogBuilder(context).setTitle(title).setMessage(safe)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.copy) { _, _ -> context.copyToClipboard(title, safe) }.show()
    }

    private fun action(block: suspend () -> Unit) {
        if (view == null || !isAdded) return
        val token = generation
        jobs.removeAll { it.isCompleted }
        jobs += lifecycleScope.launch {
            try {
                block()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (token == generation && view != null) details(getString(R.string.error_occurred), error.stackTraceToString())
            }
        }
    }
}
