package org.koitharu.kotatsu.settings.sources.manage.plugins

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseFragment
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.dialog.setEditText
import org.koitharu.kotatsu.core.ui.util.RecyclerViewOwner
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.container
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.databinding.DialogImportBinding
import org.koitharu.kotatsu.databinding.FragmentSettingsSourcesBinding
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import kotlin.coroutines.resume

@AndroidEntryPoint
class PluginsManageFragment :
	BaseFragment<FragmentSettingsSourcesBinding>(),
	RecyclerViewOwner {

	private val viewModel by viewModels<PluginsManageViewModel>()
	private var pluginsAdapter: PluginManageAdapter? = null
	private var actionMode: ActionMode? = null

	private val importJarLauncher = registerForActivityResult(
		ActivityResultContracts.OpenDocument(),
	) { uri ->
		if (uri != null && isAdded) {
			viewModel.importPlugin(
				uri = uri,
				getOriginalName = { DocumentFile.fromSingleUri(requireContext().applicationContext, it)?.name },
				askName = { askText(R.string.set_plugin_name, it, R.string.plugin_name) },
				askOverwrite = ::askOverwrite,
				onResult = ::showImportResult,
			)
		}
	}

	override val recyclerView: RecyclerView?
		get() = viewBinding?.recyclerView

	override fun onCreateViewBinding(
		inflater: LayoutInflater,
		container: ViewGroup?,
	): FragmentSettingsSourcesBinding {
		return FragmentSettingsSourcesBinding.inflate(inflater, container, false)
	}

	override fun onViewBindingCreated(binding: FragmentSettingsSourcesBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		pluginsAdapter = PluginManageAdapter(::onDeleteClick, ::onUpdateClick, ::onItemClick, ::onItemLongClick)
		with(binding.recyclerView) {
			setHasFixedSize(true)
			layoutManager = LinearLayoutManager(context)
			adapter = pluginsAdapter
		}

		viewLifecycleOwner.lifecycleScope.launch {
			viewModel.content.collect { pluginsAdapter?.emit(it) }
		}
		viewLifecycleOwner.lifecycleScope.launch {
			viewModel.selection.collect(::onSelectionChanged)
		}

		addMenuProvider(
			PluginsMenuProvider(
				appBarOwner = activity as? AppBarOwner,
				onImportClick = ::showImportDialog,
				onSearchQueryChanged = viewModel::setQuery,
			),
		)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val barsInsets = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		val isTablet = !resources.getBoolean(R.bool.is_tablet)
		val isMaster = container?.id == R.id.container_master
		v.setPaddingRelative(
			if (isTablet && !isMaster) 0 else barsInsets.start(v),
			0,
			if (isTablet && isMaster) 0 else barsInsets.end(v),
			barsInsets.bottom,
		)
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
			.build()
	}

	override fun onResume() {
		super.onResume()
		activity?.setTitle(R.string.manage_plugins)
		viewModel.refresh()
	}

	override fun onDestroyView() {
		actionMode?.finish()
		actionMode = null
		pluginsAdapter = null
		super.onDestroyView()
	}

	private fun onItemClick(item: PluginManageItem.Plugin) {
		if (viewModel.selection.value.isNotEmpty()) {
			viewModel.toggleSelection(item.jarName)
			return
		}
		val actions = buildList<Pair<Int, () -> Unit>> {
			add(R.string.rename to { onRenameClick(item) })
            add(R.string.source_update_origin to { onOriginClick(item) })
			if (item.hasUpdate) add(R.string.update to { onUpdateClick(item) })
			add(R.string.delete to { onDeleteClick(item) })
		}
		buildAlertDialog(requireContext()) {
			setTitle(item.displayName)
			setItems(actions.map { getString(it.first) }.toTypedArray()) { _, which -> actions[which].second() }
			setNegativeButton(android.R.string.cancel, null)
		}.show()
	}

    private fun onOriginClick(item: PluginManageItem.Plugin) {
        viewLifecycleOwner.lifecycleScope.launch {
            val input = askText(R.string.source_update_origin, item.repository.orEmpty(), R.string.source_update_origin_choose)
                ?.trim() ?: return@launch
            buildAlertDialog(requireContext()) {
                setTitle(R.string.source_update_origin)
                setMessage(getString(R.string.source_update_origin_consent) + "\n\n" + input)
                setNegativeButton(android.R.string.cancel, null)
                setPositiveButton(android.R.string.ok) { _, _ ->
                    if (viewBinding != null) viewModel.setUpdateOrigin(item, input)
                }
            }.show()
        }
    }

	private fun onItemLongClick(item: PluginManageItem.Plugin) {
		viewModel.toggleSelection(item.jarName)
	}

	private fun onRenameClick(item: PluginManageItem.Plugin) {
		viewLifecycleOwner.lifecycleScope.launch {
			val name = askText(R.string.rename, item.displayName, R.string.plugin_name)?.trim()
			if (name.isNullOrEmpty()) return@launch
			val success = viewModel.renamePlugin(item, name)
			val binding = viewBinding ?: return@launch
			Snackbar.make(
				binding.recyclerView,
				if (success) R.string.load_success else R.string.load_failed,
				Snackbar.LENGTH_SHORT,
			).show()
		}
	}

	private fun onSelectionChanged(selected: Set<String>) {
		if (selected.isEmpty()) {
			actionMode?.finish()
			return
		}
		val mode = actionMode ?: (activity as? AppCompatActivity)?.startSupportActionMode(selectionCallback)
			?: return
		actionMode = mode
		mode.title = resources.getQuantityString(R.plurals.items, selected.size, selected.size)
	}

	private val selectionCallback = object : ActionMode.Callback {

		override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
			mode.menuInflater.inflate(R.menu.mode_plugins, menu)
			return true
		}

		override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

		override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = when (item.itemId) {
			R.id.action_delete -> {
				confirmDeleteSelected()
				true
			}

			else -> false
		}

		override fun onDestroyActionMode(mode: ActionMode) {
			actionMode = null
			viewModel.clearSelection()
		}
	}

	private fun confirmDeleteSelected() {
		val selected = viewModel.selection.value
		buildAlertDialog(requireContext()) {
			setTitle(R.string.delete_plugin)
			setMessage(getString(R.string.confirm_delete_plugin, selected.joinToString()))
			setNegativeButton(android.R.string.cancel, null)
			setPositiveButton(R.string.delete) { _, _ ->
				viewLifecycleOwner.lifecycleScope.launch {
					val success = viewModel.deleteSelected()
					val binding = viewBinding ?: return@launch
					Snackbar.make(
						binding.recyclerView,
						if (success) R.string.plugins_deleted else R.string.load_failed,
						Snackbar.LENGTH_SHORT,
					).show()
				}
			}
		}.show()
	}

	private suspend fun askSelect(names: List<String>): Int? = withContext(Dispatchers.Main) {
		suspendCancellableCoroutine { cont ->
			val dialog = buildAlertDialog(requireContext()) {
				setTitle(R.string.plugin_select_file)
				setItems(names.toTypedArray()) { _, which ->
					if (cont.isActive) cont.resume(which)
				}
				setNegativeButton(android.R.string.cancel) { _, _ ->
					if (cont.isActive) cont.resume(null)
				}
			}
			dialog.setOnDismissListener {
				if (cont.isActive) cont.resume(null)
			}
			dialog.show()
		}
	}

	private fun showImportDialog() {
		val binding = DialogImportBinding.inflate(layoutInflater)
		binding.buttonFile.title = getString(R.string.load_from_storage)
		binding.buttonFile.subtitle = getString(R.string.load_storage_summary)
		binding.buttonFile.setIconResource(R.drawable.ic_storage)
		binding.buttonDir.title = getString(R.string.import_from_github)
		binding.buttonDir.subtitle = getString(R.string.import_github_summary)
		binding.buttonDir.setIconResource(R.drawable.ic_open_external)
		val dialog = buildAlertDialog(requireContext()) {
			setTitle(R.string._import)
			setView(binding.root)
			setNegativeButton(android.R.string.cancel, null)
		}
		binding.buttonFile.setOnClickListener {
			dialog.dismiss()
			importJarLauncher.launch(SUPPORTED_MIME_TYPES)
		}
		binding.buttonDir.setOnClickListener {
			dialog.dismiss()
			viewModel.importGithubPlugin(
				askInput = { askText(R.string.import_from_github, "", null) },
				askSelect = ::askSelect,
				askOverwrite = ::askOverwrite,
				onResult = ::showImportResult,
			)
		}
		dialog.show()
	}

	private fun onDeleteClick(item: PluginManageItem.Plugin) {
		buildAlertDialog(requireContext()) {
			setTitle(R.string.delete_plugin)
			setMessage(getString(R.string.confirm_delete_plugin, item.jarName))
			setNegativeButton(android.R.string.cancel, null)
			setPositiveButton(R.string.delete) { _, _ ->
				viewLifecycleOwner.lifecycleScope.launch {
					val success = viewModel.deletePlugin(item)
					val binding = viewBinding ?: return@launch
					Snackbar.make(
						binding.recyclerView,
						if (success) {
							getString(R.string.deleted_plugin, item.jarName)
						} else {
							getString(R.string.load_failed)
						},
						Snackbar.LENGTH_SHORT,
					).show()
				}
			}
		}.show()
	}

	private fun onUpdateClick(item: PluginManageItem.Plugin) {
		viewLifecycleOwner.lifecycleScope.launch {
			val success = viewModel.updatePlugin(item)
			val binding = viewBinding ?: return@launch
			Snackbar.make(
				binding.recyclerView,
				if (success) R.string.load_success else R.string.load_failed,
				Snackbar.LENGTH_SHORT,
			).show()
		}
	}

	private suspend fun askOverwrite(fileName: String): Boolean = withContext(Dispatchers.Main) {
		suspendCancellableCoroutine { cont ->
			val dialog = buildAlertDialog(requireContext(), isCentered = true) {
				setTitle(R.string.overwrite_plugin)
				setMessage(getString(R.string.overwrite_plugin_summary, fileName))
				setNegativeButton(android.R.string.cancel) { _, _ ->
					if (cont.isActive) {
						cont.resume(false)
					}
				}
				setPositiveButton(R.string.overwrite) { _, _ ->
					if (cont.isActive) {
						cont.resume(true)
					}
				}
			}
			dialog.setOnCancelListener {
				if (cont.isActive) {
					cont.resume(false)
				}
			}
			dialog.show()
		}
	}

	private suspend fun askText(
		titleRes: Int,
		defaultValue: String,
		hintRes: Int?,
	): String? = withContext(Dispatchers.Main) {
		suspendCancellableCoroutine { cont ->
			lateinit var input: android.widget.EditText
			val dialog = buildAlertDialog(requireContext()) {
				input = setEditText(InputType.TYPE_CLASS_TEXT, singleLine = true)
				input.setText(defaultValue)
				if (hintRes != null) {
					input.hint = getString(hintRes)
				}
				setTitle(titleRes)
				setNegativeButton(android.R.string.cancel) { _, _ ->
					if (cont.isActive) {
						cont.resume(null)
					}
				}
				setPositiveButton(android.R.string.ok) { _, _ ->
					if (cont.isActive) {
						cont.resume(input.text?.toString())
					}
				}
			}
			dialog.setOnCancelListener {
				if (cont.isActive) {
					cont.resume(null)
				}
			}
			dialog.show()
		}
	}

	private fun showImportResult(isSuccess: Boolean) {
		val binding = viewBinding ?: return
		Snackbar.make(
			binding.recyclerView,
			if (isSuccess) R.string.load_success else R.string.load_failed,
			Snackbar.LENGTH_LONG,
		).show()
	}

	private companion object {
		val SUPPORTED_MIME_TYPES = arrayOf(
			"application/java-archive",
			"application/x-java-archive",
			"application/vnd.android.package-archive",
			"application/octet-stream",
		)
	}
}
