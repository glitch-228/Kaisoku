package org.koitharu.kotatsu.details.translation

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.sheet.BaseAdaptiveSheet
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.SheetSynopsisEditBinding
import org.koitharu.kotatsu.details.ui.DetailsViewModel

@AndroidEntryPoint
class SynopsisEditSheet : BaseAdaptiveSheet<SheetSynopsisEditBinding>() {
    private val details: DetailsViewModel by activityViewModels()
    private val editor: SynopsisEditViewModel by viewModels()

    override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?) =
        SheetSynopsisEditBinding.inflate(inflater, container, false)

    override fun onViewBindingCreated(binding: SheetSynopsisEditBinding, savedInstanceState: Bundle?) {
        super.onViewBindingCreated(binding, savedInstanceState)
        // Drafts are retained by the VM across rotation; no description plaintext is put in saved view state.
        binding.editSynopsis.isSaveEnabled = false
        binding.editSynopsis.doAfterTextChanged { editor.edit(it?.toString().orEmpty()) }
        binding.buttonSave.setOnClickListener { editor.save(details.mangaDetails.value?.toManga()) }
        binding.buttonCancel.setOnClickListener { dismiss() }
        binding.buttonReset.setOnClickListener { editor.edit("") }
        binding.buttonCopyError.setOnClickListener {
            editor.error.value?.let { requireContext().copyToClipboard(getString(R.string.error), it) }
        }
        details.mangaDetails.observe(viewLifecycleOwner) { value ->
            if (value?.isLoaded == true) editor.prepare(value.toManga(), value.description?.toString().orEmpty())
        }
        editor.draft.observe(viewLifecycleOwner) { text ->
            if (binding.editSynopsis.text?.toString() != text) {
                binding.editSynopsis.setText(text)
                binding.editSynopsis.setSelection(text.length)
            }
        }
        fun renderEnabled() {
            val enabled = editor.ready.value && !editor.loading.value
            binding.editSynopsis.isEnabled = enabled
            binding.buttonSave.isEnabled = enabled
            binding.buttonReset.isEnabled = enabled
        }
        editor.ready.observe(viewLifecycleOwner) { renderEnabled() }
        editor.loading.observe(viewLifecycleOwner) {
            binding.progress.isVisible = it
            renderEnabled()
        }
        editor.error.observe(viewLifecycleOwner) {
            binding.textError.text = it?.lineSequence()?.firstOrNull()?.take(240)
            binding.textError.isVisible = it != null
            binding.buttonCopyError.isVisible = it != null
        }
        editor.saved.observe(viewLifecycleOwner) {
            if (it) { details.reload(force = false); dismiss() }
        }
    }

    override fun onStart() { super.onStart(); setExpanded(true, false) }

    override fun onDismiss(dialog: android.content.DialogInterface) {
        if (activity?.isChangingConfigurations != true) editor.discard()
        super.onDismiss(dialog)
    }

    override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
        val mask = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
        v.updatePadding(bottom = insets.getInsets(mask).bottom)
        return insets.consume(v, mask, bottom = true)
    }

    companion object {
        fun show(manager: FragmentManager) {
            if (manager.isStateSaved || manager.findFragmentByTag("SynopsisEdit") != null) return
            SynopsisEditSheet().show(manager, "SynopsisEdit")
        }
    }
}
