package org.koitharu.kotatsu.backups.ui.restore

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koitharu.kotatsu.backups.data.RestoreArchivePreflight
import java.io.File
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import java.io.FileNotFoundException
import java.util.Date
import java.util.EnumMap
import java.util.EnumSet
import javax.inject.Inject

@HiltViewModel
class RestoreViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    @ApplicationContext context: Context,
) : BaseViewModel() {

    val uri = savedStateHandle.get<String>(AppRouter.KEY_FILE)?.toUriOrNull()
    private val contentResolver = context.contentResolver
    private val cacheDir = context.cacheDir
    private val snapshotLock = Any()
    private var cleared = false
    private var preparedFile: File? = null
    private var transferred = false
    val preparedPath: String? get() = preparedFile?.absolutePath
    val restoreProxySettings = MutableStateFlow(savedStateHandle.get<Boolean>(KEY_PROXY) ?: false)
    fun onRestoreProxyToggle(checked: Boolean) { restoreProxySettings.value = checked; savedStateHandle[KEY_PROXY] = checked }
    fun transferPreparedSnapshot() { transferred = true }


    val availableEntries = MutableStateFlow<List<BackupSectionModel>>(emptyList())
    val backupDate = MutableStateFlow<Date?>(null)
    val isMergeEnabled = MutableStateFlow(savedStateHandle.get<Boolean>(KEY_MERGE) ?: false)

    fun onMergeToggle(isChecked: Boolean) {
        isMergeEnabled.value = isChecked
        savedStateHandle[KEY_MERGE] = isChecked
    }

    init {
        launchLoadingJob() {
            loadBackupInfo()
        }
    }

    private suspend fun loadBackupInfo() {
        val coroutine = currentCoroutineContext()
        val info = runInterruptible(Dispatchers.IO) {
            if (uri == null) throw FileNotFoundException()
            val file = contentResolver.openInputStream(uri)?.use { input ->
                RestoreArchivePreflight.snapshot(input, cacheDir) { coroutine.ensureActive() }
            } ?: throw FileNotFoundException()
            try {
                val result = RestoreArchivePreflight.inspect(file, validateContents = false) { coroutine.ensureActive() }
                coroutine.ensureActive()
                synchronized(snapshotLock) {
                    if (cleared) throw kotlinx.coroutines.CancellationException("Restore sheet closed")
                    preparedFile = file
                }
                result
            } catch (error: Throwable) { file.delete(); throw error }
        }
        backupDate.value = info.date
        val sections = info.sections
        val checked = savedStateHandle.get<ArrayList<String>>(KEY_SELECTION)?.toSet()

        availableEntries.value = BackupSection.entries.mapNotNull { entry ->
            if (entry == BackupSection.INDEX || entry !in sections) {
                return@mapNotNull null
            }
            BackupSectionModel(
                section = entry,
                isChecked = checked == null || entry.name in checked,
                isEnabled = true,
            )
        }
    }

    fun onItemClick(item: BackupSectionModel) {
        val map = availableEntries.value.associateByTo(EnumMap(BackupSection::class.java)) { it.section }
        map[item.section] = item.copy(isChecked = !item.isChecked)
        map.validate()
        availableEntries.value = map.values.sortedBy { it.section.ordinal }
        savedStateHandle[KEY_SELECTION] = ArrayList(getCheckedSections().map { it.name })
    }

    fun getCheckedSections(): Set<BackupSection> = availableEntries.value
        .mapNotNullTo(EnumSet.noneOf(BackupSection::class.java)) {
            if (it.isChecked) it.section else null
        }

    /**
     * Check for inconsistent user selection
     * Favorites cannot be restored without categories
     */
    private fun MutableMap<BackupSection, BackupSectionModel>.validate() {
        this[BackupSection.FAVORITE_ORDER]?.let { order ->
            val enabled = this[BackupSection.CATEGORIES]?.isChecked == true
            this[BackupSection.FAVORITE_ORDER] = order.copy(isEnabled = enabled, isChecked = enabled && order.isChecked)
        }
        val favorites = this[BackupSection.FAVOURITES] ?: return
        val categories = this[BackupSection.CATEGORIES]
        if (categories?.isChecked == true) {
            if (!favorites.isEnabled) {
                this[BackupSection.FAVOURITES] = favorites.copy(isEnabled = true)
            }
        } else {
            if (favorites.isEnabled) {
                this[BackupSection.FAVOURITES] = favorites.copy(isEnabled = false, isChecked = false)
            }
        }
    }

    override fun onCleared() {
        synchronized(snapshotLock) {
            cleared = true
            if (!transferred) preparedFile?.delete()
        }
        super.onCleared()
    }

    private companion object {
        const val KEY_PROXY = "restore_proxy"
        const val KEY_MERGE = "restore_merge"
        const val KEY_SELECTION = "restore_selection"
    }
}
