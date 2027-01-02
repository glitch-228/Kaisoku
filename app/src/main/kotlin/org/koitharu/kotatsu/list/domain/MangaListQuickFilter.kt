package org.koitharu.kotatsu.list.domain

import androidx.collection.ArraySet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.iconResId
import org.koitharu.kotatsu.core.model.titleResId
import org.koitharu.kotatsu.core.model.toChipModel
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.list.ui.model.QuickFilter
import org.koitharu.kotatsu.parsers.util.suspendlazy.getOrNull
import org.koitharu.kotatsu.parsers.util.suspendlazy.suspendLazy
import java.util.concurrent.atomic.AtomicLong

abstract class MangaListQuickFilter(
	private val settings: AppSettings,
) : QuickFilterListener {

	private val appliedFilter = MutableStateFlow<Set<ListFilterOption>>(emptySet())
	private var memory: RememberedQuickFilters? = null
	private var memoryScreen: String? = null
	@Volatile private var restored = false
	private val revision = AtomicLong()
	private val restoreMutex = Mutex()
	private val availableFilterOptions = suspendLazy {
		getAvailableFilterOptions()
	}

	val appliedOptions
		get() = appliedFilter.asStateFlow()

	/** Initial filter restoration completes before the first database query is subscribed. */
	val restoredOptions
		get() = appliedOptions.onStart { restoreRememberedOptions() }

	fun rememberScreen(memory: RememberedQuickFilters, screen: String) {
		check(memoryScreen == null) { "A quick filter belongs to one screen" }
		this.memory = memory
		memoryScreen = screen
	}

	var isStateFilterEnabled = true

	override fun setFilterOption(option: ListFilterOption, isApplied: Boolean) {
		markUserChange()
		appliedFilter.value = ArraySet(appliedFilter.value).also { options ->
			if (option is ListFilterOption.State) {
				options.removeIf { it is ListFilterOption.State }
				if (isApplied && option.state != null) {
					options.add(option)
				}
			} else if (isApplied) {
				options.addNoConflicts(option)
			} else {
				options.remove(option)
			}
		}
		saveRememberedOptions()
	}

	override fun toggleFilterOption(option: ListFilterOption) {
		if (option is ListFilterOption.State) {
			cycleStateFilter()
			return
		}
		markUserChange()
		appliedFilter.value = ArraySet(appliedFilter.value).also {
			if (option in it) {
				it.remove(option)
			} else {
				it.addNoConflicts(option)
			}
		}
		saveRememberedOptions()
	}

	override fun clearFilter() {
		markUserChange()
		appliedFilter.value = emptySet()
		saveRememberedOptions()
	}

    fun replaceOptions(options: Collection<ListFilterOption>) {
        markUserChange()
        appliedFilter.value = normalizeListFilters(options)
        saveRememberedOptions()
    }

	suspend fun filterItem(
		selectedOptions: Set<ListFilterOption>,
	): QuickFilter? {
		if (!settings.isQuickFilterEnabled) {
			return null
		}
		val availableOptions = (availableFilterOptions.getOrNull().orEmpty() +
            selectedOptions.filterNot { it is ListFilterOption.State }).distinct().map { option ->
			option.toChipModel(isChecked = option in selectedOptions)
		}
		val stateChip = stateChip(selectedOptions)
		return if (availableOptions.isNotEmpty() || stateChip != null) {
			QuickFilter(listOfNotNull(stateChip) + availableOptions)
		} else {
			null
		}
	}

	private suspend fun restoreRememberedOptions() = restoreMutex.withLock {
		if (restored) return@withLock
		withContext(Dispatchers.IO) {
			val startedAt = revision.get()
			val screen = memoryScreen
			val tokens = screen?.let { memory?.read(it) }
			if (tokens != null) {
                val options = getRestorableFilterOptions(tokens) + org.koitharu.kotatsu.parsers.model.MangaState.entries.filter {
                    isStateFilterEnabled
                }.map {
					ListFilterOption.State(it)
				}
				val restoredOptions = QuickFilterKeys.restore(tokens, options)
				appliedFilter.update { current ->
					if (revision.get() == startedAt && memory?.isActive() == true) restoredOptions else current
				}
			}
			restored = true
		}
	}

	private fun saveRememberedOptions() {
		val screen = memoryScreen ?: return
		memory?.save(screen, appliedFilter.value)
	}

    private fun markUserChange() {
        if (memoryScreen == null) return
        revision.incrementAndGet()
        restored = true
    }

	protected abstract suspend fun getAvailableFilterOptions(): List<ListFilterOption>

    protected open suspend fun getRestorableFilterOptions(tokens: Set<String>) = getAvailableFilterOptions()

	private fun stateChip(selectedOptions: Set<ListFilterOption>): ChipsView.ChipModel? {
		if (!isStateFilterEnabled) {
			return null
		}
		val current = selectedOptions.filterIsInstance<ListFilterOption.State>().firstOrNull()
		return ChipsView.ChipModel(
			titleResId = current?.state?.titleResId ?: R.string.publication_status,
			icon = current?.state?.iconResId ?: R.drawable.ic_filter_menu,
			isChecked = current != null,
			isDropdown = true,
			data = current ?: ListFilterOption.State(null),
		)
	}

	private fun cycleStateFilter() {
		markUserChange()
		val cycle = ListFilterOption.State.CYCLE
		val current = appliedFilter.value.filterIsInstance<ListFilterOption.State>().firstOrNull()?.state
		val next = cycle.getOrNull(cycle.indexOf(current) + 1)
		appliedFilter.value = ArraySet(appliedFilter.value).also { options ->
			options.removeIf { it is ListFilterOption.State }
			if (next != null) {
				options.add(ListFilterOption.State(next))
			}
		}
		saveRememberedOptions()
	}

	private fun ArraySet<ListFilterOption>.addNoConflicts(option: ListFilterOption) {
        if (option == ListFilterOption.Macro.COMICS) remove(ListFilterOption.Macro.NOVELS)
        if (option == ListFilterOption.Macro.NOVELS) remove(ListFilterOption.Macro.COMICS)
        add(option)
		if (option is ListFilterOption.Inverted) {
			remove(option.option)
		} else {
			removeIf { it is ListFilterOption.Inverted && it.option == option }
		}
	}
}

internal fun normalizeListFilters(options: Collection<ListFilterOption>): Set<ListFilterOption> {
    val result = LinkedHashSet<ListFilterOption>()
    for (option in options) {
        if (option is ListFilterOption.State) {
            result.removeAll { it is ListFilterOption.State }
            if (option.state == null) continue
        }
        if (option is ListFilterOption.Inverted) result.remove(option.option)
        else result.removeAll { it is ListFilterOption.Inverted && it.option == option }
        if (option == ListFilterOption.Macro.COMICS) result.remove(ListFilterOption.Macro.NOVELS)
        if (option == ListFilterOption.Macro.NOVELS) result.remove(ListFilterOption.Macro.COMICS)
        result.add(option)
    }
    return result
}
