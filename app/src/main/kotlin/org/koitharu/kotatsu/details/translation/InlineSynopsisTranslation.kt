package org.koitharu.kotatsu.details.translation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.reader.translate.TextTranslationConfig

internal data class InlineSynopsisState(
    val translation: String? = null,
    val loading: Boolean = false,
    val completedParts: Int = 0,
    val totalParts: Int = 0,
    val error: String? = null,
    val sensitive: Boolean = false,
    val hasResult: Boolean = false,
)

/** Retained display state, never saved in a Bundle or written back to source metadata. */
internal class InlineSynopsisTranslation(
    private val service: SynopsisTranslationService,
    private val scope: CoroutineScope,
    private val configuration: () -> TextTranslationConfig,
) {
    private var key: String? = null
    private var original = ""
    private var controller: SynopsisTranslationController? = null
    private var observer: Job? = null
    private val mutableState = MutableStateFlow(InlineSynopsisState())
    val state = mutableState.asStateFlow()

    @Synchronized
    fun bind(identity: String, text: String) {
        if (key == identity && original == text) return
        close()
        key = identity
        original = text
    }

    @Synchronized
    fun tap(allowPersistentCache: Boolean) {
        if (key == null || original.isBlank()) return
        var active = controller
        if (active == null || active.allowPersistentCache != allowPersistentCache) {
            retireController()
            active = SynopsisTranslationController(original, allowPersistentCache, configuration(), service, scope)
            controller = active
            val observed = active
            observer = scope.launch {
                observed.state.collect { value ->
                    synchronized(this@InlineSynopsisTranslation) {
                        if (controller === observed) mutableState.value = InlineSynopsisState(
                            translation = value.result.takeUnless { value.showOriginal },
                            loading = value.loading,
                            completedParts = value.completedParts,
                            totalParts = value.totalParts,
                            error = value.errorDetails ?: value.errorSummary,
                            sensitive = !observed.allowPersistentCache,
                            hasResult = value.result != null,
                        )
                    }
                }
            }
        }
        active.updateConfiguration(configuration())
        when {
            active.state.value.loading -> active.cancel()
            active.state.value.result != null -> active.toggleOriginal()
            else -> active.translate(force = false)
        }
    }

    @Synchronized
    fun refreshConfiguration() {
        controller?.updateConfiguration(configuration())
    }

    @Synchronized
    fun cancel() { controller?.cancel() }

    @Synchronized
    fun close() {
        retireController()
        key = null
        original = ""
    }

    private fun retireController() {
        observer?.cancel()
        observer = null
        controller?.cancel()
        controller?.clearSensitiveContent()
        controller = null
        mutableState.value = InlineSynopsisState()
    }
}
