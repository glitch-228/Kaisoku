package org.koitharu.kotatsu.reader.ui

import org.koitharu.kotatsu.core.util.ext.getThemeDimensionPixelSize
import android.widget.Toast
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy

import android.app.assist.AssistContent
import android.content.DialogInterface
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.PowerManager
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.viewModels
import androidx.annotation.MainThread
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.transition.Fade
import androidx.transition.Slide
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.exceptions.resolve.DialogErrorObserver
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ReaderMode
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.ui.BaseFullscreenActivity
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.dialog.setCheckbox
import org.koitharu.kotatsu.core.ui.util.MenuInvalidator
import org.koitharu.kotatsu.core.ui.widgets.ZoomControl
import org.koitharu.kotatsu.core.util.IdlingDetector
import org.koitharu.kotatsu.core.util.ext.copyToClipboard
import org.koitharu.kotatsu.core.util.ext.getCopyableErrorDetails
import org.koitharu.kotatsu.core.util.ext.getParcelableExtraCompat
import org.koitharu.kotatsu.core.util.ext.getThemeDimensionPixelOffset
import org.koitharu.kotatsu.core.util.ext.hasGlobalPoint
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.postDelayed
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.core.util.ext.zipWithPrevious
import org.koitharu.kotatsu.databinding.ActivityReaderBinding
import org.koitharu.kotatsu.details.ui.pager.pages.PagesSavedObserver
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.reader.data.TapGridSettings
import org.koitharu.kotatsu.reader.domain.SourceHealthMonitor
import org.koitharu.kotatsu.reader.domain.TapGridArea
import org.koitharu.kotatsu.reader.domain.UpscaleEffect
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.reader.ui.config.ReaderConfigSheet
import org.koitharu.kotatsu.reader.ui.novel.NovelReaderActivity
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage
import org.koitharu.kotatsu.reader.ui.pager.ReaderUiState
import org.koitharu.kotatsu.reader.ui.tapgrid.TapGridDispatcher
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR
import com.google.android.material.color.MaterialColors

@AndroidEntryPoint
class ReaderActivity :
    BaseFullscreenActivity<ActivityReaderBinding>(),
    TapGridDispatcher.OnGridTouchListener,
    ReaderConfigSheet.Callback,
    ReaderControlDelegate.OnInteractionListener,
    ReaderNavigationCallback,
    IdlingDetector.Callback,
    ZoomControl.ZoomControlListener,
    View.OnClickListener,
    ScrollTimerControlView.OnVisibilityChangeListener {

    @Inject
    lateinit var sourcePromptStore: org.koitharu.kotatsu.reader.data.SourceSwitchPromptStore

    @Inject
    lateinit var trackerMatching: org.koitharu.kotatsu.scrobbling.common.data.TrackerMatchingCoordinator

    @Inject
    lateinit var settings: AppSettings

    @Inject
    lateinit var mangaRepositoryFactory: MangaRepository.Factory

    @Inject
    lateinit var tapGridSettings: TapGridSettings

    @Inject
    lateinit var pageSaveHelperFactory: PageSaveHelper.Factory

    @Inject
    lateinit var scrollTimerFactory: ScrollTimer.Factory

    @Inject
    lateinit var screenOrientationHelper: ScreenOrientationHelper

    private val idlingDetector = IdlingDetector(TimeUnit.SECONDS.toMillis(10), this)

    private val viewModel: ReaderViewModel by viewModels()

    fun showTranslatedText(pageId: Long, number: Int) = viewModel.showTranslatedText(pageId, number)

    override val readerMode: ReaderMode?
        get() = readerManager.currentMode

    private lateinit var scrollTimer: ScrollTimer
    private lateinit var pageSaveHelper: PageSaveHelper
    private lateinit var touchHelper: TapGridDispatcher
    private var bubbleZoom: org.koitharu.kotatsu.reader.ui.pager.SpeechBubbleZoom? = null
    private var bubbleJob: kotlinx.coroutines.Job? = null
    private var guide: org.koitharu.kotatsu.reader.ui.pager.SpeechBubbleZoom.Guide? = null
    internal var adaptiveRate: ReaderRefreshRateController? = null
        private set
    private val readerPrefs by lazy { androidx.preference.PreferenceManager.getDefaultSharedPreferences(this) }
    private fun bubbleSize() = readerPrefs.getString("bubble_zoom_size", "0")?.toIntOrNull() ?: 0
    private var guideTouch = false
    private var bubbleNativeCancelled = false
    private lateinit var controlDelegate: ReaderControlDelegate
    private var gestureInsets: Insets = Insets.NONE
    private lateinit var readerManager: ReaderManager
    private lateinit var chapterBrowser: ReaderChapterBrowser
    private val hideUiRunnable = Runnable { setUiIsVisible(false) }
    private val hideEInkFlashRunnable = Runnable { einkFlashView.isVisible = false }
    private lateinit var einkFlashView: View
    private var eInkFlashCounter = 0

    // Tracks whether the foldable device is in an unfolded state (half-opened or flat)
    private var isFoldUnfolded: Boolean = false

    // Cached navigation-bar bottom inset so applyBottomBarLayout can position the floating bar
    // correctly between calls without re-querying WindowInsetsCompat.
    private var systemBarsBottomInset: Int = 0

    // Cached system-bar insets so applyBottomBarLayout can keep the non-floating bar's side margins
    // matching the system gutters.
    private var lastSystemBarsInsets: Insets = Insets.NONE

    private val readerBarsPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            AppSettings.KEY_READER_TOP_BAR_OPACITY,
            AppSettings.KEY_READER_BOTTOM_BAR_OPACITY,
            AppSettings.KEY_READER_FLOAT_BAR -> applyReaderBarsAppearance()
        }
    }

    private val powerSaveReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val powerSave = getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
            UpscaleEffect.refreshPowerSaveState(powerSave)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        org.koitharu.kotatsu.core.archive.ArchiveSessionLifecycle.enforceBeforeDisplay()
        super.onCreate(savedInstanceState)
        screenOrientationHelper.applySettings(savedInstanceState)
        ContextCompat.registerReceiver(
            this,
            powerSaveReceiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        setContentView(ActivityReaderBinding.inflate(layoutInflater))
        readerManager = ReaderManager(supportFragmentManager, viewBinding.container, settings)
        val archiveListener = org.koitharu.kotatsu.core.archive.ArchiveAccess.get(this).sessions.addLockListener { paths ->
            val file = org.koitharu.kotatsu.core.archive.ArchivePrivacy.file(viewModel.getMangaOrNull())
            if (file?.canonicalPath in paths) runOnUiThread {
                // Existing lifecycle saves retain the last confirmed viewport. Removing this Activity
                // releases reader bitmaps/jobs without inventing a position or a new save-suppression flag.
                viewBinding.root.alpha = 0f
                (supportFragmentManager.findFragmentByTag(org.koitharu.kotatsu.reader.translate.OcrBottomSheet.TAG) as? androidx.fragment.app.DialogFragment)
                    ?.dismissAllowingStateLoss()
                finish()
            }
        }
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { archiveListener.close() }
        })
        supportFragmentManager.setFragmentResultListener(org.koitharu.kotatsu.core.archive.ArchiveUnlockDialog.RESULT_UNLOCKED, this) { _, _ -> viewModel.reload() }
        chapterBrowser = ReaderChapterBrowser(this, viewBinding.root, mangaRepositoryFactory, ::chapterBrowserTarget)
        ReaderChapterHaptics(viewBinding.root, lifecycle, { settings.isReaderChapterHapticsEnabled }) {
            val chapter = confirmedVisibleChapter() ?: return@ReaderChapterHaptics null
            val mangaId = viewModel.mangaDetails.value?.id ?: return@ReaderChapterHaptics null
            PresentedChapter(mangaId, chapter.id)
        }
        einkFlashView = createEInkFlashView()
        setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
        touchHelper = TapGridDispatcher(viewBinding.root, this)
        scrollTimer = scrollTimerFactory.create(resources, this, this)
        pageSaveHelper = pageSaveHelperFactory.create(this)
        controlDelegate = ReaderControlDelegate(resources, settings, tapGridSettings, this)
        viewBinding.zoomControl.listener = this
        viewBinding.actionsView.listener = this
        viewBinding.actionsView.setExpandListener { setControlsFolded(false) }
        viewBinding.buttonTimer?.setOnClickListener(this)
        idlingDetector.bindToLifecycle(this)
        if (savedInstanceState?.getBoolean("controlsFolded") == true) setControlsFolded(true)
        applyReaderBarsAppearance()
        settings.subscribe(readerBarsPrefListener)
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                kotlinx.coroutines.flow.combine(viewModel.mangaDetails, viewModel.isIncognitoMode) { details, incognito ->
                    details?.toManga() to (incognito != false)
                }.distinctUntilChangedBy { it.first?.id to it.second }.collectLatest { (manga, incognito) ->
                    if (manga != null && !incognito) kotlinx.coroutines.withContext(Dispatchers.IO) {
                        trackerMatching.match(manga, incognito)
                    }
                }
            }
        }
        trackerMatching.suggestions.observe(this) { suggestion ->
            if (suggestion != null && viewModel.getMangaOrNull()?.id == suggestion.manga.id &&
                viewModel.isIncognitoMode.value == false && trackerMatching.claimNotice(suggestion)) {
                com.google.android.material.snackbar.Snackbar.make(viewBinding.container,
                    R.string.tracker_match_review, com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                    .setAction(R.string.tracker_match_review_action) {
                        if (trackerMatching.isCurrent(suggestion)) router.showScrobblingSelectorSheet(suggestion.manga,
                            org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService.ANILIST, suggestion.targetId)
                    }.show()
            }
        }
        viewModel.isBookmarkAdded.observe(this) { viewBinding.actionsView.isBookmarkAdded = it }
        scrollTimer.isActive.observe(this) {
            updateScrollTimerButton()
            viewBinding.actionsView.setTimerActive(it)
        }
        scrollTimer.isBoosting.observe(this) { boosting ->
            viewBinding.boostIndicator.let { indicator ->
                if (boosting) {
                    indicator.text = getString(R.string.speed_value, scrollTimer.boostMultiplierValue)
                }
                indicator.isVisible = boosting
            }
        }
        viewBinding.timerControl.onVisibilityChangeListener = this
        viewBinding.timerControl.attach(scrollTimer, this)
        if (settings.rememberScrollControl) viewBinding.timerControl.show()
        if (resources.getBoolean(R.bool.is_tablet)) {
            viewBinding.timerControl.updateLayoutParams<CoordinatorLayout.LayoutParams> {
                topMargin = marginEnd + getThemeDimensionPixelOffset(appcompatR.attr.actionBarSize)
            }
        }

        val loadingErrorObserver = DialogErrorObserver(
                host = viewBinding.container,
                fragment = null,
                resolver = exceptionResolver,
                onResolved = { isResolved ->
                    if (isResolved) {
                        viewModel.reload()
                    } else if (viewModel.content.value.pages.isEmpty()) {
                        dispatchNavigateUp()
                    }
                },
            )
        viewModel.onLoadingError.observeEvent(this) { error ->
            if (!showArchiveUnlock(error)) loadingErrorObserver.emit(error)
        }
        val readerErrorObserver = SnackbarErrorObserver(
                host = viewBinding.container,
                fragment = null,
                resolver = exceptionResolver,
                onResolved = null,
            )
        viewModel.onError.observeEvent(this) { error ->
            if (!showArchiveUnlock(error)) readerErrorObserver.emit(error)
        }
        viewModel.onSourceSwitchSuggestion.observeEvent(this, ::onSourceSwitchSuggestion)
        sourcePromptStore.revision.observe(this) { dismissSuppressedSourcePrompt() }
        viewModel.mangaDetails.observe(this) { dismissSuppressedSourcePrompt() }
        viewModel.sourceSwitchTarget.observe(this) { candidate ->
            val dialog = supportFragmentManager.findFragmentByTag(SourceSwitchProgressDialog.TAG)
                as? SourceSwitchProgressDialog
            if (candidate == null) {
                dialog?.dismissAllowingStateLoss()
            } else if (dialog == null && !supportFragmentManager.isStateSaved) {
                scrollTimer.stopHold()
                scrollTimer.setActive(false)
                SourceSwitchProgressDialog.newInstance(candidate.title)
                    .show(supportFragmentManager, SourceSwitchProgressDialog.TAG)
            }
        }
        viewModel.onSourceSwitched.observeEvent(this) { manga ->
            (supportFragmentManager.findFragmentByTag(SourceSwitchProgressDialog.TAG) as? SourceSwitchProgressDialog)
                ?.dismissAllowingStateLoss()
            Toast.makeText(this, getString(R.string.source_switched, manga.source.getTitle(this)), Toast.LENGTH_SHORT)
                .show()
            router.openReader(manga)
            finish()
        }
        viewModel.onShowOcrSheet.observeEvent(this) {
            org.koitharu.kotatsu.reader.translate.OcrBottomSheet.show(supportFragmentManager)
        }
        viewModel.onOpenNovelReader.observeEvent(this) { manga ->
            // The standard reader cannot render novel chapters; hand over to the novel reader.
            // This activity never loaded any content, so finishing is enough — history was not touched.
            val novelIntent = Intent(this, NovelReaderActivity::class.java)
                .putExtra(AppRouter.KEY_MANGA, ParcelableManga(manga))
                .putExtra(NovelReaderActivity.EXTRA_INCOGNITO, viewModel.isIncognitoMode.value)
            intent.getParcelableExtraCompat<ReaderState>(ReaderIntent.EXTRA_STATE)?.let { state ->
                novelIntent.putExtra(NovelReaderActivity.EXTRA_STATE, state)
            }
            startActivity(novelIntent)
            finish()
        }
        viewModel.onTranslateConfigMissing.observeEvent(this) {
            Snackbar.make(viewBinding.container, R.string.translate_setup_required, Snackbar.LENGTH_LONG).show()
        }
        viewModel.translationCoordinator.progress.observe(this) { p ->
            val bar = viewBinding.progressTranslate
            when {
                p.total <= 0 -> bar.isVisible = false
                p.done <= 0 -> {
                    // first tile in flight — spin until we have a count to show
                    if (!bar.isIndeterminate) {
                        bar.isVisible = false
                        bar.isIndeterminate = true
                    }
                    bar.isVisible = true
                }
                else -> {
                    if (bar.isIndeterminate) {
                        bar.isVisible = false
                        bar.isIndeterminate = false
                    }
                    bar.isVisible = true
                    bar.setProgressCompat(p.done * 100 / p.total, true)
                }
            }
        }
        viewModel.translationCoordinator.errors.observe(this) { error ->
            if (error is org.koitharu.kotatsu.reader.translate.TranslateException.Partial) {
                // Non-fatal: some tiles were kept and rendered; offer to retry the rest.
                Snackbar.make(
                    viewBinding.container,
                    getString(R.string.translate_partial_failure, error.failedTiles),
                    Snackbar.LENGTH_LONG,
                ).setAction(R.string.retry) { viewModel.retryTranslateCurrentPage() }.show()
                return@observe
            }
            val msg = when (error) {
                is org.koitharu.kotatsu.reader.translate.TranslateException.NoEndpoint,
                is org.koitharu.kotatsu.reader.translate.TranslateException.NoKey ->
                    getString(R.string.translate_setup_required)
                is org.koitharu.kotatsu.reader.translate.TranslateException.Http ->
                    error.message ?: "HTTP ${error.code}"
                else -> error.localizedMessage ?: getString(R.string.error_occurred)
            }
            Snackbar.make(viewBinding.container, msg, Snackbar.LENGTH_INDEFINITE)
                .setAction(R.string.copy) {
                    copyToClipboard(getString(R.string.error), error.getCopyableErrorDetails())
                    android.widget.Toast.makeText(this, R.string.error_copied, android.widget.Toast.LENGTH_SHORT).show()
                }
                .show()
        }
        viewModel.readerMode.observe(this, Lifecycle.State.STARTED, this::onInitReader)
        viewModel.onPageSaved.observeEvent(this, PagesSavedObserver(viewBinding.container))
        viewModel.onPageHidden.observeEvent(this) { hidden ->
            android.widget.Toast.makeText(
                this,
                if (hidden) R.string.hide_page_done else R.string.hide_page_failed,
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
        viewModel.uiState.zipWithPrevious().observe(this, this::onUiStateChanged)
        combine(
            viewModel.isLoading,
            viewModel.content.map { it.pages.isNotEmpty() }.distinctUntilChanged(),
            ::Pair,
        ).flowOn(Dispatchers.Default)
            .observe(this, this::onLoadingStateChanged)
        viewModel.isLoading.observe(this) { isLoading ->
            if (!isLoading) {
                slowSourceSnackbar?.dismiss()
                slowSourceSnackbar = null
            }
        }
        viewModel.isKeepScreenOnEnabled.observe(this, this::setKeepScreenOn)
        viewModel.isInfoBarTransparent.observe(this) { viewBinding.infoBar.drawBackground = !it }
        viewModel.isInfoBarEnabled.observe(this, ::onReaderBarChanged)
        viewModel.isScrollProgressVisible.observe(this) { viewBinding.infoBar.isScrollProgressVisible = it }
        viewModel.isMangaProgressVisible.observe(this) { viewBinding.infoBar.isMangaProgressVisible = it }
        viewModel.isReaderBatteryVisible.observe(this) { viewBinding.infoBar.showBattery = it }
        viewModel.isReaderClockVisible.observe(this) { viewBinding.infoBar.showClock = it }
        viewModel.isBookmarkAdded.observe(this, MenuInvalidator(this))
        viewModel.onAskNsfwIncognito.observeEvent(this) { askForIncognitoMode() }
        viewModel.onShowToast.observeEvent(this) { msgId ->
            Snackbar.make(viewBinding.container, msgId, Snackbar.LENGTH_SHORT)
                .setAnchorView(viewBinding.toolbarDocked)
                .show()
        }
        viewModel.readerSettingsProducer.observe(this) {
            viewBinding.infoBar.applyColorScheme(isBlackOnWhite = it.background.isLight(this))
        }
        viewModel.isZoomControlsEnabled.observe(this) {
            viewBinding.zoomControl.isVisible = it
        }
        addMenuProvider(ReaderMenuProvider({ chapterBrowser.isAvailable }, chapterBrowser::open,
            { viewModel.getCurrentPage()?.url?.startsWith("file+pdf:") == true },
            { viewBinding.actionsView.isFolded }, { setControlsFolded(true) }, {
                PdfToolsDialog().show(supportFragmentManager, "pdf-tools")
            }))

        observeWindowLayout()

        // Apply initial double-mode considering foldable setting
        applyDoubleModeAuto()
    }

    override fun getParentActivityIntent(): Intent? {
        val manga = viewModel.getMangaOrNull() ?: return null
        return AppRouter.detailsIntent(this, manga)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (!viewBinding.timerControl.isVisible) {
            scrollTimer.onUserInteraction()
        }
        idlingDetector.onUserInteraction()
    }

    private var chapterCard: org.koitharu.kotatsu.databinding.ReaderChapterCardBinding? = null
    private val dismissChapterCard = Runnable { chapterCard?.root?.isVisible = false }

    private fun showChapterCard(title: String, position: Int, count: Int) {
        val card = chapterCard ?: org.koitharu.kotatsu.databinding.ReaderChapterCardBinding
            .inflate(layoutInflater, viewBinding.root, true).also {
                chapterCard = it
                it.root.setOnClickListener { dismissChapterCard.run() }
            }
        card.chapterPosition.text = getString(R.string.chapter_d_of_d, position, count)
        card.chapterTitle.text = title
        card.root.contentDescription = listOf(card.chapterPosition.text, title, getString(R.string.close)).joinToString(". ")
        card.root.removeCallbacks(dismissChapterCard)
        card.root.isVisible = true
        if (isAnimationsEnabled) {
            card.root.alpha = 0f
            card.root.animate().alpha(1f).setDuration(150L).start()
        }
        card.root.postDelayed(dismissChapterCard, 2500L)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && settings.isReaderFullscreenEnabled && settings.immersiveControls &&
            currentFocus !is android.widget.EditText) {
            systemUiController.setSystemUiVisible(false)
        }
    }

    override fun onResume() {
        org.koitharu.kotatsu.core.archive.ArchiveSessionLifecycle.enforceBeforeDisplay()
        viewModel.onResume()
        super.onResume()
        if (android.os.Build.VERSION.SDK_INT >= 31 && readerPrefs.getBoolean("reader_adaptive_hz", false)) {
            adaptiveRate = ReaderRefreshRateController(this, viewBinding.root).also { lifecycle.addObserver(it) }
            scrollTimer.onVelocityChanged = { velocity -> adaptiveRate?.onAutoscrollChanged(velocity > 0f, velocity) }
        }
        updateGuide(readerMode)
        UpscaleEffect.refreshPowerSaveState(getSystemService(PowerManager::class.java)?.isPowerSaveMode == true)
    }

    override fun onPause() {
        guide?.close()
        guide = null
        scrollTimer.onVelocityChanged = null
        adaptiveRate?.let { it.onPause(this); lifecycle.removeObserver(it) }
        adaptiveRate = null
        touchHelper.cancelBubble()
        dismissBubble(false)
        touchedActionPage = null
        // Block new scroll callbacks before fragments pause. Webtoon then invalidates deferred
        // restores and BaseReaderFragment records the first (still live) visible position.
        viewModel.onBackgrounding()
        super.onPause()
        // Capture only the manager's current reader. Other retained fragments also receive onPause,
        // but their positions may belong to an outgoing mode or a preloaded chapter.
        viewModel.saveBackgroundState(readerManager.currentReader?.getCurrentStateSnapshot())
        viewModel.onPause()
    }

    override fun onDestroy() {
        chapterCard?.root?.removeCallbacks(dismissChapterCard)
        dismissBubble(false)
        sourceSwitchDialog?.dismiss()
        sourceSwitchDialog = null
        slowSourceSnackbar?.dismiss()
        activeSourceSwitchSuggestion = null
        settings.unsubscribe(readerBarsPrefListener)
        unregisterReceiver(powerSaveReceiver)
        super.onDestroy()
    }

    private fun showArchiveUnlock(error: Throwable): Boolean {
        if (error !is org.koitharu.kotatsu.core.archive.ArchiveAccessException.Locked) return false
        val file = org.koitharu.kotatsu.core.archive.ArchivePrivacy.file(viewModel.getMangaOrNull()
            ?: org.koitharu.kotatsu.core.nav.MangaIntent(intent).manga) ?: return false
        org.koitharu.kotatsu.core.archive.ArchiveUnlockDialog.show(supportFragmentManager, file)
        return true
    }

    override fun onStop() {
        viewModel.saveVisibleState(readerManager.currentReader?.getCurrentStateSnapshot())
        super.onStop()
        viewModel.onStop()
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        viewModel.getMangaOrNull()?.publicUrl?.toUriOrNull()?.let { outContent.webUri = it }
    }

    override fun isNsfwContent(): Flow<Boolean> = viewModel.isMangaNsfw

    override fun onIdle() {
        viewModel.saveVisibleState(readerManager.currentReader?.getCurrentStateSnapshot())
        viewModel.onIdle()
    }

    override fun onVisibilityChanged(v: View, visibility: Int) {
        updateScrollTimerButton()
    }

    override fun onZoomIn() {
        readerManager.currentReader?.onZoomIn()
    }

    override fun onZoomOut() {
        readerManager.currentReader?.onZoomOut()
    }

    override fun onClick(v: View) {
        when (v.id) {
            R.id.button_timer -> onScrollTimerClick(isLongClick = false)
        }
    }

    private fun onSourceSwitchSuggestion(suggestion: SourceSwitchSuggestion) {
        if (isFinishing || isDestroyed || !viewModel.isSourceSwitchPromptAllowed(suggestion, requireUnchangedPolicy = true) ||
            viewModel.sourceSwitchTarget.value != null
        ) return
        activeSourceSwitchSuggestion = suggestion
        val showDialog = {
            if (!isFinishing && !isDestroyed && viewModel.isSourceSwitchPromptAllowed(suggestion)) {
                sourceSwitchDialog?.dismiss()
                sourceSwitchDialog = SourceSwitchDialog.show(
                    context = this,
                    suggestion = suggestion,
                    onSwitch = { candidate ->
                        if (!viewModel.isSourceSwitchPromptAllowed(suggestion)) return@show
                        viewModel.saveVisibleState(readerManager.currentReader?.getCurrentStateSnapshot())
                        Toast.makeText(
                            this,
                            getString(R.string.source_switch_progress, candidate.title),
                            Toast.LENGTH_SHORT,
                        ).show()
                        viewModel.switchSource(candidate)
                    },
                    onAlternatives = {
                        if (viewModel.isSourceSwitchPromptAllowed(suggestion)) router.openAlternatives(suggestion.manga)
                    },
                    onMute = { SourceSwitchMuteDialog.show(supportFragmentManager, suggestion.manga.source.name) },
                )
            }
        }
        if (suggestion.trigger == SourceHealthMonitor.Trigger.SLOW) {
            slowSourceSnackbar = Snackbar.make(
                viewBinding.container,
                R.string.source_switch_slow,
                Snackbar.LENGTH_INDEFINITE,
            ).setAction(R.string.source_switch_action) { showDialog() }
                .also { it.show() }
        } else {
            showDialog()
        }
    }

    private fun dismissSuppressedSourcePrompt() {
        val suggestion = activeSourceSwitchSuggestion ?: return
        if (viewModel.isSourceSwitchPromptAllowed(suggestion)) return
        slowSourceSnackbar?.dismiss()
        slowSourceSnackbar = null
        sourceSwitchDialog?.dismiss()
        sourceSwitchDialog = null
        activeSourceSwitchSuggestion = null
    }
    private fun onInitReader(mode: ReaderMode?) {
        if (mode == null) {
            return
        }
        if (readerManager.currentMode != mode) {
            readerManager.replace(mode)
        }
        if (viewBinding.appbarTop.isVisible) {
            lifecycle.postDelayed(TimeUnit.SECONDS.toMillis(1), hideUiRunnable)
        }
        viewBinding.actionsView.setSliderReversed(mode == ReaderMode.REVERSED)
        viewBinding.timerControl.onReaderModeChanged(mode)
        updateGuide(mode)
    }

    private fun onLoadingStateChanged(value: Pair<Boolean, Boolean>) {
        val (isLoading, hasPages) = value
        val showLoadingLayout = isLoading && !hasPages
        if (viewBinding.layoutLoading.isVisible != showLoadingLayout) {
            val transition = Fade().addTarget(viewBinding.layoutLoading)
            TransitionManager.beginDelayedTransition(viewBinding.root, transition)
            viewBinding.layoutLoading.isVisible = showLoadingLayout
        }
        if (isLoading && hasPages) {
            viewBinding.toastView.show(R.string.loading_)
        } else {
            viewBinding.toastView.hide()
        }
        invalidateOptionsMenu()
    }

    override fun onGridTouch(area: TapGridArea): Boolean {
        return isReaderResumed() && controlDelegate.onGridTouch(area)
    }

    override fun onGridLongTouch(area: TapGridArea) {
        if (isReaderResumed()) {
            if (scrollTimer.isBoostActive()) return
            if (!controlDelegate.onGridLongTouch(area) && settings.isHoldScrollEnabled) {
                scrollTimer.startHold(settings.holdScrollDirection(area))
            }
        }
    }

    private fun zoomController() = bubbleZoom ?: org.koitharu.kotatsu.reader.ui.pager.SpeechBubbleZoom(
            viewBinding.root, viewBinding.container,
        ).also { bubbleZoom = it; onBackPressedDispatcher.addCallback(this, it) }

    private fun updateGuide(mode: ReaderMode?) {
        val chapter = viewModel.uiState.value?.chapter
        val page = viewModel.getCurrentPage()?.url
        val enabled = readerPrefs.getBoolean("guided_bubbles", false) && mode != null &&
            mode != ReaderMode.WEBTOON && chapter != null && page != null &&
            !page.startsWith("file+pdf:") && !page.startsWith("data:text/") &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        guide?.close()
        guide = if (enabled) zoomController().Guide(
            viewBinding.guidedReading, lifecycleScope, ::bubbleSize, ::switchPageBy,
            onStep = { scrollTimer.setActive(false) },
        ).apply { reset(chapter?.id, mode, viewModel.getMangaOrNull()?.tags) } else null
    }

    override fun onBubbleHold(area: TapGridArea, rawX: Float, rawY: Float): Boolean {
        if (scrollTimer.isBoostActive() || !isReaderResumed() || !settings.isSpeechBubbleZoomEnabled ||
            tapGridSettings.getTapAction(area, isLongTap = true) != null ||
            viewModel.getCurrentPage()?.url?.startsWith("file+pdf:") == true) return false
        val zoom = zoomController()
        bubbleJob?.cancel()
        bubbleJob = lifecycleScope.launch {
            try {
                zoom.show(rawX, rawY, android.os.SystemClock.uptimeMillis(), bubbleSize())
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                error.printStackTraceDebug()
                zoom.dismiss(false)
            }
        }
        return true
    }

    override fun onBubbleCancel() {
        dismissBubble()
        guide?.overview()
    }

    private fun dismissBubble(animate: Boolean = true) {
        bubbleJob?.cancel()
        bubbleJob = null
        bubbleZoom?.dismiss(animate)
    }

    private var touchedActionPage: ReaderPage? = null
    private var slowSourceSnackbar: Snackbar? = null
    private var sourceSwitchDialog: androidx.appcompat.app.AlertDialog? = null
    private var activeSourceSwitchSuggestion: SourceSwitchSuggestion? = null
    private var actionTouchX = 0f
    private var actionTouchY = 0f

    override fun onProcessTouch(rawX: Int, rawY: Int): Boolean {
        return if (
            rawX <= gestureInsets.left ||
            rawY <= gestureInsets.top ||
            rawX >= viewBinding.root.width - gestureInsets.right ||
            rawY >= viewBinding.root.height - gestureInsets.bottom ||
            viewBinding.appbarTop.hasGlobalPoint(rawX, rawY) ||
            viewBinding.toolbarDocked?.hasGlobalPoint(rawX, rawY) == true
        ) {
            false
        } else {
            val touchables = window.peekDecorView()?.touchables
            touchables?.none { it.hasGlobalPoint(rawX, rawY) } != false
        }
    }

    private fun touchesReaderControls(x: Int, y: Int) =
        viewBinding.timerControl.hasGlobalPoint(x, y) || viewBinding.appbarTop.hasGlobalPoint(x, y) ||
            (viewBinding.toolbarDocked ?: viewBinding.actionsView).hasGlobalPoint(x, y) ||
            viewBinding.buttonTimer?.hasGlobalPoint(x, y) == true

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        adaptiveRate?.onTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            guideTouch = guide != null && android.graphics.Rect().let {
                viewBinding.guidedReading.root.getGlobalVisibleRect(it) && it.contains(ev.x.toInt(), ev.y.toInt())
            }
        }
        if (guideTouch) return super.dispatchTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                bubbleNativeCancelled = false
                touchedActionPage = null
                val page = readerManager.currentReader?.findActionPageAt(ev.rawX, ev.rawY)
                if (page != null && onProcessTouch(ev.rawX.toInt(), ev.rawY.toInt())) {
                    touchedActionPage = page
                    actionTouchX = ev.rawX
                    actionTouchY = ev.rawY
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                if (kotlin.math.hypot(ev.rawX - actionTouchX, ev.rawY - actionTouchY) > slop) touchedActionPage = null
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> touchedActionPage = null
        }
        val bubbleHeld = touchHelper.dispatchTouchEvent(ev, bubbleZoom?.isEnabled == true || bubbleJob?.isActive == true)
        // Filter only the start. A drag ending over a control must still cancel the hold.
        if (ev.actionMasked != MotionEvent.ACTION_DOWN || !touchesReaderControls(ev.rawX.toInt(), ev.rawY.toInt())) {
            scrollTimer.onTouchEvent(ev)
        }
        if (bubbleHeld) {
            if (!bubbleNativeCancelled) {
                bubbleNativeCancelled = true
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return controlDelegate.onKeyDown(keyCode, event) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        return controlDelegate.onKeyUp(keyCode, event) || super.onKeyUp(keyCode, event)
    }

    override fun onChapterSelected(chapter: MangaChapter): Boolean {
        viewModel.switchChapter(chapter.id, 0)
        return true
    }

    override fun onPageSelected(page: ReaderPage): Boolean {
        lifecycleScope.launch(Dispatchers.Default) {
            val pages = viewModel.content.value.pages
            val index = pages.indexOfFirst { it.chapterId == page.chapterId && it.id == page.id }
            if (index != -1) {
                withContext(Dispatchers.Main) {
                    readerManager.currentReader?.switchPageTo(index, true)
                }
            } else {
                viewModel.switchChapter(page.chapterId, page.index)
            }
        }
        return true
    }

    override fun onReaderModeChanged(mode: ReaderMode) {
        viewModel.switchMode(mode, readerManager.currentReader?.getModeSwitchStateSnapshot())
        viewBinding.timerControl.onReaderModeChanged(mode)
        updateGuide(mode)
    }

    override fun onDoubleModeChanged(isEnabled: Boolean) {
        // Combine manual toggle with foldable auto setting
        applyDoubleModeAuto(isEnabled)
    }

    private fun applyDoubleModeAuto(manualEnabled: Boolean? = null) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        // Auto double-page on foldable when device is unfolded (half-opened or flat)
        val autoFoldable = settings.isReaderDoubleOnFoldable && isFoldUnfolded
        val manualLandscape = (manualEnabled ?: settings.isReaderDoubleOnLandscape) && isLandscape
        val autoEnabled = autoFoldable || manualLandscape
        readerManager.setDoubleReaderMode(autoEnabled) {
            viewModel.prepareReaderReplacement(readerManager.currentReader?.getCurrentStateSnapshot())
        }
    }

    private fun setKeepScreenOn(isKeep: Boolean) {
        if (isKeep) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun setUiIsVisible(isUiVisible: Boolean) {
        if (viewBinding.appbarTop.isVisible != isUiVisible) {
            if (isAnimationsEnabled) {
                val transition = TransitionSet().apply {
                    ordering = TransitionSet.ORDERING_TOGETHER
                    addTransition(Slide(Gravity.TOP).addTarget(viewBinding.appbarTop))
                    addTransition(Fade().addTarget(viewBinding.infoBar))
                }
                viewBinding.toolbarDocked?.let {
                    transition.addTransition(Slide(Gravity.BOTTOM).addTarget(it))
                }
                TransitionManager.beginDelayedTransition(viewBinding.root, transition)
            }
            val isFullscreen = settings.isReaderFullscreenEnabled
            viewBinding.appbarTop.isVisible = isUiVisible
            viewBinding.toolbarDocked?.isVisible = isUiVisible
            viewBinding.infoBar.isGone = isUiVisible || (!viewModel.isInfoBarEnabled.value)
            viewBinding.infoBar.showSystemIndicators = isFullscreen
            updateScrollTimerButton()
            systemUiController.setSystemUiVisible(!isFullscreen || (isUiVisible && !settings.immersiveControls))
            viewBinding.root.requestApplyInsets()
        }
    }

    override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
        gestureInsets = insets.getInsets(WindowInsetsCompat.Type.systemGestures())
        val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val navigationBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        lastSystemBarsInsets = systemBars
        systemBarsBottomInset = navigationBars.bottom
        viewBinding.toolbar.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            topMargin = systemBars.top
            rightMargin = systemBars.right
            leftMargin = systemBars.left
        }
        if (viewBinding.toolbarDocked != null) {
            applyBottomBarLayout()
        }
        viewBinding.infoBar.updatePadding(
            top = systemBars.top,
        )
        val bottomInset = viewBinding.toolbarDocked?.takeIf { it.isVisible }?.let { card ->
            val lp = card.layoutParams as? CoordinatorLayout.LayoutParams
            card.height + (lp?.bottomMargin ?: 0)
        } ?: systemBars.bottom
        val innerInsets = Insets.of(
            systemBars.left,
            if (viewBinding.appbarTop.isVisible) viewBinding.appbarTop.height else systemBars.top,
            systemBars.right,
            bottomInset,
        )
        return WindowInsetsCompat.Builder(insets)
            .setInsets(WindowInsetsCompat.Type.systemBars(), innerInsets)
            .build()
    }

    /**
     * Maps the user's 50–100 opacity slider to an alpha byte (0–255). 100 → 255 (opaque),
     * 50 → 128 (~50% see-through). The original linear formula from Usagi.
     */
    private fun readerBarBgAlpha(opacity: Int): Int {
        val t = opacity.coerceIn(50, 100)
        return (255 - (100 - t) * 127f / 50f).toInt().coerceIn(0, 255)
    }

    /** Re-applies the top + bottom bar background tints (and layout) per current settings. */
    private fun applyReaderBarsAppearance() {
        val barColor = MaterialColors.getColor(viewBinding.root, materialR.attr.colorSurfaceContainer)
        val topTinted = ColorUtils.setAlphaComponent(barColor, readerBarBgAlpha(settings.readerTopBarOpacity))
        viewBinding.appbarTop.setBackgroundColor(topTinted)
        viewBinding.toolbar.setBackgroundColor(Color.TRANSPARENT)
        applyBottomBarLayout()
    }

    /**
     * Positions the bottom bar (the MaterialCardView wrapper around [actionsView]) per the float-bar
     * setting and re-tints its background per the bottom-bar opacity. Floating mode adds horizontal
     * margins, lifts it off the nav-bar gutter, and shows rounded corners + elevation; docked mode
     * pins it to the bottom edge with no margins.
     */
    private fun setControlsFolded(folded: Boolean) {
        viewBinding.actionsView.isFolded = folded
        if (viewBinding.toolbarDocked == null) {
            viewBinding.actionsView.updateLayoutParams<ViewGroup.LayoutParams> {
                width = if (folded) ViewGroup.LayoutParams.WRAP_CONTENT else resources.getDimensionPixelSize(R.dimen.reader_actions_tablet_width)
            }
        }
        applyBottomBarLayout()
        invalidateOptionsMenu()
    }

    private fun applyBottomBarLayout() {
        val card = viewBinding.toolbarDocked as? com.google.android.material.card.MaterialCardView ?: return
        val floatGap = resources.getDimensionPixelSize(R.dimen.reader_toolbar_float_gap)
        val folded = viewBinding.actionsView.isFolded
        val floating = folded || settings.isReaderFloatBar
        val bgAlpha = readerBarBgAlpha(settings.readerBottomBarOpacity)
        val barColor = MaterialColors.getColor(card, materialR.attr.colorSurfaceContainer)
        card.setCardBackgroundColor(ColorUtils.setAlphaComponent(barColor, bgAlpha))
        viewBinding.actionsView.setBarBackgroundAlpha(bgAlpha)
        val lp = card.layoutParams as? CoordinatorLayout.LayoutParams ?: return
        lp.width = if (folded) getThemeDimensionPixelOffset(appcompatR.attr.actionBarSize) else ViewGroup.LayoutParams.MATCH_PARENT
        if (floating) {
            val marginH = resources.getDimensionPixelSize(R.dimen.reader_toolbar_float_margin_h)
            lp.leftMargin = marginH
            lp.rightMargin = marginH
            lp.bottomMargin = systemBarsBottomInset + floatGap
            card.radius = getThemeDimensionPixelSize(
                R.attr.interfaceReaderToolbarRadius,
                resources.getDimensionPixelSize(R.dimen.reader_toolbar_corner_radius),
            ).toFloat()
            card.elevation = if (bgAlpha >= 255) {
                resources.getDimension(R.dimen.reader_toolbar_float_elevation)
            } else {
                0f
            }
        } else {
            lp.leftMargin = 0
            lp.rightMargin = 0
            lp.bottomMargin = 0
            card.radius = 0f
            card.elevation = 0f
        }
        card.layoutParams = lp
        viewBinding.actionsView.minimumHeight = getThemeDimensionPixelOffset(appcompatR.attr.actionBarSize)
        viewBinding.actionsView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            topMargin = 0
            rightMargin = if (floating) 0 else lastSystemBarsInsets.right
            leftMargin = if (floating) 0 else lastSystemBarsInsets.left
            bottomMargin = if (floating) 0 else lastSystemBarsInsets.bottom
        }
    }

    override fun switchPageBy(delta: Int) {
        readerManager.currentReader?.switchPageBy(delta)
    }

    override fun switchChapterBy(delta: Int) {
        viewModel.switchChapterBy(delta)
    }

    fun setReadingOrderReversed(reversed: Boolean) {
        viewModel.saveVisibleState(readerManager.currentReader?.getCurrentStateSnapshot())
        viewModel.setReadingOrderReversed(reversed)
    }

    override fun openMenu() {
        viewModel.saveVisibleState(readerManager.currentReader?.getCurrentStateSnapshot())
        val currentMode = readerManager.currentMode ?: return
        val actionPage = touchedActionPage?.let(viewModel::resolveActionPage)
        touchedActionPage = null
        router.showReaderConfigSheet(currentMode, actionPage)
    }

    override fun scrollBy(delta: Int, smooth: Boolean): Boolean {
        return readerManager.currentReader?.scrollBy(delta, smooth) == true
    }

    override fun toggleUiVisibility() {
        setUiIsVisible(!viewBinding.appbarTop.isVisible)
    }

    override fun isReaderResumed(): Boolean {
        val reader = readerManager.currentReader ?: return false
        return reader.isResumed && supportFragmentManager.fragments.lastOrNull() === reader
    }

    override fun onBookmarkClick() {
        viewModel.toggleBookmark()
    }

    override fun showChaptersSheet(defaultTab: Int?) {
        if (defaultTab != null) {
            router.showChapterPagesSheet(defaultTab)
        } else {
            router.showChapterPagesSheet()
        }
    }

    override fun onSavePageClick() {
        viewModel.saveCurrentPage(pageSaveHelper)
    }

    override fun onSavePageClick(page: ReaderPage?) {
        viewModel.saveCurrentPage(pageSaveHelper, page)
    }

    override fun onHidePageClick(page: ReaderPage?) {
        viewModel.hidePage(page)
    }

    override fun onSharePageClick(page: ReaderPage?) {
        val target = viewModel.resolveActionPage(page) ?: return
        val manga = viewModel.getMangaOrNull() ?: return
        lifecycleScope.launch {
            try {
                val file = pageSaveHelper.saveToTempFile(PageSaveHelper.Task(manga, target.chapterId, target.index + 1, target.toMangaPage()))
                router.shareFile(file)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                viewModel.reportPageActionError(e)
            }
        }
    }

    override fun onScrollTimerClick(isLongClick: Boolean) {
        if (isLongClick) {
            settings.rememberScrollControl = !scrollTimer.isActive.value
            scrollTimer.setActive(!scrollTimer.isActive.value)
        } else {
            viewBinding.timerControl.showOrHide()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("controlsFolded", viewBinding.actionsView.isFolded)
        screenOrientationHelper.saveInstanceState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun toggleScreenOrientation() {
        if (screenOrientationHelper.toggleScreenOrientation()) {
            Snackbar.make(
                viewBinding.container,
                if (screenOrientationHelper.isLocked) {
                    R.string.screen_rotation_locked
                } else {
                    R.string.screen_rotation_unlocked
                },
                Snackbar.LENGTH_SHORT,
            ).setAnchorView(viewBinding.toolbarDocked)
                .show()
        }
    }

    override fun switchPageTo(index: Int) {
        val pages = viewModel.getCurrentChapterPages()
        val page = pages?.getOrNull(index) ?: return
        val chapterId = viewModel.getCurrentState()?.chapterId ?: return
        onPageSelected(ReaderPage(page, index, chapterId))
    }

    private fun onReaderBarChanged(isBarEnabled: Boolean) {
        viewBinding.infoBar.isVisible = isBarEnabled && viewBinding.appbarTop.isGone
    }

    private fun confirmedVisibleChapter(): MangaChapter? {
        val reader = readerManager.currentReader?.takeIf { it.isResumed } ?: return null
        if (reader.view?.isLayoutRequested != false) {
            return null
        }
        val state = reader.getModeSwitchStateSnapshot().stateForGeneration(viewModel.content.value.generation)
            ?: return null
        return viewModel.uiState.value?.chapter?.takeIf { it.id == state.chapterId }
    }

    private fun chapterBrowserTarget(): ChapterBrowserTarget? {
        val chapter = confirmedVisibleChapter() ?: return null
        val manga = viewModel.getMangaOrNull() ?: return null
        return ChapterBrowserTarget(manga, chapter)
    }

    private fun onUiStateChanged(pair: Pair<ReaderUiState?, ReaderUiState?>) {
        val (previous: ReaderUiState?, uiState: ReaderUiState?) = pair
        title = uiState?.mangaName ?: getString(R.string.loading_)
        if (previous?.chapter?.id != uiState?.chapter?.id || previous?.currentPage != uiState?.currentPage) {
            dismissBubble(false)
            if (previous?.chapter?.id != uiState?.chapter?.id || guide == null) updateGuide(readerMode)
        }
        viewBinding.infoBar.update(uiState)
        if (uiState == null) {
            supportActionBar?.subtitle = null
            viewBinding.actionsView.setSliderValue(0, 1)
            viewBinding.actionsView.isSliderEnabled = false
            return
        }
        val chapterTitle = uiState.getChapterTitle(resources)
        supportActionBar?.subtitle = when {
            uiState.incognito -> getString(R.string.incognito_mode)
            else -> chapterTitle
        }
        if (
            (settings.isReaderChapterToastEnabled || settings.chapterCards) &&
            uiState.chapter.id != previous?.chapter?.id &&
            chapterTitle.isNotEmpty()
        ) {
            if (settings.chapterCards && previous != null) {
                showChapterCard(chapterTitle, uiState.chapterNumber, uiState.chaptersTotal)
            } else if (settings.isReaderChapterToastEnabled) {
                viewBinding.toastView.showTemporary(chapterTitle, TOAST_DURATION)
            }
        }
        flashOnPageChanged(previous, uiState)
        if (uiState.isSliderAvailable()) {
            viewBinding.actionsView.setSliderValue(
                value = uiState.currentPage,
                max = uiState.totalPages - 1,
            )
        } else {
            viewBinding.actionsView.setSliderValue(0, 1)
        }
        viewBinding.actionsView.isSliderEnabled = uiState.isSliderAvailable()
        viewBinding.actionsView.isNextEnabled = uiState.hasNextChapter()
        viewBinding.actionsView.isPrevEnabled = uiState.hasPreviousChapter()
    }

    private fun createEInkFlashView(): View {
        return View(this).apply {
            isVisible = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            viewBinding.root.addView(
                this,
                CoordinatorLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
    }

    @MainThread
    private fun flashOnPageChanged(previous: ReaderUiState?, uiState: ReaderUiState) {
        if (previous == null) return
        if (previous.chapter.id == uiState.chapter.id && previous.currentPage == uiState.currentPage) return
        if (!settings.isEInkFlashEnabled) {
            eInkFlashCounter = 0
            return
        }
        eInkFlashCounter++
        if (eInkFlashCounter % settings.eInkFlashEvery == 0) {
            showEInkFlash()
        }
    }

    private fun showEInkFlash() {
        einkFlashView.removeCallbacks(hideEInkFlashRunnable)
        einkFlashView.animate().cancel()
        einkFlashView.setBackgroundColor(settings.eInkFlashColor.colorInt)
        einkFlashView.bringToFront()
        einkFlashView.isVisible = true
        einkFlashView.postDelayed(hideEInkFlashRunnable, settings.eInkFlashDuration.toLong())
    }

    private fun updateScrollTimerButton() {
        val button = viewBinding.buttonTimer ?: return
        val isButtonVisible = scrollTimer.isActive.value
            && settings.isReaderAutoscrollFabVisible
            && !viewBinding.appbarTop.isVisible
            && !viewBinding.timerControl.isVisible
        if (button.isVisible != isButtonVisible) {
            val transition = Fade().addTarget(button)
            TransitionManager.beginDelayedTransition(viewBinding.root, transition)
            button.isVisible = isButtonVisible
        }
    }

    // Observe foldable window layout to auto-enable double-page if configured
    private fun observeWindowLayout() {
        WindowInfoTracker.getOrCreate(this)
            .windowLayoutInfo(this)
            .onEach { info ->
                val fold = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                val unfolded = when (fold?.state) {
                    FoldingFeature.State.HALF_OPENED, FoldingFeature.State.FLAT -> true
                    else -> false
                }
                if (unfolded != isFoldUnfolded) {
                    isFoldUnfolded = unfolded
                    applyDoubleModeAuto()
                }
            }
            .launchIn(lifecycleScope)
    }

    private fun askForIncognitoMode() {
        buildAlertDialog(this, isCentered = true) {
            var dontAskAgain = false
            val listener = DialogInterface.OnClickListener { _, which ->
                if (which == DialogInterface.BUTTON_NEUTRAL) {
                    finishAfterTransition()
                } else {
                    viewModel.setIncognitoMode(which == DialogInterface.BUTTON_POSITIVE, dontAskAgain)
                }
            }
            setCheckbox(R.string.dont_ask_again, dontAskAgain) { _, isChecked ->
                dontAskAgain = isChecked
            }
            setIcon(R.drawable.ic_incognito)
            setTitle(R.string.incognito_mode)
            setMessage(R.string.incognito_mode_hint_nsfw)
            setPositiveButton(R.string.incognito, listener)
            setNegativeButton(R.string.disable, listener)
            setNeutralButton(android.R.string.cancel, listener)
            setOnCancelListener { finishAfterTransition() }
            setCancelable(true)
        }.show()
    }

    companion object {

        private const val TOAST_DURATION = 2000L
    }
}
