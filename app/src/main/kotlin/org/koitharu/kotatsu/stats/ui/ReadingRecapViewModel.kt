package org.koitharu.kotatsu.stats.ui

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.stats.data.StatsRepository
import org.koitharu.kotatsu.stats.domain.ReadingRecap
import java.util.Calendar
import javax.inject.Inject

@HiltViewModel
class ReadingRecapViewModel @Inject constructor(
    private val repository: StatsRepository,
    private val state: SavedStateHandle,
) : BaseViewModel() {
    val year = state.getStateFlow("recap_year", Calendar.getInstance().get(Calendar.YEAR))
    val recap = MutableStateFlow<ReadingRecap?>(null)
    val firstYear = MutableStateFlow(year.value)

    init {
        launchJob(Dispatchers.IO) {
            repository.firstRecordedSession()?.let { timestamp ->
                firstYear.value = Calendar.getInstance().apply { timeInMillis = timestamp }.get(Calendar.YEAR)
                    .coerceIn(1970, year.value)
            }
            year.collectLatest { selected ->
                recap.value = null
                recap.value = withLoading { repository.getReadingRecap(selected) }
            }
        }
    }

    fun selectYear(value: Int) {
        if (value in firstYear.value..Calendar.getInstance().get(Calendar.YEAR)) state["recap_year"] = value
    }
}
