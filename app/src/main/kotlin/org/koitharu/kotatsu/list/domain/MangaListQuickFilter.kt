package org.koitharu.kotatsu.list.domain

import androidx.collection.ArraySet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.iconResId
import org.koitharu.kotatsu.core.model.titleResId
import org.koitharu.kotatsu.core.model.toChipModel
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.list.ui.model.QuickFilter
import org.koitharu.kotatsu.parsers.util.suspendlazy.getOrNull
import org.koitharu.kotatsu.parsers.util.suspendlazy.suspendLazy

abstract class MangaListQuickFilter(
	private val settings: AppSettings,
) : QuickFilterListener {

	private val appliedFilter = MutableStateFlow<Set<ListFilterOption>>(emptySet())
	private val availableFilterOptions = suspendLazy {
		getAvailableFilterOptions()
	}

	val appliedOptions
		get() = appliedFilter.asStateFlow()

	var isStateFilterEnabled = true

	override fun setFilterOption(option: ListFilterOption, isApplied: Boolean) {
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
	}

	override fun toggleFilterOption(option: ListFilterOption) {
		if (option is ListFilterOption.State) {
			cycleStateFilter()
			return
		}
		appliedFilter.value = ArraySet(appliedFilter.value).also {
			if (option in it) {
				it.remove(option)
			} else {
				it.addNoConflicts(option)
			}
		}
	}

	override fun clearFilter() {
		appliedFilter.value = emptySet()
	}

    fun replaceOptions(options: Collection<ListFilterOption>) {
        appliedFilter.value = normalizeListFilters(options)
    }

	suspend fun filterItem(
		selectedOptions: Set<ListFilterOption>,
	): QuickFilter? {
		if (!settings.isQuickFilterEnabled) {
			return null
		}
		val availableOptions = availableFilterOptions.getOrNull()?.map { option ->
			option.toChipModel(isChecked = option in selectedOptions)
		}.orEmpty()
		val stateChip = stateChip(selectedOptions)
		return if (availableOptions.isNotEmpty() || stateChip != null) {
			QuickFilter(listOfNotNull(stateChip) + availableOptions)
		} else {
			null
		}
	}

	protected abstract suspend fun getAvailableFilterOptions(): List<ListFilterOption>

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
		val cycle = ListFilterOption.State.CYCLE
		val current = appliedFilter.value.filterIsInstance<ListFilterOption.State>().firstOrNull()?.state
		val next = cycle.getOrNull(cycle.indexOf(current) + 1)
		appliedFilter.value = ArraySet(appliedFilter.value).also { options ->
			options.removeIf { it is ListFilterOption.State }
			if (next != null) {
				options.add(ListFilterOption.State(next))
			}
		}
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
