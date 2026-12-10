package org.koitharu.kotatsu.details.translation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.util.ext.getCopyableErrorDetails
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject

internal fun synopsisOverrideHtml(text: String): String? {
    require(text.length <= 65_536) { "Description exceeds the editing size limit" }
    if (text.isBlank()) return null
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\r\n", "\n").replace("\r", "\n").replace("\n", "<br>")
}

@HiltViewModel
class SynopsisEditViewModel @Inject constructor(private val data: MangaDataRepository) : ViewModel() {
    private var seed: Manga? = null
    private var work: Job? = null
    private var generation = 0
    val draft = MutableStateFlow("")
    val ready = MutableStateFlow(false)
    val loading = MutableStateFlow(false)
    val saved = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    fun prepare(manga: Manga, description: String) {
        if (seed != null) return
        seed = manga.copy(chapters = null)
        draft.value = description
        ready.value = true
    }

    fun edit(text: String) { if (!loading.value) draft.value = text }

    fun save(current: Manga?) {
        val edition = seed ?: return
        if (loading.value) return
        if (current == null || edition.id != current.id || edition.source != current.source || edition.url != current.url) {
            error.value = "The title edition changed; reopen the description editor"
            return
        }
        val text = draft.value
        val token = ++generation
        loading.value = true
        error.value = null
        work = viewModelScope.launch {
            try {
                data.setDescriptionOverride(edition, synopsisOverrideHtml(text))
                if (generation == token) saved.value = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (generation == token) error.value = e.getCopyableErrorDetails() }
            finally { if (generation == token) loading.value = false }
        }
    }

    fun discard() {
        generation++
        work?.cancel()
        work = null
        seed = null
        draft.value = ""
        error.value = null
        ready.value = false
        loading.value = false
        saved.value = false
    }

    override fun onCleared() { discard(); super.onCleared() }
}
