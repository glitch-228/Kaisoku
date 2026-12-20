package org.koitharu.kotatsu.main.ui

import org.koitharu.kotatsu.core.prefs.observeAsFlow

import android.Manifest
import android.app.BackgroundServiceStartNotAllowedException
import android.app.ServiceStartNotAllowedException
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import androidx.activity.viewModels
import androidx.appcompat.view.ActionMode
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.recyclerview.widget.ItemTouchHelper
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_NO_SCROLL
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
import com.google.android.material.color.MaterialColors
import com.google.android.material.search.SearchView
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.ui.periodical.PeriodicalBackupService
import org.koitharu.kotatsu.browser.AdListUpdateService
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.os.VoiceInputContract
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.util.FadingAppbarMediator
import org.koitharu.kotatsu.core.ui.util.MenuInvalidator
import org.koitharu.kotatsu.core.ui.widgets.SlidingBottomNavigationView
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.KeepAndroidOpenCampaign
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.databinding.ActivityMainBinding
import org.koitharu.kotatsu.details.service.MangaPrefetchService
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.history.ui.HistoryListFragment
import org.koitharu.kotatsu.local.ui.LocalIndexUpdateService
import org.koitharu.kotatsu.local.ui.LocalStorageCleanupWorker
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import org.koitharu.kotatsu.main.ui.owners.BottomNavOwner
import org.koitharu.kotatsu.main.ui.owners.ListCheckpointOwner
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.remotelist.ui.MangaSearchMenuProvider
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionItemCallback
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionListenerImpl
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionMenuProvider
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionViewModel
import org.koitharu.kotatsu.search.ui.suggestion.adapter.SearchSuggestionAdapter
import javax.inject.Inject
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

@AndroidEntryPoint
class MainActivity : BaseActivity<ActivityMainBinding>(), AppBarOwner, BottomNavOwner,
    ListCheckpointOwner,
    View.OnClickListener,
    SearchSuggestionItemCallback.SuggestionItemListener,
    MainNavigationDelegate.OnFragmentChangedListener,
    View.OnLayoutChangeListener,
    SearchView.TransitionListener {

    @Inject
    lateinit var settings: AppSettings

    private var barBlur: BarBlur? = null
    private var sourceUpdateSnackbar: com.google.android.material.snackbar.Snackbar? = null
    private var barBlurStatusZone = 0f


    private val viewModel by viewModels<MainViewModel>()
    private val searchSuggestionViewModel by viewModels<SearchSuggestionViewModel>()
    private val voiceInputLauncher = registerForActivityResult(VoiceInputContract()) { result ->
        if (result != null) {
            viewBinding.searchView.setText(result)
        }
    }
    private lateinit var navigationDelegate: MainNavigationDelegate
    private lateinit var fadingAppbarMediator: FadingAppbarMediator

    override val appBar: AppBarLayout
        get() = viewBinding.appbar

    override val bottomNav: SlidingBottomNavigationView?
        get() = viewBinding.bottomNav

    override var floatingNavInset: Int = 0
        private set

    override val listCheckpointButton: View?
        get() = viewBinding.buttonCheckpoint.root

    private var lastBottomInset = 0

    private val trackerSearchTarget = kotlinx.coroutines.flow.MutableStateFlow<org.koitharu.kotatsu.search.unified.TrackerSearchTarget?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        org.koitharu.kotatsu.core.ui.util.LaunchMarkMotion.install(this)
        setContentView(ActivityMainBinding.inflate(layoutInflater))
        setSupportActionBar(viewBinding.searchBar)

        viewBinding.fab?.setOnClickListener(this)
        viewBinding.navRail?.headerView?.findViewById<View>(R.id.railFab)?.setOnClickListener(this)
        fadingAppbarMediator =
            FadingAppbarMediator(viewBinding.appbar, viewBinding.layoutSearch ?: viewBinding.searchBar)

        navigationDelegate = MainNavigationDelegate(
            navBar = checkNotNull(bottomNav ?: viewBinding.navRail),
            fragmentManager = supportFragmentManager,
            settings = settings,
        )
        navigationDelegate.addOnFragmentChangedListener(this)
        navigationDelegate.onCreate(this, savedInstanceState)
        viewBinding.textViewTitle?.let { tv ->
            navigationDelegate.observeTitle().observe(this) { tv.text = it }
        }

        addMenuProvider(MainMenuProvider(this, settings, router, viewModel))

        val exitCallback = ExitCallback(this, viewBinding.container)
        onBackPressedDispatcher.addCallback(exitCallback)
        onBackPressedDispatcher.addCallback(navigationDelegate)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !resources.getBoolean(R.bool.is_predictive_back_enabled)) {
            val legacySearchCallback = SearchViewLegacyBackCallback(viewBinding.searchView)
            viewBinding.searchView.addTransitionListener(legacySearchCallback)
            onBackPressedDispatcher.addCallback(legacySearchCallback)
        }

        if (savedInstanceState == null) {
            onFirstStart()
        }

        viewModel.onOpenReader.observeEvent(this, this::onOpenReader)
        viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.container, null))
        viewModel.isLoading.observe(this, this::onLoadingStateChanged)
        viewModel.isResumeEnabled.observe(this, this::onResumeEnabledChanged)
        viewModel.feedCounter.observe(this, ::onFeedCounterChanged)
        viewModel.appUpdate.observe(this, MenuInvalidator(this))
        viewModel.sourceUpdateRestart.observe(this) { required ->
            invalidateOptionsMenu()
            sourceUpdateSnackbar?.dismiss()
            sourceUpdateSnackbar = if (required) {
                com.google.android.material.snackbar.Snackbar.make(viewBinding.container,
                    R.string.native_parsers_restart_button, com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                    .setAction(R.string.restart) {
                        org.koitharu.kotatsu.core.parser.updates.SourceUpdateRestartActivity.restart(this)
                    }.also { it.show() }
            } else null
        }
        viewModel.onFirstStart.observeEvent(this) { router.showWelcomeSheet() }
        viewModel.isBottomNavPinned.observe(this, ::setNavbarPinned)
        viewModel.bottomNavStyle.observe(this, ::setNavbarStyle)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            settings.observeAsFlow(AppSettings.KEY_BAR_BLUR) { isBarBlurEnabled }.observe(this) {
                if (it && barBlur == null) {
                    barBlur = try { BarBlur(viewBinding.container, viewBinding.bottomNav).also { blur ->
                        blur.statusBarZone = barBlurStatusZone
                    } } catch (_: Exception) { null }
                }
                barBlur?.isEnabled = it
            }
            lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) { barBlur?.isEnabled = false; barBlur = null }
            })
        }
        searchSuggestionViewModel.isIncognitoModeEnabled.observe(this, this::onIncognitoModeChanged)
        viewBinding.bottomNav?.addOnLayoutChangeListener(this)
        applyAmoledNavbarTintIfNeeded()
        viewBinding.searchView.addTransitionListener(this)
        viewBinding.searchView.addTransitionListener(exitCallback)
        initSearch()
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        adjustSearchUI(viewBinding.searchView.isShowing)
        navigationDelegate.syncSelectedItem()
    }

    override fun onDestroy() {
        sourceUpdateSnackbar?.dismiss()
        sourceUpdateSnackbar = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        maybeShowKeepAndroidOpenNotice()
    }

    private fun maybeShowKeepAndroidOpenNotice() {
        if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved) return
        val prefs = getSharedPreferences("campaign_notice", MODE_PRIVATE)
        if (prefs.getBoolean("keep_android_open_shown", false)) return
        // Wait for the initial screen, onboarding sheet, and any permission prompt to settle.
        lifecycleScope.launch {
            delay(1_200)
            if (prefs.getBoolean("keep_android_open_shown", false)) return@launch
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || isFinishing || isDestroyed) return@launch
            if (navigationDelegate.primaryFragment !is org.koitharu.kotatsu.explore.ui.ExploreFragment) return@launch
            if (viewBinding.searchView.isShowing || supportFragmentManager.isStateSaved ||
                supportFragmentManager.fragments.any { it is DialogFragment && it.dialog?.isShowing == true }
            ) return@launch
            val url = KeepAndroidOpenCampaign.url(resources.configuration.locales[0].language)
            val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(R.string.keep_android_open_title)
                .setMessage(R.string.keep_android_open_message)
                .setPositiveButton(R.string.learn_more) { _, _ ->
                    if (!router.openExternalBrowser(url, getString(R.string.keep_android_open_title))) {
                        com.google.android.material.snackbar.Snackbar.make(viewBinding.container, R.string.operation_not_supported, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(R.string.dismiss, null)
                .create()
            dialog.setOnShowListener { prefs.edit().putBoolean("keep_android_open_shown", true).apply() }
            dialog.show()
        }
    }


    override fun onFragmentChanged(fragment: Fragment, fromUser: Boolean) {
        trackerSearchTarget.value = fragment.takeIf { it.isAdded } as? org.koitharu.kotatsu.search.unified.TrackerSearchTarget
        trackerSearchTarget.value?.let { target ->
            if (viewBinding.searchView.editText.text.toString() != target.trackerSearchQuery)
                viewBinding.searchView.setText(target.trackerSearchQuery)
        }

        adjustFabVisibility(topFragment = fragment)
        adjustAppbar(topFragment = fragment)
        if (fromUser) {
            actionModeDelegate.finishActionMode()
            viewBinding.appbar.setExpanded(true)
        }
    }

    override fun addMenuProvider(provider: MenuProvider, owner: LifecycleOwner, state: Lifecycle.State) {
        if (provider !is MangaSearchMenuProvider) { // do not duplicate search menu item
            super.addMenuProvider(provider, owner, state)
        }
    }

    override fun onClick(v: View) {
        when (v.id) {
            R.id.fab, R.id.railFab -> viewModel.openLastReader()
        }
    }

    override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
        val typeMask = WindowInsetsCompat.Type.systemBars()
        val barsInsets = insets.getInsets(typeMask)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            barBlurStatusZone = if (barsInsets.top > 0) barsInsets.top + 16f * resources.displayMetrics.density else 0f
            barBlur?.statusBarZone = barBlurStatusZone
        }
        val searchBarDefaultMargin = resources.getDimensionPixelOffset(materialR.dimen.m3_searchbar_margin_horizontal)
        viewBinding.searchBar.updateLayoutParams<MarginLayoutParams> {
            marginEnd = searchBarDefaultMargin + barsInsets.end(v)
            marginStart = if (viewBinding.navRail != null) {
                searchBarDefaultMargin
            } else {
                searchBarDefaultMargin + barsInsets.start(v)
            }
        }
        viewBinding.bottomNav?.let { bottomNav ->
            // A floating bar keeps clear of the system bars through its own margins, so the insets
            // must not also become padding inside the pill.
            if (bottomNav.isFloating) {
                val gap = resources.getDimensionPixelOffset(R.dimen.nav_floating_margin)
                bottomNav.updatePadding(left = 0, right = 0, bottom = 0)
                bottomNav.updateLayoutParams<MarginLayoutParams> {
                    leftMargin = barsInsets.left + gap
                    rightMargin = barsInsets.right + gap
                    bottomMargin = barsInsets.bottom + gap
                }
            } else {
                bottomNav.updatePadding(
                    left = barsInsets.left,
                    right = barsInsets.right,
                    bottom = barsInsets.bottom,
                )
                bottomNav.updateLayoutParams<MarginLayoutParams> {
                    leftMargin = 0
                    rightMargin = 0
                    bottomMargin = 0
                }
            }
        }
        viewBinding.navRail?.updateLayoutParams<MarginLayoutParams> {
            marginStart = barsInsets.start(v)
            topMargin = barsInsets.top
            bottomMargin = barsInsets.bottom
        }
        updateBottomNavSpace()
        updateCheckpointMargin(barsInsets.bottom)
        return insets.consume(v, typeMask, start = viewBinding.navRail != null).also {
            handleSearchSuggestionsInsets(it)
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
        if (top != oldTop || bottom != oldBottom) {
            updateBottomNavSpace()
            updateCheckpointMargin()
        }
    }

    override fun onStateChanged(
        searchView: SearchView,
        previousState: SearchView.TransitionState,
        newState: SearchView.TransitionState,
    ) {
        val wasOpened = previousState >= SearchView.TransitionState.SHOWING
        val isOpened = newState >= SearchView.TransitionState.SHOWING
        if (isOpened != wasOpened) {
            adjustSearchUI(isOpened)
        }
    }

    override fun onRemoveQuery(query: String) {
        searchSuggestionViewModel.deleteQuery(query)
    }

    override fun onSupportActionModeStarted(mode: ActionMode) {
        super.onSupportActionModeStarted(mode)
        adjustFabVisibility()
        bottomNav?.hide()
        (viewBinding.layoutSearch ?: viewBinding.searchBar).isInvisible = true
        updateBottomNavSpace()
    }

    override fun onSupportActionModeFinished(mode: ActionMode) {
        super.onSupportActionModeFinished(mode)
        adjustFabVisibility()
        bottomNav?.show()
        (viewBinding.layoutSearch ?: viewBinding.searchBar).isInvisible = false
        updateBottomNavSpace()
    }

    private fun onOpenReader(manga: Manga) {
        val fab = viewBinding.fab ?: viewBinding.navRail?.headerView
        router.openReader(manga, fab)
    }

    private fun onFeedCounterChanged(counter: Int) {
        navigationDelegate.setCounter(NavItem.FEED, counter)
    }

    private fun onIncognitoModeChanged(isIncognito: Boolean) {
        var options = viewBinding.searchView.getEditText().imeOptions
        options = if (isIncognito) {
            options or EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING
        } else {
            options and EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING.inv()
        }
        viewBinding.searchView.getEditText().imeOptions = options
        invalidateOptionsMenu()
    }

    private fun onLoadingStateChanged(isLoading: Boolean) {
        val fab = viewBinding.fab ?: viewBinding.navRail?.headerView ?: return
        fab.isEnabled = !isLoading
    }

    private fun onResumeEnabledChanged(isEnabled: Boolean) {
        adjustFabVisibility(isResumeEnabled = isEnabled)
    }

    private fun onFirstStart() = try {
        lifecycleScope.launch(Dispatchers.Main) { // not a default `Main.immediate` dispatcher
            withContext(Dispatchers.Default) {
                LocalStorageCleanupWorker.enqueue(applicationContext)
            }
            withResumed {
                MangaPrefetchService.prefetchLast(this@MainActivity)
                requestNotificationsPermission()
                startService(Intent(this@MainActivity, LocalIndexUpdateService::class.java))
                startService(Intent(this@MainActivity, PeriodicalBackupService::class.java))
                if (settings.isAdBlockEnabled) {
                    startService(Intent(this@MainActivity, AdListUpdateService::class.java))
                }
            }
        }
    } catch (e: IllegalStateException) {
        e.printStackTraceDebug()
    }

    private fun adjustAppbar(topFragment: Fragment) {
        if (topFragment is FavouritesContainerFragment) {
            viewBinding.appbar.fitsSystemWindows = true
            fadingAppbarMediator.bind()
        } else {
            viewBinding.appbar.fitsSystemWindows = false
            fadingAppbarMediator.unbind()
        }
    }

    private fun adjustFabVisibility(
        isResumeEnabled: Boolean = viewModel.isResumeEnabled.value,
        topFragment: Fragment? = navigationDelegate.primaryFragment,
        isSearchOpened: Boolean = viewBinding.searchView.isShowing,
    ) {
        navigationDelegate.navRailHeader?.railFab?.isVisible = isResumeEnabled
        val fab = viewBinding.fab ?: return
        if (isResumeEnabled && !actionModeDelegate.isActionModeStarted && !isSearchOpened && topFragment is HistoryListFragment) {
            if (!fab.isVisible) {
                fab.show()
            }
        } else {
            if (fab.isVisible) {
                fab.hide()
            }
        }
    }

    private fun adjustSearchUI(isOpened: Boolean) {
        val appBarScrollFlags = if (isOpened) {
            SCROLL_FLAG_NO_SCROLL
        } else {
            SCROLL_FLAG_SCROLL or SCROLL_FLAG_ENTER_ALWAYS or SCROLL_FLAG_SNAP
        }
        viewBinding.insetsHolder.updateLayoutParams<AppBarLayout.LayoutParams> {
            scrollFlags = appBarScrollFlags
        }
        adjustFabVisibility(isSearchOpened = isOpened)
        bottomNav?.showOrHide(!isOpened)
        updateBottomNavSpace()
    }

    private fun requestNotificationsPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                1,
            )
        }
    }

    private fun handleSearchSuggestionsInsets(insets: WindowInsetsCompat) {
        val typeMask = WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.systemBars()
        val barsInsets = insets.getInsets(typeMask)
        viewBinding.recyclerViewSearch.setPadding(barsInsets.left, 0, barsInsets.right, barsInsets.bottom)
    }

    private fun initSearch() {
        val listener = SearchSuggestionListenerImpl(router, viewBinding.searchView, searchSuggestionViewModel,
            scopedRequest = { query, kind -> trackerSearchTarget.value?.searchRequest(query, kind) },
            onQueryChanged = { trackerSearchTarget.value?.onSearchQueryChanged(it) })
        val adapter = SearchSuggestionAdapter(listener)
        viewBinding.searchView.toolbar.addMenuProvider(
            SearchSuggestionMenuProvider(this, voiceInputLauncher, searchSuggestionViewModel),
        )
        viewBinding.searchView.editText.addTextChangedListener(listener)
        val preview = org.koitharu.kotatsu.search.unified.TrackerPreviewAdapter(
            org.koitharu.kotatsu.list.ui.size.DynamicItemSizeResolver(resources, this, settings, adjustWidth = true),
        ) { trackerSearchTarget.value?.onTrackerSearchClick(it); viewBinding.searchView.hide() }
        viewBinding.recyclerViewSearch.adapter = preview.withSuggestions(adapter)
        trackerSearchTarget.flatMapLatest { target ->
            target?.trackerSearchPreview ?: kotlinx.coroutines.flow.flowOf(emptyList())
        }.observe(this) { preview.submit(it) }
        viewBinding.searchView.editText.setOnEditorActionListener(listener)

        viewBinding.searchView.observeState()
            .map { it >= SearchView.TransitionState.SHOWING }
            .distinctUntilChanged()
            .flatMapLatest { isShowing ->
                if (isShowing) {
                    searchSuggestionViewModel.suggestion
                } else {
                    emptyFlow()
                }
            }.observe(this, adapter)
        searchSuggestionViewModel.onError.observeEvent(
            this,
            SnackbarErrorObserver(viewBinding.recyclerViewSearch, null),
        )
        ItemTouchHelper(SearchSuggestionItemCallback(this))
            .attachToRecyclerView(viewBinding.recyclerViewSearch)
    }

    /**
     * When the user picked the AMOLED dark theme, force the bottom-nav background to pure black
     * (instead of the Material surface tint that bleeds gray at the bottom of the screen on AMOLED
     * panels) and tint the items so a selection is still visible against the black background.
     * Active item / icon use the theme's primary color; inactive items use a translucent white so
     * they don't disappear entirely.
     */
    private fun applyAmoledNavbarTintIfNeeded() {
        if (!isDarkAmoledTheme()) return
        if (!settings.isAmoledNavBarEnabled) return
        val bottomNav = viewBinding.bottomNav ?: return
        val primary = MaterialColors.getColor(bottomNav, appcompatR.attr.colorPrimary, Color.WHITE)
        bottomNav.setBackgroundColor(Color.BLACK)
        val itemTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(primary, "#99FFFFFF".toColorInt()),
        )
        bottomNav.itemTextColor = itemTint
        bottomNav.itemIconTintList = itemTint
        bottomNav.itemActiveIndicatorColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 38))
    }

    private fun setNavbarPinned(isPinned: Boolean) {
        val bottomNavBar = viewBinding.bottomNav
        bottomNavBar?.isPinned = isPinned
        for (view in viewBinding.appbar.children) {
            val lp = view.layoutParams as? AppBarLayout.LayoutParams ?: continue
            val scrollFlags = if (isPinned) {
                lp.scrollFlags and SCROLL_FLAG_SCROLL.inv()
            } else {
                lp.scrollFlags or SCROLL_FLAG_SCROLL
            }
            if (scrollFlags != lp.scrollFlags) {
                lp.scrollFlags = scrollFlags
                view.layoutParams = lp
            }
        }
        updateBottomNavSpace()
    }

    private fun setNavbarStyle(style: BottomNavStyle) {
        val bottomNavBar = viewBinding.bottomNav ?: return
        bottomNavBar.elevation = if (style.isFloating) {
            resources.getDimension(R.dimen.nav_floating_elevation)
        } else {
            0f
        }
        bottomNavBar.floatingCornerRadius = style.cornerRadiusDp * resources.displayMetrics.density
        bottomNavBar.isFloating = style.isFloating
        // The insets listener lives on the activity root, and it is what turns the style into the
        // bar's padding/margins, so the style change has to go through a fresh insets pass.
        ViewCompat.requestApplyInsets(viewBinding.root)
        updateBottomNavSpace()
    }

    private fun updateBottomNavSpace() {
        val bottomNavBar = viewBinding.bottomNav ?: return
        val space = bottomNavSpace(
            pinned = bottomNavBar.isPinned,
            shown = bottomNavBar.isShownOrShowing,
            floating = bottomNavBar.isFloating,
            height = bottomNavBar.height,
            bottomMargin = (bottomNavBar.layoutParams as MarginLayoutParams).bottomMargin,
        )
        with(viewBinding.container) {
            val params = layoutParams as MarginLayoutParams
            if (params.bottomMargin != space.containerMargin) {
                params.bottomMargin = space.containerMargin
                layoutParams = params
            }
            // Let lists draw under the pill, but keep the last row reachable above it.
            if (floatingNavInset != space.listInset) {
                floatingNavInset = space.listInset
                ViewCompat.requestApplyInsets(this)
            }
        }
    }

    /**
     * Lifts the "jump back" pill clear of the floating navigation bar. The bar's own bottom margin is
     * what keeps it off the system bars in floating mode, so the pill has to clear the margin as well
     * as the bar itself.
     */
    private fun updateCheckpointMargin(bottomInset: Int = lastBottomInset) {
        lastBottomInset = bottomInset
        val gap = resources.getDimensionPixelOffset(R.dimen.margin_small)
        val bottomNav = viewBinding.bottomNav
        val navHeight = if (bottomNav != null) {
            bottomNav.height + ((bottomNav.layoutParams as? MarginLayoutParams)?.bottomMargin ?: 0)
        } else {
            0
        }
        viewBinding.buttonCheckpoint.root.updateLayoutParams<MarginLayoutParams> {
            bottomMargin = bottomInset + navHeight + gap
        }
    }

    private fun SearchView.observeState() = callbackFlow {
        val listener = SearchView.TransitionListener { _, _, state ->
            trySendBlocking(state)
        }
        addTransitionListener(listener)
        awaitClose { removeTransitionListener(listener) }
    }
}
