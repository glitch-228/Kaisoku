package org.koitharu.kotatsu.settings

import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import androidx.preference.Preference
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport.Outcome
import org.koitharu.kotatsu.backups.ui.restore.titleResId
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.util.ext.observeEvent
import java.text.DateFormat
import java.util.Date

@AndroidEntryPoint
abstract class BaseDebugSettingsFragment : BasePreferenceFragment(R.string.debug) {

	private val viewModel: DebugSettingsViewModel by viewModels()

	override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
		addPreferencesFromResource(R.xml.pref_debug_common)
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		viewModel.restorePerformanceLoaded.observeEvent(viewLifecycleOwner, ::showRestorePerformance)
		viewModel.onError.observeEvent(viewLifecycleOwner, SnackbarErrorObserver(listView, this))
	}

	override fun onPreferenceTreeClick(preference: Preference): Boolean {
		if (preference.key != KEY_RESTORE_PERFORMANCE) {
			return super.onPreferenceTreeClick(preference)
		}
		viewModel.loadRestorePerformance()
		return true
	}

	private fun showRestorePerformance(report: RestorePerformanceReport?) {
		val message = if (report == null) {
			getString(R.string.restore_performance_empty)
		} else {
			val date = DateFormat.getDateTimeInstance(
				DateFormat.MEDIUM, DateFormat.MEDIUM, resources.configuration.locales[0],
			).format(Date(report.startedAtMillis))
			val status = when (report.outcome) {
				Outcome.SUCCESS -> R.string.data_restored_success
				Outcome.PARTIAL -> R.string.data_restored_with_errors
				Outcome.FAILED -> R.string.data_not_restored
				Outcome.CANCELLED -> R.string.canceled
			}
			buildString {
				appendLine(date)
				appendLine(getString(status))
				appendLine(getString(R.string.restore_performance_total, formatRestoreDuration(report.totalDurationNanos)))
				for (step in report.steps) {
					appendLine(getString(
						R.string.restore_performance_step,
						restoreStepTitle(step.id),
						formatRestoreDuration(step.durationNanos),
					))
				}
			}.trimEnd()
		}
		buildAlertDialog(requireContext()) {
			setTitle(R.string.restore_performance_title)
			setMessage(message)
			setPositiveButton(R.string.close, null)
		}.show()
	}

	private fun restoreStepTitle(id: String): String = when (id) {
		RestorePerformanceReport.OPEN_ARCHIVE -> getString(R.string.restore_performance_open_archive)
		RestorePerformanceReport.READ_ARCHIVE -> getString(R.string.restore_performance_read_archive)
		RestorePerformanceReport.DEDUPLICATE -> getString(R.string.restore_performance_deduplicate)
		else -> BackupSection.entries.firstOrNull { it.entryName == id }
			?.titleResId?.takeIf { it != 0 }?.let { getString(it) } ?: id
	}

	private fun formatRestoreDuration(nanos: Long): String = if (nanos < 1_000_000_000) {
		getString(R.string.restore_performance_millis, nanos / 1_000_000.0)
	} else {
		getString(R.string.restore_performance_seconds, nanos / 1_000_000_000.0)
	}

	private companion object {
		const val KEY_RESTORE_PERFORMANCE = "restore_performance"
	}
}
