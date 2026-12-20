package org.koitharu.kotatsu.reader.ui

import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import androidx.core.view.MenuProvider
import org.koitharu.kotatsu.R

class ReaderMenuProvider(
    private val canOpenChapter: () -> Boolean,
    private val openChapter: () -> Unit,
    private val canOpenPdf: () -> Boolean = { false },
    private val controlsFolded: () -> Boolean,
    private val foldControls: () -> Unit,
    private val openPdf: () -> Unit = {},
) : MenuProvider {

	override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
		menuInflater.inflate(R.menu.opt_reader, menu)
	}

    override fun onPrepareMenu(menu: Menu) {
        menu.findItem(R.id.action_open_chapter_browser)?.isEnabled = canOpenChapter()
        menu.findItem(R.id.action_fold_reader_controls)?.isVisible = !controlsFolded()
        menu.findItem(R.id.action_pdf_tools)?.isVisible = canOpenPdf()
    }

	override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
		return when (menuItem.itemId) {
            R.id.action_fold_reader_controls -> { foldControls(); true }
            R.id.action_pdf_tools -> { openPdf(); true }
            R.id.action_open_chapter_browser -> {
                openChapter()
                true
            }

			R.id.action_info -> {
				// TODO
				true
			}

			else -> false
		}
	}
}
