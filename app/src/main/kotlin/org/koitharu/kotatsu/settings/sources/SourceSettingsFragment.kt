package org.koitharu.kotatsu.settings.sources

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import androidx.preference.EditTextPreference
import androidx.preference.EditTextPreferenceDialogFragmentCompat
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.filterNotNull
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.parser.EmptyMangaRepository
import org.koitharu.kotatsu.core.parser.NativeSourceRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.SourceSettings
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.withArgs
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.core.parser.mihon.MihonMangaSource
import org.koitharu.kotatsu.settings.sources.mihon.MihonPreferencesFragment

@AndroidEntryPoint
class SourceSettingsFragment : BasePreferenceFragment(0), Preference.OnPreferenceChangeListener {

    @javax.inject.Inject lateinit var updateOrigins: org.koitharu.kotatsu.core.parser.updates.ExtensionUpdateOrigins
    @javax.inject.Inject lateinit var novelRepositories: org.koitharu.kotatsu.settings.sources.lnreader.LnReaderPluginReposRepository
    @javax.inject.Inject lateinit var mangaRepositories: org.koitharu.kotatsu.core.parser.mihon.repo.MihonExtensionRepoRepository

    private val viewModel: SourceSettingsViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        context?.let { ctx ->
            setTitle(viewModel.source.getTitle(ctx))
        }
        viewModel.onResume()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = SourceSettings.prefsName(viewModel.source)
        addPreferencesFromResource(R.xml.pref_source)
        addPreferencesFromRepository(viewModel.repository)
        preferenceScreen.addPreference(Preference(requireContext()).apply {
            setTitle(R.string.source_prompt_settings)
            setSummary(R.string.source_prompt_settings_summary)
            isPersistent = false
            setOnPreferenceClickListener {
                org.koitharu.kotatsu.reader.ui.SourceSwitchMuteDialog.show(parentFragmentManager, viewModel.source.name)
                true
            }
        })
        (viewModel.source as? MihonMangaSource)?.resolved()?.takeIf { it.isConfigurable }?.let { source ->
            preferenceScreen.addPreference(Preference(requireContext()).apply {
                setTitle(R.string.mihon_source_preferences)
                setSummary(R.string.mihon_source_preferences_summary)
                fragment = MihonPreferencesFragment::class.java.name
                extras.putString(AppRouter.KEY_SOURCE, source.name)
                isPersistent = false
            })
        }
        extensionOriginPreference(viewModel.source, updateOrigins, novelRepositories, mangaRepositories)?.let(preferenceScreen::addPreference)
        val sourceSettings = SourceSettings(requireContext(), viewModel.source)
        preferenceScreen.addPreference(SwitchPreferenceCompat(requireContext()).apply {
            key = SourceSettings.KEY_REVERSE_READING_ORDER
            setTitle(R.string.reverse_chapters_for_source)
            setSummary(R.string.source_reverse_reading_order_summary)
            setDefaultValue(sourceSettings.isReadingOrderReversed)
        })
        val isValidSource = viewModel.repository !is EmptyMangaRepository ||
            (viewModel.source as? MihonMangaSource)?.resolved()?.isConfigurable == true

        findPreference<SwitchPreferenceCompat>(KEY_ENABLE)?.run {
            isVisible = isValidSource && !settings.isAllSourcesEnabled
            onPreferenceChangeListener = this@SourceSettingsFragment
        }
        findPreference<SwitchPreferenceCompat>(KEY_NSFW)?.run {
            isVisible = isValidSource
            onPreferenceChangeListener = this@SourceSettingsFragment
        }
        findPreference<Preference>(KEY_AUTH)?.run {
            val authProvider = (viewModel.repository as? NativeSourceRepository)?.getAuthProvider()
            isVisible = authProvider != null
        }
        findPreference<Preference>(SourceSettings.KEY_SLOWDOWN)?.isVisible = isValidSource
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel.isAuthorized.filterNotNull().observe(viewLifecycleOwner) { isAuthorized ->
            findPreference<Preference>(KEY_AUTH)?.isEnabled = !isAuthorized
        }
        viewModel.username.observe(viewLifecycleOwner) { username ->
            findPreference<Preference>(KEY_AUTH)?.summary = username?.let {
                getString(R.string.logged_in_as, it)
            }
        }
        viewModel.onError.observeEvent(
            viewLifecycleOwner,
            SnackbarErrorObserver(
                listView,
                this,
                exceptionResolver,
            ) { viewModel.onResume() },
        )
        viewModel.isLoading.observe(viewLifecycleOwner) { isLoading ->
            findPreference<Preference>(KEY_AUTH)?.isEnabled = !isLoading
        }
        viewModel.isEnabled.observe(viewLifecycleOwner) { enabled ->
            findPreference<SwitchPreferenceCompat>(KEY_ENABLE)?.isChecked = enabled
        }
        viewModel.isNsfw.observe(viewLifecycleOwner) { isNsfw ->
            findPreference<SwitchPreferenceCompat>(KEY_NSFW)?.isChecked = isNsfw
        }
        viewModel.browserUrl.observe(viewLifecycleOwner) {
            findPreference<Preference>(AppSettings.KEY_OPEN_BROWSER)?.run {
                isVisible = it != null
                summary = it
            }
        }
        viewModel.onActionDone.observeEvent(viewLifecycleOwner, ReversibleActionObserver(listView))
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            KEY_AUTH -> {
                router.openSourceAuth(viewModel.source)
                true
            }

            AppSettings.KEY_OPEN_BROWSER -> {
                router.openBrowser(
                    url = viewModel.browserUrl.value ?: return false,
                    source = viewModel.source,
                    title = viewModel.source.getTitle(preference.context),
                )
                true
            }

            AppSettings.KEY_COOKIES_CLEAR -> {
                viewModel.clearCookies()
                true
            }

            else -> super.onPreferenceTreeClick(preference)
        }
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (preference.key == SourceSettings.KEY_DOMAIN) {
            if (parentFragmentManager.findFragmentByTag(DomainDialogFragment.DIALOG_FRAGMENT_TAG) != null) {
                return
            }
            val f = DomainDialogFragment.newInstance(preference.key)
            @Suppress("DEPRECATION")
            f.setTargetFragment(this, 0)
            f.show(parentFragmentManager, DomainDialogFragment.DIALOG_FRAGMENT_TAG)
            return
        }
        super.onDisplayPreferenceDialog(preference)
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
        when (preference.key) {
            KEY_ENABLE -> viewModel.setEnabled(newValue == true)
            KEY_NSFW -> viewModel.setNsfw(newValue == true)
            else -> return false
        }
        return true
    }

    class DomainDialogFragment : EditTextPreferenceDialogFragmentCompat() {

        override fun onPrepareDialogBuilder(builder: AlertDialog.Builder) {
            super.onPrepareDialogBuilder(builder)
            builder.setNeutralButton(R.string.reset) { _, _ ->
                resetValue()
            }
        }

        private fun resetValue() {
            val editTextPreference = preference as EditTextPreference
            if (editTextPreference.callChangeListener("")) {
                editTextPreference.text = ""
            }
        }

        companion object {

            const val DIALOG_FRAGMENT_TAG: String = "androidx.preference.PreferenceFragment.DIALOG"

            fun newInstance(key: String) = DomainDialogFragment().withArgs(1) {
                putString(ARG_KEY, key)
            }
        }
    }

    companion object {

        private const val KEY_AUTH = "auth"
        private const val KEY_ENABLE = "enable"
        private const val KEY_NSFW = "nsfw_source"

        fun newInstance(source: MangaSource) = SourceSettingsFragment().withArgs(1) {
            putString(AppRouter.KEY_SOURCE, source.name)
        }
    }
}
