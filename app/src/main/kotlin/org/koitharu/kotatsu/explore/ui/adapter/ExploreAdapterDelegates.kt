package org.koitharu.kotatsu.explore.ui.adapter

import android.view.View
import androidx.core.view.isVisible
import androidx.core.content.ContextCompat
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.viewpager2.widget.MarginPageTransformer
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getSummary
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.core.ui.list.AdapterDelegateClickListenerAdapter
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.util.ext.drawableStart
import org.koitharu.kotatsu.core.util.ext.recyclerView
import org.koitharu.kotatsu.core.util.ext.setProgressIcon
import org.koitharu.kotatsu.core.util.ext.setTooltipCompat
import org.koitharu.kotatsu.core.util.ext.textAndVisible
import org.koitharu.kotatsu.customsource.domain.CustomMangaSource
import org.koitharu.kotatsu.databinding.ItemExploreButtonsBinding
import org.koitharu.kotatsu.databinding.ItemExploreSourceGridBinding
import org.koitharu.kotatsu.databinding.ItemExploreSourceListBinding
import org.koitharu.kotatsu.databinding.ItemRecommendationBinding
import org.koitharu.kotatsu.databinding.ItemRecommendationMangaBinding
import org.koitharu.kotatsu.explore.ui.model.BrowserSourceItem
import org.koitharu.kotatsu.explore.ui.model.ExploreButtons
import org.koitharu.kotatsu.explore.ui.model.MangaSourceItem
import org.koitharu.kotatsu.explore.ui.model.RecommendationsItem
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.parsers.model.Manga

fun exploreButtonsAD(
	clickListener: View.OnClickListener,
) = adapterDelegateViewBinding<ExploreButtons, ListModel, ItemExploreButtonsBinding>(
	{ layoutInflater, parent -> ItemExploreButtonsBinding.inflate(layoutInflater, parent, false) },
) {

	binding.buttonBookmarks.setOnClickListener(clickListener)
	binding.buttonDownloads.setOnClickListener(clickListener)
	binding.buttonLocal.setOnClickListener(clickListener)
	binding.buttonRandom.setOnClickListener(clickListener)

	bind {
		if (item.isRandomLoading) {
			binding.buttonRandom.setProgressIcon()
		} else {
			binding.buttonRandom.setIconResource(R.drawable.ic_dice)
		}
		binding.buttonRandom.isClickable = !item.isRandomLoading
	}
}

fun exploreRecommendationItemAD(
	itemClickListener: OnListItemClickListener<MangaCompactListModel>,
    mediaListener: (String) -> Unit,
) = adapterDelegateViewBinding<RecommendationsItem, ListModel, ItemRecommendationBinding>(
	{ layoutInflater, parent -> ItemRecommendationBinding.inflate(layoutInflater, parent, false) },
) {

	val adapter = BaseListAdapter<MangaCompactListModel>()
		.addDelegate(ListItemType.MANGA_LIST, recommendationMangaItemAD(itemClickListener))
	binding.pager.adapter = adapter
	binding.pager.offscreenPageLimit = 1
	val peek = context.resources.getDimensionPixelOffset(R.dimen.margin_normal)
	val gap = context.resources.getDimensionPixelOffset(R.dimen.margin_small)
	binding.pager.recyclerView?.apply {
		isNestedScrollingEnabled = false
		clipToPadding = false
		setPadding(peek, 0, peek, 0)
	}
	binding.pager.setPageTransformer(MarginPageTransformer(gap))
	binding.dots.bindToViewPager(binding.pager)

	bind {
		adapter.items = item.manga
        binding.recommendationFilters.isVisible = item.mediaFilter != null
        binding.recommendationFilters.setOnCheckedStateChangeListener(null)
        binding.recommendationFilters.check(when (item.mediaFilter) {
            "MANGA" -> R.id.recommendation_manga
            "NOVEL" -> R.id.recommendation_novels
            else -> R.id.recommendation_all
        })
        binding.recommendationFilters.setOnCheckedStateChangeListener { _, ids ->
            val media = when (ids.firstOrNull()) {
                R.id.recommendation_manga -> "MANGA"
                R.id.recommendation_novels -> "NOVEL"
                else -> "ALL"
            }
            if (media != item.mediaFilter) mediaListener(media)
        }
        binding.recommendationMessage.textAndVisible = if (item.mediaFilter != null && item.manga.isEmpty())
            context.getString(R.string.text_suggestion_holder) else null
        binding.pager.isVisible = item.manga.isNotEmpty()
        binding.dots.isVisible = item.manga.isNotEmpty()
	}
}

fun recommendationMangaItemAD(
	itemClickListener: OnListItemClickListener<MangaCompactListModel>,
) = adapterDelegateViewBinding<MangaCompactListModel, MangaCompactListModel, ItemRecommendationMangaBinding>(
	{ layoutInflater, parent -> ItemRecommendationMangaBinding.inflate(layoutInflater, parent, false) },
) {

	binding.root.setOnClickListener { v ->
		itemClickListener.onItemClick(item, v)
	}
    binding.root.setOnLongClickListener { view -> itemClickListener.onItemLongClick(item, view) }
	bind {
		binding.textViewTitle.text = item.manga.title
		binding.textViewSubtitle.textAndVisible = item.recommendation?.let {
            org.koitharu.kotatsu.suggestions.local.recommendationReasonText(it, context)
        } ?: item.subtitle
		binding.imageViewCover.setImageAsync(item.manga.coverUrl, item.manga.source)
	}
}


fun exploreSourceListItemAD(
	listener: OnListItemClickListener<MangaSourceItem>,
) = adapterDelegateViewBinding<MangaSourceItem, ListModel, ItemExploreSourceListBinding>(
	{ layoutInflater, parent ->
		ItemExploreSourceListBinding.inflate(
			layoutInflater,
			parent,
			false,
		)
	},
	on = { item, _, _ -> item is MangaSourceItem && !item.isGrid },
) {

	AdapterDelegateClickListenerAdapter(this, listener).attach(itemView)
	val iconPinned = ContextCompat.getDrawable(context, R.drawable.ic_pin_small)

	bind {
		binding.textViewTitle.text = item.source.getTitle(context)
		binding.textViewTitle.drawableStart = if (item.source.isPinned) iconPinned else null
		binding.textViewSubtitle.text = item.source.getSummary(context)
		binding.imageViewIcon.setImageAsync(item.source)
	}
}

fun exploreSourceGridItemAD(
	listener: OnListItemClickListener<MangaSourceItem>,
) = adapterDelegateViewBinding<MangaSourceItem, ListModel, ItemExploreSourceGridBinding>(
	{ layoutInflater, parent ->
		ItemExploreSourceGridBinding.inflate(
			layoutInflater,
			parent,
			false,
		)
	},
	on = { item, _, _ -> item is MangaSourceItem && item.isGrid },
) {

	AdapterDelegateClickListenerAdapter(this, listener).attach(itemView)
	val iconPinned = ContextCompat.getDrawable(context, R.drawable.ic_pin_small)

	bind {
		val title = item.source.getTitle(context)
		itemView.setTooltipCompat(
			buildSpannedString {
				bold {
					append(title)
				}
				appendLine()
				append(item.source.getSummary(context))
			},
		)
		binding.textViewTitle.text = title
		binding.textViewTitle.drawableStart = if (item.source.isPinned) iconPinned else null
		binding.imageViewIcon.setImageAsync(item.source)
	}
}

fun exploreBrowserSourceItemAD(
	listener: OnListItemClickListener<BrowserSourceItem>,
) = adapterDelegateViewBinding<BrowserSourceItem, ListModel, ItemExploreSourceListBinding>(
	{ layoutInflater, parent ->
		ItemExploreSourceListBinding.inflate(
			layoutInflater,
			parent,
			false,
		)
	},
) {

	AdapterDelegateClickListenerAdapter(this, listener).attach(itemView)

	bind {
		val mangaSource = CustomMangaSource(item.source)
		binding.textViewTitle.text = item.source.displayName
		binding.textViewTitle.drawableStart = null
		binding.textViewSubtitle.text = mangaSource.getSummary(context)
		binding.imageViewIcon.setImageAsync(mangaSource)
	}
}
