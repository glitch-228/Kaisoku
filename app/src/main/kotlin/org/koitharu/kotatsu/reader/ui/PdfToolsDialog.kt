package org.koitharu.kotatsu.reader.ui

import android.app.Dialog
import android.os.Bundle
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.net.toUri
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.local.data.input.PdfPages
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File

/** Explicit book operations. Text selection uses Android's native selectable text controls. */
class PdfToolsDialog : AppCompatDialogFragment() {
    private val model by activityViewModels<ReaderViewModel>()
    private val childDialogs = mutableSetOf<Dialog>()
    private var target: Pair<File, Int>? = null

    override fun onCreateDialog(state: Bundle?): Dialog {
        val uri = model.getCurrentPage()?.url?.toUri()
        target = uri?.takeIf { it.scheme == "file+pdf" }?.let(PdfPages::parseUri)
        return MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.pdf_tools)
            .setItems(arrayOf(getString(R.string.pdf_page_text), getString(R.string.pdf_search),
                getString(R.string.pdf_page_links)), null)
            .setPositiveButton(R.string.close, null).create().apply {
                setOnShowListener {
                    listView.setOnItemClickListener { _, _, choice, _ ->
                        when (choice) { 0 -> showText(); 1 -> search(); 2 -> showLinks() }
                    }
                }
            }
    }

    override fun onDestroy() {
        childDialogs.toList().forEach { it.dismiss() }
        childDialogs.clear()
        super.onDestroy()
    }

    private fun MaterialAlertDialogBuilder.showOwned(): androidx.appcompat.app.AlertDialog = show().also { child ->
        childDialogs.add(child)
        child.setOnDismissListener { childDialogs.remove(child) }
    }

    private fun showText() = load {
        val (file, page) = target ?: return@load
        val text = withContext(Dispatchers.IO) { PdfPages.selectAll(file, page)?.text }
        val content = TextView(requireContext()).apply {
            setText(text ?: getString(R.string.pdf_no_embedded_text))
            setTextIsSelectable(true)
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.pdf_page_text)
            .setView(ScrollView(requireContext()).apply { addView(content) })
            .setPositiveButton(R.string.close, null).showOwned()
    }

    private fun search() {
        val input = EditText(requireContext()).apply { maxLines = 1 }
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.pdf_search).setView(input)
            .setPositiveButton(R.string.search) { _, _ ->
                val query = input.text.toString().trim().take(200)
                if (query.isBlank()) return@setPositiveButton
                load {
                    val file = target?.first ?: return@load
                    val hits = withContext(Dispatchers.IO) { PdfPages.search(file, query, 100) }
                    if (hits.isEmpty()) {
                        MaterialAlertDialogBuilder(requireContext()).setMessage(R.string.pdf_no_matches)
                            .setPositiveButton(R.string.close, null).showOwned()
                    } else {
                        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.pdf_search)
                            .setItems(hits.map { hit ->
                                val offset = hit.start.coerceIn(0, hit.text.length)
                                "${hit.pageIndex + 1} · ${hit.text.substring((offset - 30).coerceAtLeast(0),
                                    (offset + 100).coerceAtMost(hit.text.length)).replace('\n', ' ')}"
                            }.toTypedArray()) { _, index -> jump(file, hits[index].pageIndex) }.showOwned()
                    }
                }
            }.setNegativeButton(android.R.string.cancel, null).showOwned()
    }

    private fun showLinks() = load {
        val (file, page) = target ?: return@load
        val links = withContext(Dispatchers.IO) { PdfPages.content(file, page)?.links.orEmpty() }
        val titles = links.map { it.uri?.toString() ?: getString(R.string.pdf_go_page, it.pageIndex + 1) }
        val builder = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.pdf_page_links)
        if (links.isEmpty()) builder.setMessage(R.string.pdf_no_links)
        else builder.setItems(titles.toTypedArray()) { _, index ->
            val link = links[index]
            val url = link.uri
            if (url == null) jump(file, link.pageIndex)
            else if (url.scheme in setOf("https", "http")) {
                // A PDF may contain untrusted URLs. Opening requires an explicit confirmation.
                MaterialAlertDialogBuilder(requireContext()).setMessage(url.toString())
                    .setPositiveButton(R.string.open_in_browser) { _, _ -> router.openExternalBrowser(url.toString()) }
                    .setNegativeButton(android.R.string.cancel, null).showOwned()
            }
        }
        builder.setPositiveButton(R.string.close, null).showOwned()
    }

    private fun jump(file: File, page: Int) {
        val manga = model.getMangaOrNull() ?: return
        val chapter = manga.chapters.orEmpty().firstOrNull {
            it.url.toUri().path == file.path && PdfPages.chapterPages(it.url)?.contains(page) == true
        } ?: return
        val range = PdfPages.chapterPages(chapter.url) ?: return
        model.switchChapter(chapter.id, page - range.first)
    }

    private fun load(block: suspend () -> Unit) {
        lifecycleScope.launch {
            runCatchingCancellable { block() }.onFailure { error -> if (isAdded) router.showErrorDialog(error) }
        }
    }
}
