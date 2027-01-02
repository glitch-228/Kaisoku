package org.koitharu.kotatsu.details.ui

import android.app.Dialog
import android.widget.ProgressBar
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.parser.LinkSourceCandidate
import org.koitharu.kotatsu.core.parser.LinkSourceRecoveryRequired
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog

/** The original details intent remains the recovery target across rotation/process recreation. */
internal class DetailsLinkRecovery(
    private val activity: DetailsActivity,
    private val onError: suspend (Throwable) -> Unit,
    private val onRetry: () -> Unit,
) : DefaultLifecycleObserver {
    private var dialog: Dialog? = null
    private var job: Job? = null
    private var generation = 0L
    private var interrupted = false

    init { activity.lifecycle.addObserver(this) }

    fun show(request: LinkSourceRecoveryRequired): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (dialog?.isShowing == true || job?.isActive == true) return true
        if (request.candidates.size == 1) confirm(request, request.candidates.single()) else {
            dialog = buildAlertDialog(activity) {
                setTitle(R.string.link_source_choose)
                setItems(request.candidates.map { it.source.getTitle(activity) }.toTypedArray()) { _, which ->
                    confirm(request, request.candidates[which])
                }
                setNegativeButton(android.R.string.cancel, null)
            }.also { it.show() }
        }
        return true
    }

    private fun confirm(request: LinkSourceRecoveryRequired, candidate: LinkSourceCandidate) {
        val name = candidate.source.getTitle(activity)
        val message = if (candidate.needsInstall) activity.getString(R.string.link_source_install,
            name, candidate.novel?.repositoryUrl ?: candidate.extension?.repo?.baseUrl.orEmpty())
        else activity.getString(R.string.link_source_enable, name)
        dialog = buildAlertDialog(activity) {
            setTitle(R.string.open_in_library)
            setMessage(message)
            setNegativeButton(android.R.string.cancel, null)
            setPositiveButton(R.string._continue) { _, _ -> recover(request, candidate) }
        }.also { it.show() }
    }

    private fun recover(request: LinkSourceRecoveryRequired, candidate: LinkSourceCandidate) {
        val attempt = ++generation
        val progress = buildAlertDialog(activity) {
            setTitle(R.string.loading_)
            setView(ProgressBar(activity))
            setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
            setOnCancelListener { cancel() }
        }
        dialog = progress
        progress.show()
        job = activity.lifecycleScope.launch {
            try {
                val source = activity.linkSourceRecovery.prepare(candidate)
                val manga = activity.mangaLinkResolver.resolveWithSource(request.uri, source.name)
                ensureActive()
                if (attempt != generation || activity.isFinishing || activity.isDestroyed ||
                    !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                // Open a normal manga intent so all details tools use the resolved local identity.
                progress.dismiss()
                dialog = null
                activity.router.openDetails(manga)
                activity.finish()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (attempt == generation && !activity.isFinishing && !activity.isDestroyed) {
                    generation++
                    job = null
                    progress.dismiss()
                    dialog = null
                    onError(error)
                }
            } finally {
                if (attempt == generation) {
                    progress.dismiss()
                    dialog = null
                }
            }
        }
    }

    private fun cancel() {
        generation++
        job?.cancel()
        job = null
        dialog?.dismiss()
        dialog = null
    }

    override fun onDestroy(owner: LifecycleOwner) = cancel()

    override fun onStop(owner: LifecycleOwner) {
        interrupted = dialog?.isShowing == true || job?.isActive == true
        cancel()
    }

    override fun onStart(owner: LifecycleOwner) {
        if (interrupted) {
            interrupted = false
            onRetry()
        }
    }
}
