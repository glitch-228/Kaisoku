package org.koitharu.kotatsu.settings

import android.accounts.AccountManager
import android.app.Activity
import android.os.Bundle
import android.view.View
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentResultListener
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.getCopyableErrorDetails
import org.koitharu.kotatsu.core.util.ext.viewLifecycleScope
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.sync.data.SyncSettings
import org.koitharu.kotatsu.sync.domain.SyncController
import org.koitharu.kotatsu.sync.drive.DriveApiException
import org.koitharu.kotatsu.sync.drive.DriveAuthorization
import org.koitharu.kotatsu.sync.drive.GoogleDriveApi
import org.koitharu.kotatsu.sync.drive.DriveAuthorizationErrorPolicy
import org.koitharu.kotatsu.sync.drive.DriveContentSection
import org.koitharu.kotatsu.sync.drive.DriveSyncProgress
import org.koitharu.kotatsu.sync.drive.GoogleDriveAuth
import org.koitharu.kotatsu.sync.drive.GoogleDriveSyncRepository
import org.koitharu.kotatsu.sync.drive.GoogleDriveWorker
import org.koitharu.kotatsu.sync.drive.SyncBackend
import org.koitharu.kotatsu.sync.drive.SyncBackendSettings
import org.koitharu.kotatsu.sync.extended.drive.DriveSectionChoices
import org.koitharu.kotatsu.sync.extended.drive.ExtendedDriveProtocol
import org.koitharu.kotatsu.sync.ui.SyncHostDialogFragment
import javax.inject.Inject

@AndroidEntryPoint
class SyncSettingsFragment : BasePreferenceFragment(R.string.sync_settings), FragmentResultListener {

    private var summaryJob: Job? = null
    private var authorizationJob: Job? = null
    private var pendingDriveChoice: Boolean? = null

    @Inject
    lateinit var syncController: SyncController
    @Inject
    lateinit var backendSettings: SyncBackendSettings
    @Inject
    lateinit var driveAuth: GoogleDriveAuth
    @Inject
    lateinit var driveRepository: GoogleDriveSyncRepository
    @Inject
    lateinit var driveScheduler: GoogleDriveWorker.Scheduler
    @Inject
    lateinit var serverExtendedScheduler: org.koitharu.kotatsu.sync.extended.appserver.ServerExtendedWorker.Scheduler
    @Inject
    lateinit var serverExtendedRepository: org.koitharu.kotatsu.sync.extended.appserver.ServerExtendedSyncRepository
    @Inject
    lateinit var extendedDriveRepository: org.koitharu.kotatsu.sync.extended.drive.ExtendedDriveRepository
    private lateinit var choices: DriveSectionChoices
    private var driveSummaryJob: Job? = null

    private val driveAuthorizationLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val choosing = pendingDriveChoice
        pendingDriveChoice = null
        if (choosing != null && result.resultCode == Activity.RESULT_OK) {
            runDriveAction { finishAuthorization(driveAuth.authorizationFromIntent(result.data), choosing) }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        pendingDriveChoice = savedInstanceState?.takeIf { it.containsKey(PENDING_CHOICE) }?.getBoolean(PENDING_CHOICE)
        addPreferencesFromResource(R.xml.pref_sync)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingDriveChoice?.let { outState.putBoolean(PENDING_CHOICE, it) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        childFragmentManager.setFragmentResultListener(SyncHostDialogFragment.REQUEST_KEY, viewLifecycleOwner, this)
        choices = DriveSectionChoices(resources)
        bindProviderControls()
        viewLifecycleScope.launch {
            driveRepository.progress.distinctUntilChangedBy { it.stage }.collect {
                if (it.stage == DriveSyncProgress.Stage.IDLE) bindDriveSummary()
                else bindDriveProgress(it.stage)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        bindSummaries()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            SyncBackendSettings.KEY_DRIVE_AUTHORIZE -> {
                authorizeDrive()
                true
            }

            SyncBackendSettings.KEY_DRIVE_SYNC_NOW -> {
                authorizeDrive(chooseAccount = false)
                true
            }

            "drive_details" -> { showDetails(); true }
            "drive_resume" -> {
                MaterialAlertDialogBuilder(requireContext()).setMessage(R.string.extended_drive_resume_description)
                    .setPositiveButton(android.R.string.ok) { _, _ -> runDriveAction { driveScheduler.startNow(resume = true) } }
                    .setNegativeButton(android.R.string.cancel, null).show()
                true
            }
            "drive_revoke" -> {
                val email = backendSettings.accountEmail ?: return true
                val expected = backendSettings.generation
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.drive_revoke)
                    .setMessage(email + "\n\n" + getString(R.string.drive_revoke_info))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.drive_revoke) { _, _ ->
                        runDriveAction {
                            if (expected != backendSettings.generation) return@runDriveAction
                            driveAuth.revoke(email)
                            if (expected == backendSettings.generation) disableDrive()
                        }
                    }.show()
                true
            }
            SyncBackendSettings.KEY_DRIVE_DISCONNECT -> {
                disableDrive()
                true
            }

            SyncSettings.KEY_SYNC_URL -> {
                SyncHostDialogFragment.show(childFragmentManager, null)
                true
            }

            SyncSettings.KEY_SYNC -> {
                if (backendSettings.backend != SyncBackend.KAISOKU_SERVER) {
                    selectServerBackend()
                    return true
                }
                val am = AccountManager.get(requireContext())
                val accountType = getString(R.string.account_type_sync)
                val account = am.getAccountsByType(accountType).firstOrNull()
                if (account == null) {
                    syncController.addAccount(requireActivity()) {
                        bindSummaries()
                    }
                } else {
                    if (!router.openSystemSyncSettings(account)) {
                        Snackbar.make(listView, R.string.operation_not_supported, Snackbar.LENGTH_SHORT).show()
                    }
                }
                true
            }

            SyncSettings.KEY_LOGOUT -> {
                val am = AccountManager.get(requireContext())
                val accountType = getString(R.string.account_type_sync)
                val account = am.getAccountsByType(accountType).firstOrNull()
                if(account != null) {
                    syncController.removeAccount(requireActivity(), account) {
                        viewLifecycleScope.launch(Dispatchers.IO) {
                            stopExtendedSync()
                        }
                        bindSummaries()
                    }
                }
                true
            }

            else -> super.onPreferenceTreeClick(preference)
        }
    }

    override fun onFragmentResult(requestKey: String, result: Bundle) {
        viewLifecycleScope.launch(Dispatchers.IO) {
            stopExtendedSync()
        }
        bindSummaries()
    }

    private suspend fun stopExtendedSync() {
        serverExtendedScheduler.unschedule()
        try { serverExtendedRepository.disable() }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            withContext(Dispatchers.Main) {
                view?.let { current ->
                    Snackbar.make(current, error.getDisplayMessage(resources), Snackbar.LENGTH_LONG)
                        .setAction(R.string.copy) {
                            context?.copyToClipboard(getString(R.string.error), error.getCopyableErrorDetails())
                        }.show()
                }
            }
        }
    }

    private fun bindSummaries() {
        findPreference<ListPreference>(SyncBackendSettings.KEY_BACKEND)?.value = backendSettings.backend.name
        bindSyncSummary()
        bindDriveSummary()
    }

    private fun bindProviderControls() {
        findPreference<ListPreference>(SyncBackendSettings.KEY_BACKEND)?.setOnPreferenceChangeListener { _, value ->
            val backend = runCatching { SyncBackend.valueOf(value.toString()) }.getOrNull() ?: return@setOnPreferenceChangeListener false
            when (backend) {
                SyncBackend.GOOGLE_DRIVE -> authorizeDrive()
                SyncBackend.KAISOKU_SERVER -> selectServerBackend()
                SyncBackend.NONE -> selectBackend(SyncBackend.NONE)
            }
            false
        }
        findPreference<ListPreference>(SyncBackendSettings.KEY_DRIVE_INTERVAL)?.run {
            value = backendSettings.intervalMinutes.toString()
            setOnPreferenceChangeListener { _, value ->
                backendSettings.intervalMinutes = value.toString().toInt()
                bindDriveSummary()
                rescheduleDrive()
                true
            }
        }
        findPreference<SwitchPreferenceCompat>(SyncBackendSettings.KEY_DRIVE_WIFI_ONLY)?.run {
            isChecked = backendSettings.isWifiOnly
            setOnPreferenceChangeListener { _, value ->
                backendSettings.isWifiOnly = value as Boolean
                rescheduleDrive()
                true
            }
        }
        findPreference<SwitchPreferenceCompat>(SyncBackendSettings.KEY_DRIVE_SYNC_ON_START)?.run {
            isChecked = backendSettings.isSyncOnStart
            setOnPreferenceChangeListener { _, value ->
                backendSettings.isSyncOnStart = value as Boolean
                true
            }
        }
        findPreference<MultiSelectListPreference>(SyncBackendSettings.KEY_DRIVE_CONTENT)?.run {
            entryValues = choices.keys.toTypedArray()
            entries = choices.labels.toTypedArray()
            setOnPreferenceChangeListener { _, raw ->
                val keys = (raw as Set<*>).filterIsInstance<String>().toSet()
                updateSelection(keys, null)
                false
            }
        }
        findPreference<SwitchPreferenceCompat>("drive_extra_auto")?.setOnPreferenceChangeListener { _, raw ->
            updateSelection(null, raw as Boolean)
            false
        }
    }

    private fun updateSelection(keys: Set<String>?, automatic: Boolean?) {
        val expected = backendSettings.generation
        runDriveAction {
            backendChanges.withLock {
                if (expected != backendSettings.generation || !backendSettings.isDriveActive) return@withLock
                val owner = backendSettings.permissionId ?: return@withLock
                val user = GoogleDriveApi.DriveUser(backendSettings.accountName, backendSettings.accountEmail, owner)
                val old = withContext(Dispatchers.IO) { extendedDriveRepository.storage.configuration() }
                val selected = keys ?: choices.selected(backendSettings.contentSections, old, owner)
                val auto = automatic ?: (old.enabled && old.permissionId == owner && old.automatic)
                if (expected != backendSettings.generation) return@withLock
                // Finish persisting both groups even when Settings closes during WorkManager cancellation.
                withContext(NonCancellable) {
                    backendSettings.invalidateSelection()
                    try {
                        driveScheduler.unschedule()
                        if (backendSettings.isDriveActive) applySelection(user, selected, auto)
                    } finally {
                        if (backendSettings.isDriveActive) driveScheduler.schedule()
                    }
                }
            }
            bindDriveSummary()
        }
    }

    private suspend fun applySelection(user: GoogleDriveApi.DriveUser, keys: Set<String>, automatic: Boolean) {
        val extras = keys.intersect(ExtendedDriveProtocol.namespaces)
        extendedDriveRepository.configure(user, extras, automatic && extras.isNotEmpty())
        backendSettings.contentSections = DriveContentSection.entries.filterTo(hashSetOf()) { it.name in keys }
        backendSettings.invalidateSelection()
    }

    private fun selectServerBackend() {
        val am = AccountManager.get(requireContext())
        val account = am.getAccountsByType(getString(R.string.account_type_sync)).firstOrNull()
        if (account == null) {
            syncController.addAccount(requireActivity()) { added ->
                if (added != null) selectBackend(SyncBackend.KAISOKU_SERVER) else bindSummaries()
            }
        } else {
            selectBackend(SyncBackend.KAISOKU_SERVER)
        }
    }

    private fun selectBackend(backend: SyncBackend, startNow: Boolean = false) {
        pendingDriveChoice = null
        if (backend != SyncBackend.GOOGLE_DRIVE) authorizationJob?.cancel()
        backendSettings.backend = backend
        if (backend != SyncBackend.GOOGLE_DRIVE) backendSettings.lastSyncError = null
        bindSummaries()
        val app = requireContext().applicationContext
        // Finish cancelling scheduled work even when the user immediately leaves Settings.
        val change = processLifecycleScope.launch(Dispatchers.IO) {
            backendChanges.withLock {
                if (backendSettings.backend != backend) return@withLock
                val drive = backendSettings.isDriveActive
                if (backend == SyncBackend.GOOGLE_DRIVE && !drive) return@withLock
                val server = backend == SyncBackend.KAISOKU_SERVER
                if (drive) driveScheduler.schedule() else driveScheduler.unschedule()
                if (server) serverExtendedScheduler.schedule() else serverExtendedScheduler.unschedule()
                val account = AccountManager.get(app).getAccountsByType(app.getString(R.string.account_type_sync)).firstOrNull()
                if (backendSettings.backend != backend) return@withLock
                if (account != null) syncController.setEnabled(account, syncFavorites = server, syncHistory = server)
                if (server) syncController.requestFullSync()
                if (drive && startNow) driveScheduler.startNow()
            }
        }
        viewLifecycleScope.launch {
            change.join()
            if (change.isCancelled || backendSettings.backend != backend) return@launch
            bindSyncSummary()
            if (startNow && backendSettings.isDriveActive) Snackbar.make(listView, R.string.drive_sync_queued, Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun disableDrive() {
        if (!backendSettings.isDriveActive) return
        pendingDriveChoice = null
        authorizationJob?.cancel()
        backendSettings.pauseDrive()
        bindDriveSummary()
        processLifecycleScope.launch(Dispatchers.IO) {
            backendChanges.withLock {
                if (!backendSettings.isDriveActive) driveScheduler.unschedule()
            }
        }
    }

    private fun runDriveAction(action: suspend () -> Unit) {
        if (authorizationJob?.isActive == true) return
        authorizationJob = viewLifecycleScope.launch {
            try {
                action()
            } catch (e: Exception) {
                if (e !is CancellationException) bindDriveSummary()
                handleDriveAuthorizationError(e)
            }
        }
    }

    private fun authorizeDrive(chooseAccount: Boolean = true) = runDriveAction {
        val picking = chooseAccount || backendSettings.accountEmail == null || backendSettings.permissionId == null
        when (val authorization = driveAuth.authorize(requireActivity(), backendSettings.accountEmail, picking)) {
            is DriveAuthorization.Token -> finishAuthorization(authorization, picking)
            is DriveAuthorization.Resolution -> {
                pendingDriveChoice = picking
                driveAuthorizationLauncher.launch(IntentSenderRequest.Builder(authorization.pendingIntent).build())
            }
        }
    }

    private suspend fun finishAuthorization(token: DriveAuthorization.Token, choosing: Boolean) {
        if (!choosing) {
            if (backendSettings.isDriveActive) {
                driveScheduler.startNow()
                Snackbar.make(listView, R.string.drive_sync_queued, Snackbar.LENGTH_SHORT).show()
            }
            return
        }
        val user = driveRepository.selectedUser(token)
        val expected = backendSettings.generation
        val old = withContext(Dispatchers.IO) { extendedDriveRepository.storage.configuration() }
        val selected = choices.selected(backendSettings.contentSections, old, user.permissionId)
        val checked = BooleanArray(choices.keys.size) { choices.keys[it] in selected }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.drive_consent, user.emailAddress))
            .setMultiChoiceItems(choices.labels.toTypedArray(), checked) { _, index, enabled ->
                if (enabled) selected.add(choices.keys[index]) else selected.remove(choices.keys[index])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.drive_use) { _, _ ->
                if (view != null) runDriveAction {
                    backendChanges.withLock {
                        if (expected != backendSettings.generation) return@withLock
                        backendSettings.pauseDrive()
                        bindDriveSummary()
                        driveScheduler.unschedule()
                        driveRepository.useAccount(user)
                        applySelection(user, selected, old.enabled && old.permissionId == user.permissionId && old.automatic)
                        selectBackend(SyncBackend.GOOGLE_DRIVE, startNow = selected.isNotEmpty())
                    }
                }
            }.show()
    }

    private fun rescheduleDrive() {
        if (!backendSettings.isDriveActive) return
        viewLifecycleScope.launch(Dispatchers.Default) {
            driveScheduler.schedule()
        }
    }

    private fun bindDriveProgress(stage: DriveSyncProgress.Stage) {
        if (!backendSettings.isDriveActive) return
        val label = when (stage) {
            DriveSyncProgress.Stage.AUTHORIZING -> R.string.drive_sync_authorizing
            DriveSyncProgress.Stage.DOWNLOADING -> R.string.drive_sync_downloading
            DriveSyncProgress.Stage.MERGING -> R.string.drive_sync_merging
            DriveSyncProgress.Stage.PREPARING -> R.string.drive_sync_preparing
            DriveSyncProgress.Stage.UPLOADING -> R.string.drive_sync_uploading
            DriveSyncProgress.Stage.IDLE -> return
        }
        findPreference<Preference>("drive_resume")?.isVisible = false
        findPreference<Preference>(SyncBackendSettings.KEY_DRIVE_SYNC_NOW)?.apply {
            isEnabled = false
            setSummary(label)
        }
    }

    private fun bindDriveSummary() {
        val active = backendSettings.isDriveActive
        val expected = backendSettings.generation
        val owner = backendSettings.permissionId
        val screen = preferenceScreen ?: return
        fun bind(hasSections: Boolean) {
            val progress = driveRepository.progress.value.stage
            screen.bindDriveStatus(
                active, backendSettings.accountEmail, progress != DriveSyncProgress.Stage.IDLE,
                backendSettings.lastSyncError, hasSections, backendSettings.intervalMinutes > 0,
                backendSettings.lastSyncTimestamp, backendSettings.retryAt,
            )
        }
        driveSummaryJob?.cancel()
        bind(backendSettings.contentSections.isNotEmpty())
        findPreference<Preference>("drive_revoke")?.isVisible = active && backendSettings.accountEmail != null
        findPreference<Preference>("drive_details")?.isVisible = active
        val sections = findPreference<MultiSelectListPreference>(SyncBackendSettings.KEY_DRIVE_CONTENT)
        sections?.isEnabled = false
        if (!active) {
            findPreference<Preference>("drive_resume")?.isVisible = false
            findPreference<Preference>("drive_extra_auto")?.isVisible = false
            sections?.setSummary(R.string.drive_sections_hint)
            return
        }
        bindDriveProgress(driveRepository.progress.value.stage)
        driveSummaryJob = viewLifecycleScope.launch {
            val (config, pending, master) = try {
                withContext(Dispatchers.IO) {
                    val storage = extendedDriveRepository.storage
                    val config = storage.configuration()
                    Triple(config, config.permissionId == owner && storage.store.hasPending(config),
                        android.content.ContentResolver.getMasterSyncAutomatically())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                sections?.setSummary(R.string.extended_drive_storage)
                findPreference<Preference>("drive_extra_auto")?.isVisible = false
                findPreference<Preference>("drive_resume")?.isVisible = false
                return@launch
            }
            if (expected != backendSettings.generation || !backendSettings.isDriveActive) return@launch
            sections?.isEnabled = owner != null
            val selected = choices.selected(backendSettings.contentSections, config, owner)
            sections?.values = selected
            sections?.summary = choices.keys.zip(choices.labels).filter { it.first in selected }
                .joinToString(", ") { it.second }.let { listOf(it, getString(R.string.drive_sections_hint))
                    .filter(String::isNotBlank).joinToString("\n") }
            findPreference<SwitchPreferenceCompat>("drive_extra_auto")?.apply {
                isVisible = config.enabled && config.permissionId == owner
                isEnabled = backendSettings.intervalMinutes > 0
                isChecked = config.automatic
            }
            val progress = driveRepository.progress.value.stage
            findPreference<Preference>("drive_resume")?.isVisible = pending && progress == DriveSyncProgress.Stage.IDLE
            bind(selected.isNotEmpty())
            val now = findPreference<Preference>(SyncBackendSettings.KEY_DRIVE_SYNC_NOW) ?: return@launch
            if (progress != DriveSyncProgress.Stage.IDLE) bindDriveProgress(progress)
            else if (selected.isNotEmpty()) {
                val metered = requireContext().getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == true
                val hint = when {
                    backendSettings.isWifiOnly && metered -> R.string.drive_waiting_network
                    backendSettings.intervalMinutes > 0 && !master -> R.string.drive_master_off
                    else -> null
                }
                if (hint != null) now.summary = listOfNotNull(now.summary, getString(hint)).joinToString("\n")
            }
        }
    }

    private fun showDetails() {
        val report = backendSettings.diagnostic.ifBlank { getString(R.string.drive_ready) }
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.drive_details).setMessage(report)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.copy) { _, _ -> requireContext().copyToClipboard(getString(R.string.google_drive), report) }
            .setNegativeButton(R.string.drive_inspect_space) { _, _ -> runDriveAction {
                val quota = driveRepository.storageQuota()
                fun size(value: String?) = value?.toLongOrNull()?.let { android.text.format.Formatter.formatFileSize(requireContext(), it) }
                    ?: getString(R.string.unknown)
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.drive_inspect_space)
                    .setMessage(getString(R.string.drive_space, size(quota?.usage), size(quota?.limit)))
                    .setPositiveButton(R.string.close, null).show()
            } }.show()
    }

    private fun handleDriveAuthorizationError(error: Throwable) {
        if (error is CancellationException) throw error
        if (error is DriveApiException) {
            Snackbar.make(listView, getString(error.messageId, error.code), Snackbar.LENGTH_LONG).show()
            return
        }
        if (error is ApiException && error.statusCode == CommonStatusCodes.CANCELED) return
        if (
            error is ApiException &&
            DriveAuthorizationErrorPolicy.isApiConsoleSetupError(error.statusCode, error.message)
        ) {
            showDriveSetupError()
            return
        }
        if (error is ApiException && error.statusCode == CommonStatusCodes.API_NOT_CONNECTED) {
            showDriveApiUnavailableError()
            return
        }
        view?.let {
            Snackbar.make(it, error.getDisplayMessage(resources), Snackbar.LENGTH_LONG).show()
        }
    }

    private fun showDriveSetupError() {
        val identity = driveAuth.getClientIdentity()
        val fingerprints = identity.sha1Fingerprints.joinToString("\n").ifEmpty { getString(R.string.unknown) }
        val details = getString(R.string.drive_setup_required, identity.packageName, fingerprints)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.drive_setup_required_title)
            .setMessage(details)
            .setPositiveButton(R.string.copy) { _, _ ->
                requireContext().copyToClipboard(getString(R.string.google_drive), identity.asPlainText())
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showDriveApiUnavailableError() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.drive_api_unavailable_title)
            .setMessage(R.string.drive_api_unavailable)
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun bindSyncSummary() {
        summaryJob?.cancel()
        val app = requireContext().applicationContext
        summaryJob = viewLifecycleScope.launch {
            val (account, url, enabled) = withContext(Dispatchers.IO) {
                val type = app.getString(R.string.account_type_sync)
                val account = AccountManager.get(app).getAccountsByType(type).firstOrNull()
                val labels = buildList {
                    if (account != null && backendSettings.backend == SyncBackend.KAISOKU_SERVER) {
                        if (syncController.isFavouritesEnabled(account)) add(app.getString(R.string.favourites))
                        if (syncController.isHistoryEnabled(account)) add(app.getString(R.string.history))
                    }
                }
                Triple(account, SyncSettings(app, account).syncUrl, labels)
            }
            findPreference<Preference>(SyncSettings.KEY_SYNC)?.summary = when {
                account == null -> getString(R.string.sync_login)
                enabled.isEmpty() -> getString(R.string.disabled)
                else -> account.name + enabled.joinToString(", ", " (", ")")
            }
            findPreference<Preference>(SyncSettings.KEY_SYNC_URL)?.apply {
                summary = url
                isEnabled = account != null
            }
            findPreference<Preference>(SyncSettings.KEY_LOGOUT)?.isEnabled = account != null
        }
    }

    private companion object {
        const val PENDING_CHOICE = "pending_drive_choice"
        val backendChanges = Mutex()
    }
}

internal fun PreferenceScreen.bindDriveStatus(
    active: Boolean, email: String?, running: Boolean, error: String?,
    hasSections: Boolean = true, automatic: Boolean = true, lastSuccess: Long = 0, retryAt: Long = 0,
) {
    findPreference<Preference>(SyncBackendSettings.KEY_DRIVE_SYNC_ON_START)?.isEnabled = automatic
    findPreference<Preference>(SyncBackendSettings.KEY_DRIVE_AUTHORIZE)?.apply {
        setTitle(if (active && email != null) R.string.drive_change_account else R.string.drive_connect)
        summary = when {
            !active -> context.getString(R.string.disabled)
            email != null -> context.getString(R.string.drive_connected_as, email)
            else -> context.getString(R.string.drive_connected_pending)
        }
    }
    findPreference<Preference>(SyncBackendSettings.KEY_DRIVE_DISCONNECT)?.isEnabled = active
    findPreference<Preference>(SyncBackendSettings.KEY_DRIVE_SYNC_NOW)?.apply {
        isEnabled = active && hasSections
        val state = when {
            !active -> null
            !hasSections -> context.getString(R.string.drive_sections_paused)
            running -> context.getString(R.string.google_drive_sync)
            error == null || !error.trimStart().startsWith("{") -> error
            // Old builds persisted raw, sometimes truncated, Drive responses.
            error.contains("storageQuotaExceeded") -> context.getString(R.string.drive_quota_error)
            else -> context.getString(R.string.drive_sync_failed)
        }
        summary = if (!active || running || !hasSections) state else buildList {
            state?.let { add(it) }
            if (retryAt > System.currentTimeMillis()) add(context.getString(R.string.drive_retry_after,
                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(retryAt))))
            if (lastSuccess > 0) add(context.getString(R.string.drive_last_success,
                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(lastSuccess))))
        }.joinToString("\n").ifEmpty { null }
    }
}
