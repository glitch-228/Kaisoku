package org.koitharu.kotatsu.local.ui

import android.app.Dialog
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.archive.ArchiveAccess
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.DownloadedNovelEpubExporter
import org.koitharu.kotatsu.local.domain.model.LocalManga
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import javax.inject.Inject

/** Separate explicit export; downloads and originals retain their format and identities. */
@AndroidEntryPoint
class NovelEpubExportDialog : DialogFragment() {
    @Inject lateinit var storage: LocalStorageManager
    @Inject @LocalStorageChanges lateinit var changes: MutableSharedFlow<LocalManga?>
    private var status: TextView? = null
    private var progress: LinearProgressIndicator? = null
    private var job: Job? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
            addView(TextView(context).apply { setText(R.string.novel_epub_export_summary) })
            addView(LinearProgressIndicator(context).also { progress = it; it.isIndeterminate = true; it.isVisible = false })
            addView(TextView(context).also { status = it; it.isVisible = false; it.isSaveEnabled = false })
        }
        return MaterialAlertDialogBuilder(context).setTitle(R.string.novel_epub_export)
            .setView(body).setPositiveButton(R.string.archive_export, null)
            .setNegativeButton(android.R.string.cancel) { _, _ -> job?.cancel() }
            .create().also { dialog -> dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { export() }
            } }
    }

    private fun export() {
        if (job?.isActive == true) return
        val source = File(requireArguments().getString(KEY_FILE) ?: return)
        val archives = ArchiveAccess.get(requireContext())
        (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = false
        progress?.isVisible = true
        status?.apply { setText(R.string.novel_epub_export_progress); isVisible = true }
        job = lifecycleScope.launch {
            try {
                val directory = storage.getDefaultWriteableDir() ?: throw IOException(getString(R.string.archive_export_no_storage))
                val coroutine = currentCoroutineContext()
                val result = runInterruptible(Dispatchers.IO) {
                    val exporter = DownloadedNovelEpubExporter(archives::isSensitive)
                    var suffix = 0
                    while (true) {
                        coroutine.ensureActive()
                        val base = if (source.isDirectory) source.name else source.nameWithoutExtension
                        val target = File(directory, base + (if (suffix == 0) "" else "-$suffix") + ".epub")
                        if (target.exists()) { suffix++; continue }
                        try { return@runInterruptible exporter.export(source, target) { coroutine.ensureActive() } }
                        catch (_: FileAlreadyExistsException) { suffix++ }
                    }
                    @Suppress("UNREACHABLE_CODE") error("unreachable")
                }
                changes.emit(withContext(Dispatchers.IO) { LocalMangaParser(result).getManga(false) })
                dismiss()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { status?.apply { text = error.message ?: getString(R.string.error_occurred); isVisible = true } }
            finally {
                progress?.isVisible = false
                (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = true
            }
        }
    }

    override fun onDestroyView() {
        job?.cancel(); status = null; progress = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "novel_epub_export"
        private const val KEY_FILE = "file"
        fun show(manager: FragmentManager, file: File) {
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            NovelEpubExportDialog().apply { arguments = Bundle().apply { putString(KEY_FILE, file.canonicalPath) } }
                .show(manager, TAG)
        }
    }
}
