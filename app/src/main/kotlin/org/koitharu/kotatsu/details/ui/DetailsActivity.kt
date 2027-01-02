package org.koitharu.kotatsu.details.ui

import org.koitharu.kotatsu.core.util.ext.isHttpUrl

import android.app.assist.AssistContent
import android.content.Context
import android.content.Intent
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.SpannedString
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.core.text.buildSpannedString
import androidx.core.text.inSpans
import android.text.format.DateFormat
import android.widget.LinearLayout
import java.util.Date
import androidx.core.text.method.LinkMovementMethodCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.view.updatePaddingRelative
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.TransitionManager
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.request.lifecycle
import coil3.request.transformations
import coil3.size.Precision
import coil3.size.Size as CoilSize
import coil3.transform.RoundedCornersTransformation
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.color.MaterialColors
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.community.data.CommunityRepository
import org.koitharu.kotatsu.community.ui.CommunityActivity
import org.koitharu.kotatsu.core.image.CoilMemoryCacheKey
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.model.getSummary
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.model.titleResId
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.os.AppShortcutManager
import org.koitharu.kotatsu.core.parser.favicon.faviconUri
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.BaseListAdapter
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.image.FaviconDrawable
import org.koitharu.kotatsu.core.ui.image.TextDrawable
import org.koitharu.kotatsu.core.ui.image.TextViewTarget
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.ui.sheet.BottomSheetCollapseCallback
import org.koitharu.kotatsu.core.ui.util.MenuInvalidator
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.ui.widgets.ChipsView
import org.koitharu.kotatsu.core.util.FileSize
import org.koitharu.kotatsu.core.util.LocaleUtils
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.core.util.ext.drawableStart
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.enqueueWith
import org.koitharu.kotatsu.core.util.ext.getQuantityStringSafe
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.isTextTruncated
import org.koitharu.kotatsu.core.util.ext.joinToStringWithLimit
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.parentView
import org.koitharu.kotatsu.core.util.ext.setTooltipCompat
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.core.util.ext.textAndVisible
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.databinding.ActivityDetailsBinding
import org.koitharu.kotatsu.databinding.LayoutDetailsTableBinding
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.data.ReadingTime
import org.koitharu.kotatsu.details.service.MangaPrefetchService
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.model.HistoryInfo
import org.koitharu.kotatsu.details.ui.scrobbling.ScrobblingItemDecoration
import org.koitharu.kotatsu.details.ui.scrobbling.ScrollingInfoAdapter
import org.koitharu.kotatsu.download.ui.worker.DownloadStartedObserver
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.list.ui.adapter.ListItemType
import org.koitharu.kotatsu.list.ui.adapter.mangaGridItemAD
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.size.StaticItemSizeResolver
import org.koitharu.kotatsu.main.ui.owners.BottomSheetOwner
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import org.koitharu.kotatsu.parsers.util.toTitleCase
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingInfo
import javax.inject.Inject
import kotlin.math.roundToInt
import com.google.android.material.R as materialR

@AndroidEntryPoint
class DetailsActivity :
    BaseActivity<ActivityDetailsBinding>(),
    View.OnClickListener,
    View.OnLayoutChangeListener,
    ViewTreeObserver.OnDrawListener,
    ChipsView.OnChipClickListener,
    OnListItemClickListener<Bookmark>,
    SwipeRefreshLayout.OnRefreshListener,
    AuthorSpan.OnAuthorClickListener,
    BottomSheetOwner, org.koitharu.kotatsu.favourites.ui.categories.select.FavoriteDropdownAnchor, ChapterBackgroundOwner {

    @Inject
    lateinit var shortcutManager: AppShortcutManager

    @Inject
    lateinit var coil: ImageLoader

    @Inject
    lateinit var settings: AppSettings
    @Inject lateinit var linkSourceRecovery: org.koitharu.kotatsu.core.parser.LinkSourceRecovery
    @Inject lateinit var mangaLinkResolver: org.koitharu.kotatsu.core.parser.MangaLinkResolver
    @Inject lateinit var recommendationUi: org.koitharu.kotatsu.suggestions.local.RecommendationUi
    @Inject lateinit var communitySimilarUi: org.koitharu.kotatsu.community.ui.CommunitySimilarUi

    @Inject
    lateinit var community: CommunityRepository

    private val viewModel: DetailsViewModel by viewModels()
    private lateinit var menuProvider: DetailsMenuProvider
    private lateinit var infoBinding: LayoutDetailsTableBinding
    private lateinit var detailsContent: View
    private var actionRail: DetailsActionRail? = null
    private var synopsisErrorDialog: android.app.Dialog? = null
    private var inlineChapters: InlineChaptersController? = null
    private var inlineChaptersEnabled = false
    private var appliedBrightness = -1
    private var linkHandedOff = false

    private fun updateBackdropBrightness() {
        val percent = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
            .getInt("details_brightness", 100).coerceIn(40, 140)
        if (percent == appliedBrightness) return
        appliedBrightness = percent
        val scale = percent / 100f
        viewBinding.backdrop.colorFilter = if (percent == 100) null else {
            android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply {
                setScale(scale, scale, scale, 1f)
            })
        }
    }

    private var backdropScroll: DetailsBackdropScroll? = null
    private var chapterBackground: ChapterBackground? = null
    override fun attachChapterBackground(list: RecyclerView, firstItem: Int): java.io.Closeable =
        chapterBackground?.attach(list, firstItem) ?: java.io.Closeable { }

    private val contentScrollView: View
        get() = inlineChapters?.recyclerView ?: viewBinding.scrollView
    val isInlineChapterSelectionActive: Boolean
        get() = inlineChapters?.isSelectionActive == true
    private var communitySummaryJob: Job? = null
    private var communityRetryJob: Job? = null
    private var communitySummaryKey: String? = null
    private var communityRetriedKey: String? = null

    override val favoriteDropdownAnchor: View? get() = viewBinding.chipFavorite
    override val favoriteDropdownMangaId: Long? get() = viewModel.getMangaOrNull()?.id

    override val bottomSheet: View?
        get() = viewBinding.containerBottomSheet

    override fun onCreate(savedInstanceState: Bundle?) {
        org.koitharu.kotatsu.core.archive.ArchiveSessionLifecycle.enforceBeforeDisplay()
        super.onCreate(savedInstanceState)
        setContentView(ActivityDetailsBinding.inflate(layoutInflater))
        // The inline chapter adapter may detach/recycle this header; retain its actual view owner.
        detailsContent = viewBinding.scrollView.getChildAt(0)
        infoBinding = LayoutDetailsTableBinding.bind(detailsContent)
        inlineChaptersEnabled = settings.isDetailsChaptersInline
        if (inlineChaptersEnabled) {
            inlineChapters = InlineChaptersController(this, viewModel, settings, viewBinding.scrollView)
        }
        actionRail = DetailsActionRail(this, lifecycle, viewBinding.root as DetailsGestureLayout,
            { bottomSheet }, { isInlineChapterSelectionActive }, contentRoot = detailsContent)
        detailsContent.findViewById<View>(R.id.refined_translate_synopsis).setOnLongClickListener {
            viewModel.inlineSynopsis.cancel()
            router.openReaderTranslationSettings()
            true
        }
        viewModel.inlineSynopsis.state.observe(this) { renderSynopsis() }
        settings.observeChanges().filter { it == null || it.startsWith("translate_") }.observe(this) {
            viewModel.inlineSynopsis.refreshConfiguration()
        }
        settings.observe("details_action_side").observe(this) { actionRail?.place() }
        setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        viewBinding.chipFavorite.setOnClickListener(this)
        infoBinding.textViewLocal.setOnClickListener(this)
        infoBinding.textViewSource.setOnClickListener(this)
        viewBinding.imageViewCover.setOnClickListener(this)
        viewBinding.backdropClickArea.setOnClickListener(this)
        viewBinding.textViewTitle.setTextIsSelectable(false)
        viewBinding.textViewSubtitle.setTextIsSelectable(false)
        viewBinding.textViewTitle.setOnClickListener(this)
        viewBinding.textViewSubtitle.setOnClickListener(this)
        viewBinding.buttonDescriptionMore.setOnClickListener(this)
        viewBinding.buttonScrobblingMore.setOnClickListener(this)
        viewBinding.buttonRelatedMore.setOnClickListener(this)
        viewBinding.buttonCommunity?.setOnClickListener(this)
        viewBinding.textViewDescription.addOnLayoutChangeListener(this)
        viewBinding.swipeRefreshLayout.setOnRefreshListener(this)
        viewBinding.textViewDescription.viewTreeObserver.addOnDrawListener(this)
        infoBinding.textViewAuthor.movementMethod = LinkMovementMethodCompat.getInstance()
        viewBinding.textViewDescription.movementMethod = LinkMovementMethodCompat.getInstance()
        viewBinding.chipsTags.onChipClickListener = this
        setupBackdropChrome()
        val titleCoordinator = TitleScrollCoordinator(viewBinding.textViewTitle)
        inlineChapters?.recyclerView?.let(titleCoordinator::attach)
            ?: titleCoordinator.attach(viewBinding.scrollView)
        if (settings.isDescriptionExpanded) {
            viewBinding.textViewDescription.maxLines = Int.MAX_VALUE - 1
        }
        viewBinding.containerBottomSheet?.let { sheet ->
            sheet.setOnClickListener(this)
            sheet.addOnLayoutChangeListener(this)
            onBackPressedDispatcher.addCallback(BottomSheetCollapseCallback(sheet))
            BottomSheetBehavior.from(sheet).addBottomSheetCallback(
                DetailsBottomSheetCallback(viewBinding.swipeRefreshLayout, checkNotNull(viewBinding.navbarDim)),
            )
        }

        val appRouter = router
        combine(viewModel.mangaDetails.filterNotNull(), viewModel.selectedBranch, ::Pair)
            .observe(this) { (details, branch) -> onMangaUpdated(details, branch) }
        viewModel.coverUrl.observe(this, ::loadCover)
        viewModel.backdropUrl.observe(this, ::loadBackdrop)
        viewModel.onMangaRemoved.observeEvent(this, ::onMangaRemoved)
        viewModel.onError
            .filterNot { appRouter.isChapterPagesSheetShown() }
            .observeEvent(this, DetailsErrorObserver(this, viewModel, exceptionResolver))
        viewModel.onActionDone
            .filterNot { appRouter.isChapterPagesSheetShown() }
            .observeEvent(this, ReversibleActionObserver(contentScrollView))
        combine(viewModel.historyInfo, viewModel.isLoading, ::Pair).observe(this) {
            onHistoryChanged(it.first, it.second)
        }
        viewModel.isLoading.observe(this, ::onLoadingStateChanged)
        viewModel.scrobblingInfo.observe(this, ::onScrobblingInfoChanged)
        viewModel.localSize.observe(this, ::onLocalSizeChanged)
        viewModel.relatedManga.observe(this, ::onRelatedMangaChanged)
        settings.observe(AppSettings.KEY_SUGGESTIONS_TITLE_ONLY, AppSettings.KEY_SUGGESTIONS_LEGACY)
            .observe(this) { updateRelatedTitle() }
        viewModel.recommendationError.observe(this) { error ->
            val details = error?.takeIf { it.isNotBlank() && settings.isRelatedMangaEnabled && !settings.useLegacySuggestions }
            viewBinding.buttonRecommendationErrorDetails?.isVisible = details != null
            viewBinding.buttonRecommendationErrorDetails?.setOnClickListener {
                details?.let { org.koitharu.kotatsu.suggestions.local.showRecommendationErrorDetails(this, it) }
            }
        }
        viewModel.favouriteCategories.observe(this, ::onFavoritesChanged)
        viewModel.favoriteDate.observe(this, ::onFavoriteDateChanged)
        val menuInvalidator = MenuInvalidator(this)
        viewModel.isStatsAvailable.observe(this, menuInvalidator)
        viewModel.remoteManga.observe(this, menuInvalidator)
        viewModel.isSavedMetadataOnly.observe(this, menuInvalidator)
        viewModel.tags.observe(this, ::onTagsChanged)
        viewModel.chapters.observe(this, PrefetchObserver(this) { viewModel.mangaDetails.value?.toManga() })
        viewModel.onDownloadStarted
            .filterNot { appRouter.isChapterPagesSheetShown() }
            .observeEvent(this, DownloadStartedObserver(contentScrollView))
        menuProvider = DetailsMenuProvider(
            activity = this,
            viewModel = viewModel,
            snackbarHost = contentScrollView,
            appShortcutManager = shortcutManager,
        )
        addMenuProvider(menuProvider)
        addMenuProvider(object : androidx.core.view.MenuProvider {
            override fun onCreateMenu(menu: android.view.Menu, inflater: android.view.MenuInflater) = Unit
            override fun onPrepareMenu(menu: android.view.Menu) {
                menu.findItem(R.id.action_recommendation_provider_match)?.isVisible =
                    viewModel.manga.value != null && settings.publicRecommendations && !settings.useLegacySuggestions
                DetailsContextActions.bind(detailsContent, menu)
                actionRail?.bind(menu)
                renderSynopsis()
            }
            override fun onMenuItemSelected(item: android.view.MenuItem): Boolean {
                if (DetailsContextActions.handleSubmenuBack(item.itemId, viewBinding.toolbar, lifecycle)) return true
                if (item.itemId != R.id.action_recommendation_provider_match) return false
                viewModel.getMangaOrNull()?.let { seed ->
                    recommendationUi.confirmProvider(seed, viewBinding.root, lifecycleScope) { router.openRelated(seed) }
                }
                return true
            }
        })
        // A recovery prompt/installation belongs to the old activity lifecycle; replay its original
        // URL after recreation instead of retaining a dialog callback or a partially resolved seed.
        if (savedInstanceState != null && isUnresolvedTitleLink()) viewModel.reload(force = false)
    }

    private fun isUnresolvedTitleLink(): Boolean =
        org.koitharu.kotatsu.core.nav.MangaIntent(intent).mangaId == 0L &&
            intent.data?.let { org.koitharu.kotatsu.core.parser.MangaLinkResolver.isValidLink(it.toString()) } == true

    override fun onResume() {
        org.koitharu.kotatsu.core.archive.ArchiveSessionLifecycle.enforceBeforeDisplay()
        super.onResume()
        updateRelatedTitle()
        updateBackdropBrightness()
        viewModel.inlineSynopsis.refreshConfiguration()
        actionRail?.place()
        if (inlineChaptersEnabled != settings.isDetailsChaptersInline) {
            inlineChapters?.collapseSearch()
            recreate()
        }
    }

    override fun onStop() {
        synopsisErrorDialog?.window?.decorView?.let { org.koitharu.kotatsu.core.archive.clearArchiveDisplayViews(it) }
        synopsisErrorDialog?.dismiss()
        synopsisErrorDialog = null
        super.onStop()
    }

    override fun onDestroy() {
        backdropScroll?.close()
        backdropScroll = null
        chapterBackground?.close()
        chapterBackground = null
        actionRail?.close()
        actionRail = null
        inlineChapters?.close()
        inlineChapters = null
        super.onDestroy()
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        viewModel.getMangaOrNull()?.publicUrl?.toUriOrNull()?.let { outContent.webUri = it }
    }

    override fun isNsfwContent(): Flow<Boolean> = viewModel.manga.map { it?.contentRating == ContentRating.ADULT }

    override fun onClick(v: View) {
        when (v.id) {
            R.id.textView_source -> {
                val manga = viewModel.getMangaOrNull() ?: return
                router.openList(manga.source, null, null)
            }

            R.id.textView_local -> {
                val manga = viewModel.getMangaOrNull() ?: return
                router.showLocalInfoDialog(manga)
            }

            R.id.chip_favorite -> {
                val manga = viewModel.getMangaOrNull() ?: return
                router.showFavoriteDropdown(manga)
            }

            R.id.imageView_cover -> {
                val manga = viewModel.getMangaOrNull() ?: return
                router.openImage(
                    url = viewModel.coverUrl.value ?: return,
                    source = manga.source,
                    preview = CoilMemoryCacheKey.from(viewBinding.imageViewCover),
                    anchor = v,
                    manga = manga,
                )
            }

            R.id.backdrop_click_area -> {
                val manga = viewModel.getMangaOrNull() ?: return
                router.openImage(
                    url = viewModel.backdropUrl.value ?: return,
                    source = manga.source,
                    preview = CoilMemoryCacheKey.from(viewBinding.backdrop),
                    anchor = viewBinding.backdrop,
                    manga = manga,
                )
            }

            R.id.button_description_more -> {
                val tv = viewBinding.textViewDescription
                if (tv.context.isAnimationsEnabled) {
                    tv.parentView?.let {
                        TransitionManager.beginDelayedTransition(it)
                    }
                }
                if (tv.maxLines in 1 until Integer.MAX_VALUE) {
                    tv.maxLines = Integer.MAX_VALUE
                } else {
                    tv.maxLines = resources.getInteger(R.integer.details_description_lines)
                }
            }

            R.id.button_scrobbling_more -> {
                router.showScrobblingSelectorSheet(
                    manga = viewModel.getMangaOrNull() ?: return,
                    scrobblerService = viewModel.scrobblingInfo.value.firstOrNull()?.scrobbler,
                )
            }

            R.id.button_related_more -> {
                val manga = viewModel.getMangaOrNull() ?: return
                router.openRelated(manga)
            }

            R.id.button_community -> {
                val manga = viewModel.getMangaOrNull() ?: return
                startActivity(
                    Intent(this, CommunityActivity::class.java)
                        .putExtra(AppRouter.KEY_MANGA, ParcelableManga(manga)),
                )
            }

            R.id.textView_title -> {
                val title = viewModel.getMangaOrNull()?.title?.nullIfEmpty() ?: return
                showTextDialog(title)
            }

            R.id.textView_subtitle -> {
                val titles = viewModel.getMangaOrNull()
                    ?.altTitles
                    ?.joinToString("\n")
                    ?.nullIfEmpty() ?: return
                showTextDialog(titles)
            }
        }
    }

    override fun onAuthorClick(author: String) {
        router.showAuthorDialog(author, viewModel.getMangaOrNull()?.source ?: return)
    }

    override fun onChipClick(chip: Chip, data: Any?) {
        val tag = data as? MangaTag ?: return
        router.showTagDialog(tag)
    }

    override fun onItemClick(item: Bookmark, view: View) {
        router.openReader(ReaderIntent.Builder(view.context).bookmark(item).incognito().build())
        Toast.makeText(view.context, R.string.incognito_mode, Toast.LENGTH_SHORT).show()
    }

    override fun onRefresh() {
        viewModel.reload()
    }

    fun refreshCover() {
        if (settings.isCoverRefreshActionEnabled && viewModel.coverUrl.value?.isHttpUrl() == true &&
            viewModel.localArchiveFile == null) {
            viewBinding.imageViewCover.reload(skipCache = true)
        }
    }

    override fun onDraw() {
        viewBinding.run {
            buttonDescriptionMore.isVisible = textViewDescription.maxLines == Int.MAX_VALUE ||
                textViewDescription.isTextTruncated
        }
    }

    override fun onLayoutChange(
        v: View?,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        oldLeft: Int,
        oldTop: Int,
        oldRight: Int,
        oldBottom: Int
    ) {
        with(viewBinding) {
            containerBottomSheet?.let { sheet ->
                val peekHeight = BottomSheetBehavior.from(sheet).peekHeight
                if (contentScrollView.paddingBottom != peekHeight) {
                    contentScrollView.updatePadding(bottom = peekHeight)
                }
            }
        }
    }

    override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
        val typeMask = WindowInsetsCompat.Type.systemBars()
        val barsInsets = insets.getInsets(typeMask)
        if (viewBinding.cardChapters != null) {
            // landscape
            viewBinding.cardChapters?.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                topMargin = barsInsets.top + resources.getDimensionPixelOffset(R.dimen.grid_spacing_outer)
                marginEnd = barsInsets.end(v) + resources.getDimensionPixelOffset(R.dimen.side_card_offset)
                bottomMargin = barsInsets.bottom + resources.getDimensionPixelOffset(R.dimen.side_card_offset)
            }
            contentScrollView.updatePaddingRelative(
                bottom = barsInsets.bottom,
                start = barsInsets.start(v),
            )
            viewBinding.appbar.updatePaddingRelative(
                start = barsInsets.start(v),
            )
            return insets.consume(v, typeMask, bottom = true, end = true)
        } else {
            viewBinding.navbarDim?.updateLayoutParams {
                height = barsInsets.bottom
            }
            return insets
        }
    }

    private fun onFavoritesChanged(categories: Set<FavouriteCategory>) {
        invalidateOptionsMenu()
        val chip = viewBinding.chipFavorite
        chip.setChipIconResource(if (categories.isEmpty()) R.drawable.ic_heart_outline else R.drawable.ic_heart)
        chip.text = if (categories.isEmpty()) {
            getString(R.string.add_to_favourites)
        } else {
            categories.joinToStringWithLimit(this, FAV_LABEL_LIMIT) { it.title }
        }
    }

    private fun onFavoriteDateChanged(date: Long?) {
        if (date != null && date > 0L) {
            val dateStr = DateFormat.getDateFormat(this).format(Date(date))
            infoBinding.textViewFavouriteDate.text = dateStr
            infoBinding.metaFavouriteCell.isVisible = true
        } else {
            infoBinding.metaFavouriteCell.isVisible = false
        }
        updateMetaTableLayout()
    }

    private fun onLocalSizeChanged(size: Long) {
        if (size == 0L) {
            infoBinding.metaLocalCell.isVisible = false
        } else {
            infoBinding.textViewLocal.text = FileSize.BYTES.format(this, size)
            infoBinding.metaLocalCell.isVisible = true
        }
        updateMetaTableLayout()
    }

    private fun updateMetaTableLayout() {
        val isLocalVisible = infoBinding.metaLocalCell.isVisible
        val isFavouriteVisible = infoBinding.metaFavouriteCell.isVisible

        val params = infoBinding.metaFavouriteCell.layoutParams as? LinearLayout.LayoutParams

        if (isFavouriteVisible && !isLocalVisible) {
            if (infoBinding.metaFavouriteCell.parent != infoBinding.metaRatingLocalRow) {
                (infoBinding.metaFavouriteCell.parent as? ViewGroup)?.removeView(infoBinding.metaFavouriteCell)
                infoBinding.metaRatingLocalRow.addView(infoBinding.metaFavouriteCell)
            }
            if (params != null) {
                params.width = 0
                params.weight = 1f
                infoBinding.metaFavouriteCell.layoutParams = params
            }
            infoBinding.metaFavouriteRow.isVisible = false
            infoBinding.metaRatingLocalRow.isVisible = true
        } else if (isFavouriteVisible && isLocalVisible) {
            if (infoBinding.metaFavouriteCell.parent != infoBinding.metaFavouriteRow) {
                (infoBinding.metaFavouriteCell.parent as? ViewGroup)?.removeView(infoBinding.metaFavouriteCell)
                infoBinding.metaFavouriteRow.addView(infoBinding.metaFavouriteCell)
            }
            if (params != null) {
                params.width = ViewGroup.LayoutParams.MATCH_PARENT
                params.weight = 0f
                infoBinding.metaFavouriteCell.layoutParams = params
            }
            infoBinding.metaFavouriteRow.isVisible = true
            infoBinding.metaRatingLocalRow.isVisible = true
        } else {
            if (infoBinding.metaFavouriteCell.parent != infoBinding.metaFavouriteRow) {
                (infoBinding.metaFavouriteCell.parent as? ViewGroup)?.removeView(infoBinding.metaFavouriteCell)
                infoBinding.metaFavouriteRow.addView(infoBinding.metaFavouriteCell)
            }
            infoBinding.metaFavouriteRow.isVisible = false
            infoBinding.metaRatingLocalRow.isVisible = infoBinding.metaRatingCell.isVisible || isLocalVisible
        }
    }

    private fun updateRelatedTitle() {
        viewBinding.textViewRelatedTitle.setText(when {
            settings.useLegacySuggestions -> R.string.related_manga
            settings.useTitleOnlySuggestions -> R.string.recommendations_similar_beta
            else -> R.string.recommendations_beta
        })
    }

    private fun onRelatedMangaChanged(related: List<MangaListModel>) {
        updateRelatedTitle()
        if (related.isEmpty()) {
            (viewBinding.recyclerViewRelated.adapter as? BaseListAdapter<ListModel>)?.items = emptyList()
            viewBinding.groupRelated.isVisible = settings.isRelatedMangaEnabled && !settings.useLegacySuggestions
            return
        }
        val rv = viewBinding.recyclerViewRelated

        @Suppress("UNCHECKED_CAST")
        val adapter = (rv.adapter as? BaseListAdapter<ListModel>) ?: BaseListAdapter<ListModel>()
            .addDelegate(
                ListItemType.MANGA_GRID,
                mangaGridItemAD(
                    sizeResolver = StaticItemSizeResolver(resources.getDimensionPixelSize(R.dimen.smaller_grid_width)),
                clickListener = object : OnListItemClickListener<MangaListModel> {
                    override fun onItemClick(item: MangaListModel, view: View) {
                        if (item.recommendation?.target is org.koitharu.kotatsu.suggestions.local.RecommendationTarget.PublicTitle)
                            recommendationUi.findReadableSource(item.manga, view, lifecycleScope, router)
                        else router.openDetails(item.toMangaWithOverride())
                    }
                    override fun onItemLongClick(item: MangaListModel, view: View) = recommendationUi.feedback(item.recommendation, view, lifecycleScope)
                }),
            ).also { rv.adapter = it }
        adapter.items = related
        viewBinding.groupRelated.isVisible = true
    }

    private fun onLoadingStateChanged(isLoading: Boolean) {
        viewBinding.swipeRefreshLayout.isRefreshing = isLoading
    }

    private fun onScrobblingInfoChanged(scrobblings: List<ScrobblingInfo>) {
        var adapter = viewBinding.recyclerViewScrobbling.adapter as? ScrollingInfoAdapter
        // Keep the existing Manage entry available for the first tracker link as well.
        viewBinding.groupScrobbling.isGone = !viewModel.isScrobblingAvailable
        if (adapter != null) {
            adapter.items = scrobblings
        } else {
            adapter = ScrollingInfoAdapter(router)
            adapter.items = scrobblings
            viewBinding.recyclerViewScrobbling.adapter = adapter
            viewBinding.recyclerViewScrobbling.addItemDecoration(ScrobblingItemDecoration())
        }
    }

    private fun renderSynopsis() {
        val state = viewModel.inlineSynopsis.state.value
        if (state.error == null && synopsisErrorDialog != null) {
            synopsisErrorDialog?.window?.decorView?.let { org.koitharu.kotatsu.core.archive.clearArchiveDisplayViews(it) }
            synopsisErrorDialog?.dismiss()
            synopsisErrorDialog = null
        }
        val original = viewModel.mangaDetails.value?.description
        val displayed = state.translation ?: original.ifNullOrEmpty { getString(R.string.no_description) }
        with(viewBinding) {
            // Encrypted book text never enters TextView saved-instance state.
            textViewDescription.isSaveEnabled = !state.sensitive && viewModel.localArchiveFile == null
            if (textViewDescription.text.toString() != displayed.toString()) textViewDescription.text = displayed
            textViewDescriptionTitle.text = if (state.translation != null)
                "${getString(R.string.description)} ${getString(R.string.translation_display_marker)}"
            else getString(R.string.description)
        }
        detailsContent.findViewById<View>(R.id.refined_description_actions).isVisible = state.loading || state.error != null
        detailsContent.findViewById<TextView>(R.id.synopsis_inline_status).apply {
            text = if (state.loading && state.totalParts > 0) getString(R.string.synopsis_translation_progress,
                state.completedParts, state.totalParts)
            else if (state.loading) getString(R.string.synopsis_translation_loading) else ""
        }
        detailsContent.findViewById<View>(R.id.synopsis_inline_error).apply {
            isVisible = state.error != null
            setOnClickListener { showSynopsisError() }
        }
        detailsContent.findViewById<androidx.appcompat.widget.AppCompatImageButton>(R.id.refined_translate_synopsis).apply {
            contentDescription = getString(when {
                state.loading -> R.string.cancel
                state.translation != null -> R.string.synopsis_translation_original
                state.hasResult -> R.string.synopsis_translation_result
                else -> R.string.synopsis_translation_translate
            }) + "; " + getString(R.string.synopsis_translation_hold_settings)
            val image = if (state.loading) R.drawable.ic_close else R.drawable.ic_translate
            if (tag != image) {
                setImageResource(image)
                tag = image
            }
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, contentDescription)
        }
    }

    private fun showSynopsisError() {
        if (synopsisErrorDialog?.isShowing == true) return
        val state = viewModel.inlineSynopsis.state.value
        val error = state.error ?: return
        synopsisErrorDialog = buildAlertDialog(this) {
            setTitle(R.string.synopsis_translate_beta)
            setMessage(error)
            setPositiveButton(R.string.synopsis_translation_copy_error) { _, _ ->
                // Re-read current state: a source change or archive lock may retire this result.
                val current = viewModel.inlineSynopsis.state.value
                current.error?.let { text ->
                    val clip = android.content.ClipData.newPlainText(getString(R.string.synopsis_translate_beta), text)
                    if (current.sensitive) clip.description.extras = android.os.PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                    getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(clip)
                }
            }
            setNegativeButton(android.R.string.cancel, null)
        }.also { it.show() }
    }

    private fun onMangaUpdated(details: MangaDetails, branch: String?) {
        if (!linkHandedOff && isUnresolvedTitleLink()) {
            linkHandedOff = true
            router.openDetails(details.toManga())
            finish()
            return
        }
        val manga = details.toManga()
        with(viewBinding) {
            textViewTitle.text = manga.title
            textViewSubtitle.textAndVisible = manga.altTitles.joinToString("\n")
            textViewNsfw16.isVisible = manga.contentRating == ContentRating.SUGGESTIVE
            textViewNsfw18.isVisible = manga.contentRating == ContentRating.ADULT
            viewModel.inlineSynopsis.bind("${manga.source}:${manga.id}:${manga.url}", details.description?.toString().orEmpty())
            renderSynopsis()
        }
        with(infoBinding) {
            val translation = details.getLocale(branch)
            infoBinding.textViewTranslation.textAndVisible = translation?.getDisplayLanguage(translation)
                ?.toTitleCase(translation)
            infoBinding.textViewTranslation.drawableStart = translation?.let {
                LocaleUtils.getEmojiFlag(it)
            }?.let {
                TextDrawable.compound(infoBinding.textViewTranslation, it)
            }
            infoBinding.textViewTranslationLabel.isVisible = infoBinding.textViewTranslation.isVisible
            textViewAuthor.textAndVisible = manga.getAuthorsString()
            textViewAuthorLabel.isVisible = textViewAuthor.isVisible
            metaAuthorCell.isVisible = textViewAuthor.isVisible
            manga.state?.let { state ->
                textViewState.textAndVisible = resources.getString(state.titleResId)
                textViewStateLabel.isVisible = textViewState.isVisible
                metaStateCell.isVisible = textViewState.isVisible
            } ?: run {
                textViewState.isVisible = false
                textViewStateLabel.isVisible = false
                metaStateCell.isVisible = false
            }
            metaAuthorStateRow.isVisible = metaAuthorCell.isVisible || metaStateCell.isVisible
            if (manga.hasRating) {
                ratingBarRating.rating = manga.rating * ratingBarRating.numStars
                ratingBarRating.isVisible = true
                textViewRatingLabel.isVisible = true
                metaRatingCell.isVisible = true
            } else {
                ratingBarRating.isVisible = false
                textViewRatingLabel.isVisible = false
                metaRatingCell.isVisible = false
            }
            metaRatingLocalRow.isVisible = metaRatingCell.isVisible || metaLocalCell.isVisible

            if (manga.source == LocalMangaSource || manga.source == UnknownMangaSource) {
                textViewSource.isVisible = false
                textViewSourceLabel.isVisible = false
            } else {
                textViewSource.textAndVisible = manga.source.getTitle(this@DetailsActivity)
                textViewSource.setTooltipCompat(manga.source.getSummary(this@DetailsActivity))
                textViewSourceLabel.isVisible = textViewSource.isVisible == true
            }
            val faviconPlaceholderFactory = FaviconDrawable.Factory(R.style.FaviconDrawable_Chip)
            ImageRequest.Builder(applicationContext)
                .data(manga.source.faviconUri())
                .lifecycle(this@DetailsActivity)
                .crossfade(false)
                .precision(Precision.EXACT)
                .size(resources.getDimensionPixelSize(materialR.dimen.m3_chip_icon_size))
                .target(TextViewTarget(textViewSource, Gravity.START))
                .placeholder(faviconPlaceholderFactory)
                .error(faviconPlaceholderFactory)
                .fallback(faviconPlaceholderFactory)
                .mangaSourceExtra(manga.source)
                .transformations(RoundedCornersTransformation(resources.getDimension(R.dimen.chip_icon_corner)))
                .allowRgb565(true)
                .enqueueWith(coil)
        }
        title = manga.title
        invalidateOptionsMenu()
        bindCommunity(manga)
    }

    private fun bindCommunity(manga: Manga) {
        if (!community.isEnabled) {
            viewBinding.textViewCommunityTitle?.isVisible = false
            viewBinding.textViewCommunitySummary?.isVisible = false
            viewBinding.buttonCommunity?.isVisible = false
            return
        }
        viewBinding.textViewCommunityTitle?.isVisible = true
        viewBinding.textViewCommunitySummary?.isVisible = true
        viewBinding.buttonCommunity?.isVisible = true
        val key = "${manga.source.name}\u0000${manga.url.ifBlank { manga.publicUrl }}"
        val cachedSummary = community.cachedSummary(manga)
        cachedSummary?.let { cached -> showCommunitySummary(cached.rating, cached.comments) }
            ?: run { viewBinding.textViewCommunitySummary?.text = getString(R.string.loading_) }
        if (communitySummaryKey == key && (communitySummaryJob?.isActive == true || communityRetryJob?.isActive == true || community.isSummaryCachedFresh(manga))) return
        communitySummaryJob?.cancel()
        if (communitySummaryKey != key) {
            communityRetryJob?.cancel()
            communityRetriedKey = null
        }
        communitySummaryKey = key
        communitySummaryJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    community.ensureIdentity()
                    community.getSummary(manga)
                }
                if (communitySummaryKey == key && !isFinishing) showCommunitySummary(result.rating, result.comments)
            } catch (error: Throwable) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (communitySummaryKey == key && !isFinishing) {
                    val waitSeconds = when (error) {
                        is org.koitharu.kotatsu.community.data.CommunityApiException.RateLimited -> error.retryAfterSeconds
                        is org.koitharu.kotatsu.community.data.CommunityApiException.Overloaded -> error.retryAfterSeconds
                        else -> null
                    }
                    val cached = community.cachedSummary(manga)
                    viewBinding.textViewCommunitySummary?.text = if (cached != null) {
                        showCommunitySummary(cached.rating, cached.comments)
                        "${viewBinding.textViewCommunitySummary?.text}\n${getString(R.string.community_refresh_failed)}"
                    } else if (waitSeconds != null) {
                        getString(R.string.community_retry_in, waitSeconds)
                    } else getString(R.string.community_load_failed, error.getDisplayMessage(resources))
                    if (waitSeconds != null && waitSeconds in 1..60 && communityRetriedKey != key) {
                        communityRetriedKey = key
                        communityRetryJob = lifecycleScope.launch {
                            kotlinx.coroutines.delay(waitSeconds * 1000L)
                            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) ||
                                communitySummaryKey != key || isFinishing
                            ) return@launch
                            try {
                                val refreshed = withContext(Dispatchers.IO) {
                                    community.ensureIdentity()
                                    community.getSummary(manga)
                                }
                                if (communitySummaryKey == key) showCommunitySummary(refreshed.rating, refreshed.comments)
                            } catch (retryError: kotlinx.coroutines.CancellationException) {
                                throw retryError
                            } catch (retryError: Throwable) {
                                if (communitySummaryKey == key) {
                                    val retained = community.cachedSummary(manga)
                                    if (retained != null) {
                                        showCommunitySummary(retained.rating, retained.comments)
                                        viewBinding.textViewCommunitySummary?.append("\n${getString(R.string.community_refresh_failed)}")
                                    } else {
                                        viewBinding.textViewCommunitySummary?.text = getString(R.string.community_load_failed, retryError.getDisplayMessage(resources))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showCommunitySummary(rating: org.koitharu.kotatsu.community.data.CommunityRating, comments: Int) {
        viewBinding.textViewCommunitySummary?.text = if (rating.count > 0) {
            getString(R.string.community_rating) + ": %.1f/5 · ".format(rating.average) + getString(R.string.community_comments_count, comments)
        } else getString(R.string.community_comments_count, comments)
    }

    private fun onMangaRemoved(manga: Manga) {
        Toast.makeText(
            this,
            getString(R.string._s_deleted_from_local_storage, manga.title),
            Toast.LENGTH_SHORT,
        ).show()
        finishAfterTransition()
    }

    private fun onHistoryChanged(info: HistoryInfo, isLoading: Boolean) = with(infoBinding) {
        textViewChapters.text = when {
            isLoading -> getString(R.string.loading_)
            info.currentChapter >= 0 -> getString(
                R.string.chapter_d_of_d,
                info.currentChapter + 1,
                info.totalChapters,
            ).withEstimatedTime(info.estimatedTime)

            info.totalChapters == 0 -> getString(R.string.no_chapters)
            info.totalChapters == -1 -> getString(R.string.error_occurred)
            else -> resources.getQuantityStringSafe(R.plurals.chapters, info.totalChapters, info.totalChapters)
                .withEstimatedTime(info.estimatedTime)
        }
        textViewProgress.textAndVisible = if (info.percent <= 0f) {
            null
        } else {
            val displayPercent = if (ReadingProgress.isCompleted(info.percent)) 100 else (info.percent * 100f).toInt()
            getString(R.string.percent_string_pattern, displayPercent.toString())
        }
        progress.setProgressCompat(
            (progress.max * info.percent.coerceIn(0f, 1f)).roundToInt(),
            true,
        )
        textViewProgressLabel.isVisible = info.history != null
        progress.isVisible = info.history != null
        metaProgressRow.isVisible = info.history != null
    }

    private fun onTagsChanged(tags: Collection<ChipsView.ChipModel>) {
        viewBinding.chipsTags.isVisible = tags.isNotEmpty()
        viewBinding.chipsTags.setChips(tags)
    }

    private fun loadCover(imageUrl: String?) {
        viewBinding.imageViewCover.setImageAsync(imageUrl, viewModel.getMangaOrNull())
    }

    private fun loadBackdrop(imageUrl: String?) {
        val isVisible = !imageUrl.isNullOrBlank()
        viewBinding.backdrop.isVisible = isVisible
        viewBinding.backdropScrim.isVisible = isVisible
        viewBinding.backdropClickArea.isVisible = isVisible
        viewBinding.backdrop.setImageAsync(imageUrl, viewModel.getMangaOrNull())
    }

    /**
     * Pin the backdrop image to a tiny canonical size and apply the selected blur on top. Forcing the
     * input to a known small bitmap means a constant `RenderEffect` radius produces a constant
     * on-screen blur across every source, no matter what resolution it serves cover art at — and
     * sidesteps the race where a callback-driven radius update can miss the first frame.
     *
     * A bottom-anchored gradient scrim then fades the backdrop into the info-card surface colour
     * so the header reads as one continuous block instead of two stacked panels. The scrim is
     * stronger than the previous version (and extends further up) so the title/subtitles still
     * read against bright covers. The backdrop+scrim also parallax-scroll at half the content
     * speed for an effect closer to Kototoro's animated panorama header.
     */
    private fun setupBackdropChrome() {
        val backdrop = viewBinding.backdrop
        // The small backdrop also supplies the chapter palette on hardware-accelerated devices.
        backdrop.needsReadablePixels = true
        backdrop.exactImageSize = CoilSize(BACKDROP_CANONICAL_WIDTH_PX, BACKDROP_CANONICAL_HEIGHT_PX)
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        updateBackdropBrightness()
        val radius = prefs.getInt("details_blur", 16).coerceIn(0, 40).toFloat()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && radius > 0) {
            backdrop.setRenderEffect(
                RenderEffect.createBlurEffect(
                    radius,
                    radius,
                    Shader.TileMode.CLAMP,
                ),
            )
        }
        val surface = MaterialColors.getColor(
            viewBinding.backdropScrim,
            com.google.android.material.R.attr.colorSurface,
        )
        viewBinding.backdropScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                // Theme-adaptive surface wash across the whole content area.
                // Top is a noticeable wash (was 0x80, now 0xA8) so title text
                // stays readable on bright/busy covers; the wash darkens
                // through the middle and lands on full surface at the card
                // boundary so the join into the info card is seamless.
                ColorUtils.setAlphaComponent(surface, 0xA8),
                ColorUtils.setAlphaComponent(surface, 0xA8),
                ColorUtils.setAlphaComponent(surface, 0xC8),
                ColorUtils.setAlphaComponent(surface, 0xE8),
                surface,
            ),
        )
        backdropScroll = DetailsBackdropScroll(backdrop, viewBinding.backdropScrim, detailsContent,
            inlineChapters?.recyclerView)
        inlineChapters?.recyclerView ?: viewBinding.scrollView.setOnScrollChangeListener(
            View.OnScrollChangeListener { _, _, y, _, _ -> backdropScroll?.update(y) },
        )
        val chapterPanel = viewBinding.containerBottomSheet ?: viewBinding.containerSide?.parent as? View
        chapterBackground = ChapterBackground(backdrop, this, chapterPanel) { viewModel.getMangaOrNull() }
        inlineChapters?.recyclerView?.let { attachChapterBackground(it, firstItem = 1) }
    }

    private fun showTextDialog(text: String) {
        val dialog = buildAlertDialog(this) {
            setMessage(text)
            setNegativeButton(R.string.close, null)
            setPositiveButton(androidx.preference.R.string.copy) { _, _ ->
                copyToClipboard(getString(R.string.content_type_manga), text)
            }
        }
        dialog.show()
        // Allow selecting part of the text so a partial copy is possible.
        dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }

    private fun String.withEstimatedTime(time: ReadingTime?): String {
        if (time == null) {
            return this
        }
        val timeFormatted = time.formatShort(resources)
        return getString(R.string.chapters_time_pattern, this, timeFormatted)
    }

    private fun Manga.getAuthorsString(): SpannedString? {
        if (authors.isEmpty()) {
            return null
        }
        return buildSpannedString {
            authors.forEach { a ->
                if (a.isNotEmpty()) {
                    if (isNotEmpty()) {
                        append(", ")
                    }
                    inSpans(AuthorSpan(this@DetailsActivity)) {
                        append(a)
                    }
                }
            }
        }.nullIfEmpty()
    }

    private class PrefetchObserver(
        private val context: Context,
        private val manga: () -> Manga?,
    ) : FlowCollector<List<ChapterListItem>?> {

        private var isCalled = false

        override suspend fun emit(value: List<ChapterListItem>?) {
            if (value.isNullOrEmpty()) {
                return
            }
            if (!isCalled) {
                val title = manga() ?: return
                isCalled = true
                val item = value.find { it.isCurrent } ?: value.first()
                MangaPrefetchService.prefetchPages(context, title, item.chapter)
            }
        }
    }

    companion object {

        private const val FAV_LABEL_LIMIT = 16

        /** Canonical pixel size we sample backdrop covers down to so blur stays consistent. */
        private const val BACKDROP_CANONICAL_WIDTH_PX = 256
        private const val BACKDROP_CANONICAL_HEIGHT_PX = 144
        /** RenderEffect radius in source pixels — large relative to the 256-px input. */
        /** Backdrop scrolls at this fraction of the content speed (0 = no parallax, 1 = locked to content). */
        private const val BACKDROP_PARALLAX_FACTOR = 0.5f
    }
}
