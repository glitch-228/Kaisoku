package org.koitharu.kotatsu.settings

import dagger.hilt.android.lifecycle.HiltViewModel
import org.koitharu.kotatsu.backups.data.RestorePerformanceStore
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import javax.inject.Inject

@HiltViewModel
class DebugSettingsViewModel @Inject constructor(
	private val restorePerformanceStore: RestorePerformanceStore,
) : BaseViewModel() {

	val restorePerformanceLoaded = MutableEventFlow<RestorePerformanceReport?>()

	fun loadRestorePerformance() {
		launchJob {
			restorePerformanceLoaded.call(restorePerformanceStore.read())
		}
	}
}
