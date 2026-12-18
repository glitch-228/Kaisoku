package org.koitharu.kotatsu.details.ui

import android.view.Menu
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import org.koitharu.kotatsu.R

/** Present the existing menu commands next to their content, without a second mutation path. */
internal object DetailsContextActions {
    private val submenuBackCommands = setOf(
        R.id.action_title_tools_back,
        R.id.action_source_tools_back,
        R.id.action_archive_tools_back,
    )
    val railCommands = arrayOf(
        R.id.refined_download to R.id.action_save,
        R.id.refined_share to R.id.action_share,
        R.id.refined_alternatives to R.id.action_alternatives,
    )
    private val commands = railCommands + arrayOf(
        R.id.refined_translate_synopsis to R.id.action_translate_synopsis,
        R.id.refined_edit_metadata to R.id.action_edit_synopsis,
    )

    @android.annotation.SuppressLint("RestrictedApi") // App-owned native menu; keep the existing command dispatch.
    fun bind(root: View, menu: Menu) {
        (menu as? androidx.appcompat.view.menu.MenuBuilder)?.setOptionalIconsVisible(false)
        for ((viewId, commandId) in commands) {
            val view = root.findViewById<View>(viewId) ?: continue
            val item = menu.findItem(commandId) ?: continue
            view.isVisible = item.isVisible
            view.isEnabled = item.isEnabled
            if (view is TextView) view.text = item.title
            view.contentDescription = item.title
            androidx.appcompat.widget.TooltipCompat.setTooltipText(view, item.title)
            view.setOnClickListener { menu.performIdentifierAction(commandId, 0) }
            item.isVisible = false
        }
        for (rowId in intArrayOf(R.id.refined_primary_actions)) {
            val row = root.findViewById<android.view.ViewGroup>(rowId) ?: continue
            row.isVisible = (0 until row.childCount).any { row.getChildAt(it).id != R.id.details_expand_actions && row.getChildAt(it).visibility == View.VISIBLE }
        }
        // Tracking already has a labeled Manage button in the details content.
        if (root.findViewById<View>(R.id.button_scrobbling_more) != null) {
            menu.findItem(R.id.action_scrobbling)?.isVisible = false
        }
        for (groupId in intArrayOf(R.id.refined_menu_title, R.id.refined_menu_source, R.id.refined_menu_archive)) {
            val item = menu.findItem(groupId) ?: continue
            val submenu = item.subMenu
            (submenu as? androidx.appcompat.view.menu.MenuBuilder)?.setOptionalIconsVisible(false)
            item.isVisible = submenu != null && (0 until submenu.size()).any { index ->
                val command = submenu.getItem(index)
                command.isVisible && command.itemId !in submenuBackCommands
            }
        }
    }

    fun handleSubmenuBack(itemId: Int, toolbar: Toolbar, lifecycle: Lifecycle): Boolean {
        if (itemId !in submenuBackCommands) return false
        toolbar.dismissPopupMenus()
        // The native menu finishes handling this click before the parent overflow is reopened.
        toolbar.post {
            if (toolbar.isAttachedToWindow && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                toolbar.showOverflowMenu()
            }
        }
        return true
    }
}
