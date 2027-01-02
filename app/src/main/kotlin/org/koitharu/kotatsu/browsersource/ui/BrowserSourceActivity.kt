package org.koitharu.kotatsu.browsersource.ui

import android.content.Context
import androidx.lifecycle.lifecycleScope
import org.koitharu.kotatsu.core.ui.dialog.setEditText
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingInfo
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.parsers.util.longHashCode
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.browsersource.data.BrowserSourceChapterDetector
import org.koitharu.kotatsu.browsersource.data.BrowserSourceHistoryTracker
import org.koitharu.kotatsu.browsersource.data.BrowserSourcePageStore
import org.koitharu.kotatsu.browsersource.data.BrowserSourceRepository
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.network.webview.adblock.AdBlock
import org.koitharu.kotatsu.customsource.data.CustomSourcesRepository
import org.koitharu.kotatsu.customsource.domain.CustomMangaSource
import org.koitharu.kotatsu.databinding.ActivityBrowserSourceBinding
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaState
import javax.inject.Inject

/**
 * Full in-app browser for BROWSER_SOURCE custom sources.
 *
 * Features:
 *  - URL bar with back / forward / refresh navigation
 *  - Ad blocker integration (reuses [AdBlock] singleton)
 *  - Chapter detection → "📖 Open in Tsuki Reader" FAB
 *  - Pages extracted from WebView → stored in [BrowserSourcePageStore] →
 *    [CustomMangaRepository] serves them to [ReaderActivity] on demand
 *  - Reading history tracked via [BrowserSourceHistoryTracker]
 *  - Last-visited URL and scroll position persisted via [BrowserSourceRepository]
 *  - Cookie persistence is automatic via Android's [CookieManager]
 */
@AndroidEntryPoint
class BrowserSourceActivity : AppCompatActivity() {

    @Inject lateinit var trackers: Set<@JvmSuppressWildcards Scrobbler>
    private var editionUrl: String? = null
    private var submittingChapter = false
    @Inject lateinit var adBlock: AdBlock
    @Inject lateinit var settings: AppSettings
    @Inject lateinit var browserSourceRepository: BrowserSourceRepository
    @Inject lateinit var historyTracker: BrowserSourceHistoryTracker
    @Inject lateinit var customSourcesRepository: CustomSourcesRepository

    private lateinit var binding: ActivityBrowserSourceBinding

    // Session-local ad-block toggle, seeded from the global setting (the in-browser button flips it
    // for this session only, matching the standalone fork's per-browser toggle).
    private var adBlockEnabled = false

    private var sourceId: Long = -1L
    private var sourceName: String = ""
    private var baseUrl: String = ""

    // Safe snapshot of the WebView URL, updated on the main thread in onPageStarted.
    // Used inside shouldInterceptRequest() which runs on a background thread — calling
    // webView.getUrl() from there causes a RuntimeException.
    @Volatile private var currentUrl: String = ""

    // Metadata extracted from the current page (og: tags)
    private var currentPageTitle: String = ""
    private var currentPageCover: String? = null
    private var currentPageDescription: String? = null

    private val webViewBackCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (binding.webView.canGoBack()) {
                binding.webView.goBack()
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(org.koitharu.kotatsu.core.ui.theme.ActivityAppearance.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        org.koitharu.kotatsu.core.ui.theme.ActivityAppearance.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityBrowserSourceBinding.inflate(layoutInflater)
        setContentView(binding.root)

        sourceId = intent.getLongExtra(KEY_SOURCE_ID, -1L)
        sourceName = intent.getStringExtra(KEY_SOURCE_NAME) ?: ""
        baseUrl = intent.getStringExtra(KEY_BASE_URL) ?: ""
        adBlockEnabled = settings.isAdBlockEnabled

        onBackPressedDispatcher.addCallback(this, webViewBackCallback)

        setupToolbar()
        setupWebView()
        setupFabs()

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(binding.webView, true)

        if (savedInstanceState == null) {
            val startUrl = browserSourceRepository.getLastUrl(sourceId)
                ?.takeIf { it.isNotEmpty() }
                ?: baseUrl
            loadUrl(startUrl)
        }
    }

    // ── Toolbar ───────────────────────────────────────────────────────────────

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        binding.btnBack.setOnClickListener { if (binding.webView.canGoBack()) binding.webView.goBack() }
        binding.btnForward.setOnClickListener { if (binding.webView.canGoForward()) binding.webView.goForward() }
        binding.btnRefresh.setOnClickListener { binding.webView.reload() }
        binding.btnClose.setOnClickListener { finish() }

        updateAdblockIcon()
        binding.btnAdblock.setOnClickListener {
            val newState = !adBlockEnabled
            adBlockEnabled = newState
            updateAdblockIcon()
            if (!newState) binding.webView.evaluateJavascript(
                org.koitharu.kotatsu.core.network.webview.adblock.UbolRules.REMOVE_COSMETICS, null)
            else adBlock.cosmeticScript(currentUrl)?.let { binding.webView.evaluateJavascript(it, null) }
            val msgRes = if (newState) R.string.webview_adblock_toggled_on
                         else R.string.webview_adblock_toggled_off
            Snackbar.make(binding.webView, msgRes, Snackbar.LENGTH_SHORT).show()
        }

        binding.urlBar.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                val typed = binding.urlBar.text?.toString().orEmpty().trim()
                val url = if (typed.startsWith("http://") || typed.startsWith("https://")) typed
                          else "https://$typed"
                loadUrl(url)
                hideKeyboard()
                true
            } else false
        }

        binding.urlBar.setOnFocusChangeListener { _, hasFocus -> if (hasFocus) binding.urlBar.selectAll() }
    }

    private fun updateAdblockIcon() {
        binding.btnAdblock.imageAlpha = if (adBlockEnabled) 255 else 100
    }

    private fun updateNavButtons() {
        binding.btnBack.isEnabled = binding.webView.canGoBack()
        binding.btnBack.alpha = if (binding.webView.canGoBack()) 1f else 0.4f
        binding.btnForward.isEnabled = binding.webView.canGoForward()
        binding.btnForward.alpha = if (binding.webView.canGoForward()) 1f else 0.4f
    }

    // ── WebView ───────────────────────────────────────────────────────────────

    private fun setupWebView() {
        with(binding.webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
        }

        binding.webView.webChromeClient = ProgressChromeClient(binding.progressBar)

        binding.webView.webViewClient = object : WebViewClient() {

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                // NOTE: this callback runs on a background thread. Do NOT call any
                // WebView methods here (webView.url, webView.title, etc.) — that
                // causes "WebView method called on wrong thread" RuntimeException.
                // Use the @Volatile currentUrl field instead, which is always updated
                // on the main thread inside onPageStarted().
                if (adBlockEnabled) {
                    if (!adBlock.shouldLoadUrl(request.url.toString(), currentUrl, request.method,
                            mainFrame = request.isForMainFrame)) {
                        return WebResourceResponse("text/plain", "utf-8", null)
                    }
                }
                val pageUrl = currentUrl
                if (BrowserSourceChapterDetector.onResourceRequest(pageUrl, request)) {
                    runOnUiThread { maybeShowOpenReaderFab() }
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                // Update the thread-safe URL snapshot FIRST so shouldInterceptRequest()
                // sees the correct URL for all subsequent resource requests on this page.
                url?.let { currentUrl = it }
                url?.let {
                    binding.urlBar.setText(it)
                    BrowserSourceChapterDetector.resetForPage(it)
                }
                currentPageTitle = ""
                currentPageCover = null
                currentPageDescription = null
                binding.progressBar.isVisible = true
                updateNavButtons()
                binding.fabOpenReader.hide()
                binding.fabTracker.hide()
                binding.fabAddToLibrary.hide()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                binding.progressBar.isVisible = false
                url?.let { pageUrl ->
                    if (adBlockEnabled && view.url == pageUrl) adBlock.cosmeticScript(pageUrl)?.let { view.evaluateJavascript(it, null) }
                    binding.urlBar.setText(pageUrl)
                    updateNavButtons()

                    if (sourceId != -1L) {
                        browserSourceRepository.saveLastUrl(sourceId, pageUrl)
                    }

                    val savedScroll = browserSourceRepository.getScrollPosition(sourceId, pageUrl)
                    if (savedScroll > 0) {
                        view.evaluateJavascript("window.scrollTo(0, $savedScroll);", null)
                    }

                    when {
                        BrowserSourceChapterDetector.isChapterUrl(pageUrl) -> maybeShowOpenReaderFab()
                        BrowserSourceChapterDetector.isDetailUrl(pageUrl) -> {
                            editionUrl = pageUrl
                            binding.fabAddToLibrary.show()
                        }
                        else -> editionUrl = null
                    }

                    view.evaluateJavascript(BrowserSourceChapterDetector.GET_PAGE_META_JS) { json ->
                        if (isFinishing || isDestroyed || binding.webView.url != pageUrl) return@evaluateJavascript
                        val (title, coverUrl, description) = BrowserSourceChapterDetector.parseMetaJson(json)
                        currentPageDescription = description.takeIf { it.isNotBlank() }
                        currentPageTitle = title.ifBlank { view.title ?: "" }
                        currentPageCover = coverUrl.takeIf { it.isNotEmpty() }
                    }

                    if (BrowserSourceChapterDetector.isDetailUrl(pageUrl) && sourceId != -1L) {
                        val readUrls = historyTracker.getReadUrls(sourceId)
                        if (readUrls.isNotEmpty()) {
                            view.evaluateJavascript(
                                BrowserSourceChapterDetector.buildMarkReadJs(readUrls), null
                            )
                        }
                    }

                    CookieManager.getInstance().flush()
                }
            }
        }
    }

    private fun loadUrl(url: String) {
        binding.urlBar.setText(url)
        binding.webView.loadUrl(url)
    }

    // ── FABs ──────────────────────────────────────────────────────────────────

    private fun setupFabs() {
        binding.fabOpenReader.setOnClickListener { openInNativeReader() }
        binding.fabAddToLibrary.setOnClickListener { showTitleActions() }
    }

    private fun showTitleActions() {
        val url = binding.webView.url ?: return
        if (!BrowserSourceChapterDetector.isDetailUrl(url)) return
        val source = customSourcesRepository.findById(sourceId)?.let(::CustomMangaSource) ?: return
        val uri = android.net.Uri.parse(url)
        val site = android.net.Uri.parse(baseUrl)
        if (uri.scheme !in setOf("http", "https") || !uri.host.equals(site.host, ignoreCase = true)) return
        // Explicit actions use this exact edition URL; title resemblance cannot create a link.
        val manga = Manga(
            id = "${source.name}:$url".longHashCode(),
            title = currentPageTitle.ifBlank { binding.webView.title ?: sourceName },
            altTitles = emptySet(), url = url, publicUrl = url, rating = -1f,
            contentRating = null, coverUrl = currentPageCover, tags = emptySet(), state = null,
            authors = emptySet(), largeCoverUrl = currentPageCover, description = currentPageDescription,
            chapters = null, source = source,
        )
        MaterialAlertDialogBuilder(this).setTitle(manga.title)
            .setItems(arrayOf(getString(R.string.browser_title_details), getString(R.string.add_to_favourites),
                getString(R.string.browser_title_track))) { _, which ->
                if (binding.webView.url != url || isFinishing || isDestroyed) return@setItems
                when (which) {
                    0 -> router.openDetails(manga)
                    1 -> router.showFavoriteDialog(manga)
                    2 -> router.showScrobblingSelectorSheet(manga, null)
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun maybeShowOpenReaderFab() {
        binding.fabOpenReader.show()
        val detail = editionUrl ?: return
        val host = android.net.Uri.parse(baseUrl).host ?: return
        val chapterUrl = binding.webView.url ?: return
        if (settings.isIncognitoModeEnabled || listOf(detail, chapterUrl).any {
                val uri = android.net.Uri.parse(it)
                uri.scheme !in setOf("http", "https") || !uri.host.equals(host, ignoreCase = true)
            }) return
        val source = customSourcesRepository.findById(sourceId)?.let(::CustomMangaSource) ?: return
        val titleId = "${source.name}:$detail".longHashCode()
        binding.fabTracker.show()
        binding.fabTracker.setOnClickListener {
            if (submittingChapter) return@setOnClickListener
            lifecycleScope.launch {
                val matches = trackers.filter { it.isEnabled }.mapNotNull { tracker ->
                    runCatchingCancellable { tracker.getScrobblingInfoOrNull(titleId) }.getOrNull()
                        ?.let { tracker to it }
                }
                if (binding.webView.url != chapterUrl || isFinishing) return@launch
                if (matches.isEmpty()) {
                    Toast.makeText(this@BrowserSourceActivity, R.string.tracker_link_first, Toast.LENGTH_LONG).show()
                    return@launch
                }
                MaterialAlertDialogBuilder(this@BrowserSourceActivity).setTitle(R.string.tracker_manual_chapter)
                    .setItems(matches.map { (_, info) -> getString(info.scrobbler.titleResId) + " · " + info.title }
                        .toTypedArray()) { _, index ->
                        val (tracker, info) = matches[index]
                        chooseChapter(tracker, info, chapterUrl)
                    }.show()
            }
        }
    }

    private fun chooseChapter(tracker: Scrobbler, info: ScrobblingInfo, url: String) {
        val builder = MaterialAlertDialogBuilder(this).setTitle(info.title)
        val input = builder.setEditText(android.text.InputType.TYPE_CLASS_NUMBER, singleLine = true).apply {
            hint = getString(R.string.tracker_manual_chapter)
            setText((info.chapter + 1).toString())
            selectAll()
        }
        builder
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.apply) { _, _ ->
                val number = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                if (number <= info.chapter) {
                    Toast.makeText(this, R.string.tracker_higher, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                MaterialAlertDialogBuilder(this).setTitle(info.scrobbler.titleResId)
                    .setMessage(getString(R.string.tracker_chapter_review, info.title, number))
                    .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.apply) confirm@{ _, _ ->
                        if (binding.webView.url != url || submittingChapter || settings.isIncognitoModeEnabled) return@confirm
                        submittingChapter = true
                        lifecycleScope.launch {
                            try {
                                val result = runCatchingCancellable { tracker.submitChapter(info, number) }
                                Toast.makeText(this@BrowserSourceActivity,
                                    if (result.isSuccess) R.string.updated else R.string.error, Toast.LENGTH_LONG).show()
                            } finally {
                                submittingChapter = false
                            }
                        }
                    }.show()
            }.show()
    }

    // ── Reader integration ────────────────────────────────────────────────────

    private fun openInNativeReader() {
        binding.webView.evaluateJavascript(BrowserSourceChapterDetector.COLLECT_IMAGES_JS) { jsonResult ->
            val imageUrls = BrowserSourceChapterDetector.parseImageUrls(jsonResult)
            if (imageUrls.isEmpty()) {
                Toast.makeText(this, R.string.webview_no_images_found, Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }

            val chapterUrl = binding.webView.url ?: return@evaluateJavascript
            val pageTitle  = currentPageTitle.ifBlank { binding.webView.title ?: "Chapter" }

            // Stable ID derived from the chapter URL
            val chapterId = chapterUrl.hashCode().toLong()
            val mangaId   = (baseUrl + "_browser").hashCode().toLong()

            // Look up the CustomSource so we can pass the correct MangaSource
            val customSource = customSourcesRepository.findById(sourceId)
                ?.let { CustomMangaSource(it) }
                ?: return@evaluateJavascript

            // Convert image URLs → MangaPage objects
            val pages: List<MangaPage> = imageUrls.mapIndexed { i, url ->
                MangaPage(
                    id      = chapterId * 1000L + i,
                    url     = url,
                    preview = null,
                    source  = customSource,
                )
            }

            // Stash pages so CustomMangaRepository.getPages() can serve them
            BrowserSourcePageStore.put(chapterId, pages)

            // Build synthetic MangaChapter
            val chapter = MangaChapter(
                id          = chapterId,
                title       = pageTitle,
                number      = 1f,
                volume      = 0,
                url         = chapterUrl,
                scanlator   = null,
                uploadDate  = 0L,
                branch      = null,
                source      = customSource,
            )

            // Build synthetic Manga carrying the chapter list
            val manga = Manga(
                id            = mangaId,
                title         = sourceName.ifBlank { pageTitle },
                altTitles     = emptySet(),
                url           = chapterUrl,
                publicUrl     = chapterUrl,
                rating        = 0f,
                contentRating = ContentRating.SAFE,
                coverUrl      = currentPageCover ?: "",
                tags          = emptySet(),
                state         = MangaState.ONGOING,
                authors       = emptySet(),
                largeCoverUrl = currentPageCover,
                description   = null,
                chapters      = listOf(chapter),
                source        = customSource,
            )

            // Record in reading history
            if (sourceId != -1L) {
                historyTracker.recordChapterOpened(
                    sourceId      = sourceId,
                    sourceName    = sourceName,
                    chapterUrl    = chapterUrl,
                    mangaTitle    = pageTitle,
                    mangaCoverUrl = currentPageCover,
                    chapterTitle  = pageTitle,
                )
                historyTracker.markRead(sourceId, chapterUrl)
            }

            // Open the native reader
            val readerIntent = ReaderIntent.Builder(this)
                .manga(manga)
                .build()
            router.openReader(readerIntent)
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onPause() {
        binding.webView.onPause()
        val currentUrl = binding.webView.url
        if (!currentUrl.isNullOrEmpty() && sourceId != -1L) {
            binding.webView.evaluateJavascript("window.scrollY") { scrollY ->
                scrollY?.toIntOrNull()?.let { y ->
                    browserSourceRepository.saveScrollPosition(sourceId, currentUrl, y)
                }
            }
            browserSourceRepository.saveLastUrl(sourceId, currentUrl)
        }
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        binding.webView.onResume()
    }

    override fun onDestroy() {
        binding.webView.stopLoading()
        binding.webView.destroy()
        super.onDestroy()
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.urlBar.windowToken, 0)
        binding.urlBar.clearFocus()
    }

    // ── Companion ─────────────────────────────────────────────────────────────

    companion object {
        const val KEY_SOURCE_ID   = "browser_source_id"
        const val KEY_SOURCE_NAME = "browser_source_name"
        const val KEY_BASE_URL    = "browser_source_url"

        fun createIntent(
            context: Context,
            sourceId: Long,
            sourceName: String,
            baseUrl: String,
        ): Intent = Intent(context, BrowserSourceActivity::class.java).apply {
            putExtra(KEY_SOURCE_ID, sourceId)
            putExtra(KEY_SOURCE_NAME, sourceName)
            putExtra(KEY_BASE_URL, baseUrl)
        }
    }
}
