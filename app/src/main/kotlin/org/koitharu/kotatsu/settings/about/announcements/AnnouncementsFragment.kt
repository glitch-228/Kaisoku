package org.koitharu.kotatsu.settings.about.announcements

import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseFragment
import org.koitharu.kotatsu.databinding.FragmentChangelogBinding
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@AndroidEntryPoint
class AnnouncementsFragment : BaseFragment<FragmentChangelogBinding>(), MenuProvider {
    @Inject lateinit var repository: AnnouncementRepository
    private var loading: Job? = null
    private var items: List<ProjectAnnouncement> = emptyList()
    override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?) =
        FragmentChangelogBinding.inflate(inflater, container, false)

    override fun onViewBindingCreated(binding: FragmentChangelogBinding, savedInstanceState: Bundle?) {
        super.onViewBindingCreated(binding, savedInstanceState)
        binding.textViewContent.movementMethod = LinkMovementMethod.getInstance()
        (requireActivity() as MenuHost).addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
        refresh(false)
    }

    override fun onResume() { super.onResume(); activity?.setTitle(R.string.project_announcements) }
    override fun onCreateMenu(menu: android.view.Menu, inflater: android.view.MenuInflater) {
        menu.add(0, R.id.action_refresh, 0, R.string.browser_source_refresh)
        menu.add(0, R.id.action_mark_read, 1, R.string.announcements_mark_read)
    }
    override fun onMenuItemSelected(item: android.view.MenuItem): Boolean = when (item.itemId) {
        R.id.action_refresh -> { refresh(true); true }
        R.id.action_mark_read -> { repository.markRead(items.mapTo(HashSet()) { it.id }); render(); true }
        else -> false
    }

    private fun refresh(force: Boolean) {
        if (loading?.isActive == true) return
        loading = viewLifecycleOwner.lifecycleScope.launch {
            requireViewBinding().progressBar.isVisible = true
            try {
                items = repository.load(force)
                render()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                if (force) router.showErrorDialog(error)
                render()
            } finally { viewBinding?.progressBar?.isVisible = false }
        }
    }

    private fun render() {
        val text = SpannableStringBuilder()
        if (!repository.enabled) text.append(getString(R.string.announcements_disabled))
        else if (items.isEmpty()) text.append(getString(R.string.announcements_empty))
        for (item in items) {
            val start = text.length
            text.append(item.title)
            if (!repository.isRead(item.id)) text.append(" · ").append(getString(R.string.announcements_unread))
            val end = text.length
            text.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { repository.markRead(setOf(item.id)); render() }
            }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.append("\n").append(DateFormat.getDateInstance().format(Date(item.publishedAt)))
                .append("\n\n").append(item.body).append("\n")
            item.url?.let { url ->
                val linkStart = text.length
                text.append(getString(R.string.open_in_browser))
                text.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) { repository.markRead(setOf(item.id)); router.openExternalBrowser(url) }
                }, linkStart, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            text.append("\n\n")
        }
        requireViewBinding().textViewContent.text = text
    }

    override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        requireViewBinding().scrollView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
        return WindowInsetsCompat.CONSUMED
    }
}
