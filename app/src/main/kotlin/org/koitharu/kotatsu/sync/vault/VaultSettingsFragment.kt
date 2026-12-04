package org.koitharu.kotatsu.sync.vault

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import androidx.preference.MultiSelectListPreference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.core.util.ext.viewLifecycleScope
import org.koitharu.kotatsu.sync.drive.DriveContentSection
import javax.inject.Inject

@AndroidEntryPoint
class VaultSettingsFragment : BasePreferenceFragment(R.string.vault_title) {
    @Inject lateinit var repository: VaultSyncRepository
    @Inject lateinit var scheduler: VaultSyncWorker.Scheduler
    private val exportKit = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) action {
            val (document, code) = repository.recoveryKit()
            withContext(Dispatchers.IO) { requireContext().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(document.toByteArray()) } }
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.vault_recovery_code)
                .setView(TextView(requireContext()).apply { text = code; setTextIsSelectable(true); setPadding(32, 24, 32, 24) })
                .setPositiveButton(R.string.copy) { _, _ -> context?.let { context ->
                    val clip = android.content.ClipData.newPlainText(getString(R.string.vault_recovery), code)
                    clip.description.extras = android.os.PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
                } }
                .setNegativeButton(R.string.close, null).show()
        }
    }
    private var recoveryDocument: String? = null
    private var recoveryCode: CharArray? = null
    private val exportSnapshot = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) action {
            val bytes = repository.encryptedSnapshot()
            try { withContext(Dispatchers.IO) { requireContext().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) } } }
            finally { bytes.fill(0) }
        }
    }
    private val openSnapshot = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val kit = recoveryDocument; recoveryDocument = null
        val code = recoveryCode; recoveryCode = null
        if (uri == null || kit == null || code == null) code?.fill('\u0000')
        else action {
            try {
                val bytes = withContext(Dispatchers.IO) { requireContext().contentResolver.openInputStream(uri)!!.use {
                    with(org.koitharu.kotatsu.sync.drive.DriveReplicaCodec) { it.readBounded(VaultServerApi.MAX_VAULT_BYTES) }
                } }
                val preview = repository.previewRecovery(kit, code, bytes)
                val summary = preview.email + "\n" + preview.counts.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.vault_restore)
                    .setMessage(summary + "\n\n" + getString(R.string.vault_restore_description))
                    .setPositiveButton(R.string.restore) { _, _ -> action { repository.applyRecovery(preview) } }
                    .setNegativeButton(android.R.string.cancel, null).show()
            } finally { code.fill('\u0000') }
        }
    }
    private val openRecoveryKit = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) action {
            recoveryDocument = withContext(Dispatchers.IO) { requireContext().contentResolver.openInputStream(uri)!!.use {
                with(org.koitharu.kotatsu.sync.drive.DriveReplicaCodec) { it.readBounded(16_384).toString(Charsets.UTF_8) }
            } }
            val input = EditText(requireContext()).apply {
                setHint(R.string.vault_recovery_code_input); isSaveEnabled = false
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.vault_restore).setView(input)
                .setPositiveButton(R.string.next) { _, _ ->
                    recoveryCode = CharArray(input.length()).also { input.text.getChars(0, input.length(), it, 0) }
                    input.text.clear()
                    openSnapshot.launch(arrayOf("application/octet-stream", "*/*"))
                }.setNegativeButton(android.R.string.cancel) { _, _ -> recoveryDocument = null }.show()
        }
    }
    override fun onDestroy() {
        recoveryCode?.fill('\u0000'); recoveryCode = null; recoveryDocument = null
        super.onDestroy()
    }
    override fun onCreatePreferences(state: Bundle?, rootKey: String?) { setPreferencesFromResource(R.xml.pref_encrypted_vault, rootKey) }
    override fun onViewCreated(view: View, state: Bundle?) {
        super.onViewCreated(view, state)
        findPreference<SwitchPreferenceCompat>("vault_automatic")?.setOnPreferenceChangeListener { _, raw ->
            action { repository.connection.automatic = raw == true; scheduler.schedule() }; false
        }
        findPreference<SwitchPreferenceCompat>("vault_wifi")?.setOnPreferenceChangeListener { _, raw ->
            action { repository.connection.wifiOnly = raw == true; scheduler.schedule() }; false
        }
        findPreference<MultiSelectListPreference>("vault_content")?.setOnPreferenceChangeListener { _, raw ->
            @Suppress("UNCHECKED_CAST") val selected = (raw as Set<String>).mapNotNullTo(hashSetOf()) { value ->
                runCatching { DriveContentSection.valueOf(value) }.getOrNull()
            }
            action { repository.connection.contentSections = selected }; false
        }
        action { bind() }
    }
    override fun onPreferenceTreeClick(preference: Preference): Boolean = when (preference.key) {
        "vault_snapshot" -> { exportSnapshot.launch("Kaisoku-vault.encrypted"); true }
        "vault_restore" -> { openRecoveryKit.launch(arrayOf("application/json", "*/*")); true }
        "vault_connect" -> { login(); true }
        "vault_sync" -> { MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.vault_title)
            .setMessage(R.string.vault_sync_confirm).setPositiveButton(R.string.sync_now) { _, _ -> action { repository.sync() } }
            .setNegativeButton(android.R.string.cancel, null).show(); true }
        "vault_recovery" -> { exportKit.launch("Kaisoku-vault-recovery.json"); true }
        "vault_rotate" -> { rotate(); true }
        "vault_disconnect" -> { action { repository.disconnect(); scheduler.schedule() }; true }
        else -> super.onPreferenceTreeClick(preference)
    }
    private fun login() {
        val layout = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 8, 32, 8) }
        fun field(label: Int, type: Int) = EditText(requireContext()).apply {
            setHint(label); inputType = type; isSaveEnabled = false; setSingleLine(); layout.addView(this)
        }
        val url = field(R.string.server_address, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val email = field(R.string.email, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val password = field(R.string.password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val create = CheckBox(requireContext()).apply { setText(R.string.vault_create_account); layout.addView(this) }
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.vault_connect).setView(layout)
            .setPositiveButton(R.string.vault_connect) { _, _ ->
                val secret = CharArray(password.length()).also { password.text.getChars(0, password.length(), it, 0) }
                password.text.clear()
                action { try { repository.connect(url.text.toString(), email.text.toString(), secret, create.isChecked); scheduler.schedule() }
                    finally { secret.fill('\u0000') } }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }
    private fun rotate() {
        val layout = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 8, 32, 8) }
        fun field(label: Int) = EditText(requireContext()).apply {
            setHint(label); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false; setSingleLine(); layout.addView(this)
        }
        val old = field(R.string.password); val replacement = field(R.string.vault_new_password)
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.vault_rotate).setView(layout)
            .setPositiveButton(R.string.apply) { _, _ ->
                val first = CharArray(old.length()).also { old.text.getChars(0, old.length(), it, 0) }
                val next = CharArray(replacement.length()).also { replacement.text.getChars(0, replacement.length(), it, 0) }
                old.text.clear(); replacement.text.clear()
                action { try { repository.rotatePassword(first, next) } finally { first.fill('\u0000'); next.fill('\u0000') } }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }
    private suspend fun bind() {
        val store = repository.connection
        findPreference<Preference>("vault_connect")?.summary = repository.accountLabel() ?: getString(R.string.vault_description)
        findPreference<Preference>("vault_sync")?.summary = store.lastResult
        listOf("vault_sync", "vault_recovery", "vault_snapshot", "vault_rotate", "vault_disconnect").forEach { findPreference<Preference>(it)?.isEnabled = store.enabled }
        findPreference<SwitchPreferenceCompat>("vault_automatic")?.isChecked = store.automatic
        findPreference<SwitchPreferenceCompat>("vault_wifi")?.isChecked = store.wifiOnly
        findPreference<MultiSelectListPreference>("vault_content")?.values = store.contentSections.mapTo(hashSetOf()) { it.name }
    }
    private fun action(block: suspend () -> Unit) {
        viewLifecycleScope.launch {
            try { block(); bind() }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (isAdded) router.showErrorDialog(error) }
        }
    }
}
