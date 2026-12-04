package org.koitharu.kotatsu.core.network.webview

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koitharu.kotatsu.browser.BrowserCallback
import org.koitharu.kotatsu.core.network.webview.adblock.AdBlock
import org.koitharu.kotatsu.core.util.ext.configureForParser
import javax.inject.Inject
import javax.inject.Singleton

const val TAG_VRF = "MF_VRF"

/** Each bounded capture owns its WebView. A new source cannot destroy another capture's document. */
@Singleton
class WebViewRequestInterceptorExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val adBlock: AdBlock?,
) {
    private val captures = Mutex()
    suspend fun interceptRequests(url: String, config: InterceptionConfig): List<InterceptedRequest> = captures.withLock {
        require(config.timeoutMs in 1..120_000 && config.maxRequests in 1..1000)
        withTimeout(config.timeoutMs + 5000) { withContext(Dispatchers.Main.immediate) {
            val result = CompletableDeferred<List<InterceptedRequest>>()
            val interceptor = object : WebViewRequestInterceptor {
                override fun shouldCaptureRequest(request: InterceptedRequest): Boolean =
                    (config.urlPattern?.containsMatchIn(request.url) ?: true) &&
                        (config.filterScript.isNullOrBlank() || evaluateFilterPredicate(config.filterScript, request.url))
                override fun onInterceptionComplete(capturedRequests: List<InterceptedRequest>) { result.complete(capturedRequests) }
                override fun onInterceptionError(error: Throwable) { result.completeExceptionally(error) }
            }
            val callback = object : BrowserCallback {
                override fun onLoadingStateChanged(isLoading: Boolean) = Unit
                override fun onTitleChanged(title: CharSequence, subtitle: CharSequence?) = Unit
                override fun onHistoryChanged() = Unit
            }
            val view = WebView(context)
            var client: RequestInterceptorWebViewClient? = null
            val timeout = launch { delay(config.timeoutMs); client?.stopCapturing() }
            try {
                view.configureForParser(null)
                client = RequestInterceptorWebViewClient(callback, adBlock, config, interceptor)
                view.webViewClient = client
                view.webChromeClient = WebChromeClient()
                view.loadUrl(url)
                result.await()
            } finally {
                timeout.cancel()
                client?.stopCapturing()
                runCatching { CookieManager.getInstance().flush() }
                runCatching { view.stopLoading() }
                view.webViewClient = WebViewClient()
                view.webChromeClient = null
                runCatching { view.onPause() }
                runCatching { view.loadUrl("about:blank") }
                runCatching { view.removeAllViews() }
                runCatching { view.destroy() }
            }
        } }
    }

    suspend fun captureWebViewUrls(pageUrl: String, urlPattern: Regex, timeout: Long = 30000L): List<String> =
        interceptRequests(pageUrl, InterceptionConfig(timeout, maxRequests = 1, urlPattern = urlPattern)).map { it.url }

    suspend fun extractVrfToken(pageUrl: String, timeout: Long = 15000L): String? =
        interceptRequests(pageUrl, InterceptionConfig(timeout, maxRequests = 1,
            urlPattern = Regex("/ajax/read/.*[?&]vrf=([^&]+)"))).firstOrNull()?.getQueryParameter("vrf")
}

// If you added evaluateFilterPredicate earlier, keep it here.
fun evaluateFilterPredicate(script: String, requestUrl: String): Boolean {

    val returnIdx = script.lastIndexOf("return")
    if (returnIdx == -1) {
        return true
    }

    // Extract everything after "return " until end of script, then remove semicolon if present
    val afterReturn = script.substring(returnIdx + 6).trim()
    val expr = if (afterReturn.endsWith(";")) {
        afterReturn.dropLast(1).trim()
    } else {
        afterReturn
    }

    if (expr.isEmpty()) {
        return true
    }


    // Simple check for url.includes('vrf=') - handle it directly without complex parsing
    if (expr == "url.includes('vrf=')" || expr == """url.includes("vrf=")""") {
        val contains = requestUrl.contains("vrf=")
        val status = if (contains) "Predicate MATCH" else "Predicate MISS"
        return contains
    }

    // Fallback to complex parsing for other expressions
    val orClauses = expr.split("||").map { it.trim() }
    for (clause in orClauses) {
        val andTerms = clause.trim().trim('(', ')')
            .split("&&").map { it.trim() }.filter { it.isNotEmpty() }
        var allMatch = true


        for (term in andTerms) {

            // Handle url.includes('...') or url.includes("...")
            val singleQuoteMatch = Regex("""url\.includes\(\s*'([^']*)'\s*\)""").find(term)
            val doubleQuoteMatch = Regex("""url\.includes\(\s*"([^"]*)"\s*\)""").find(term)

            val match = singleQuoteMatch ?: doubleQuoteMatch
            if (match != null) {
                val needle = match.groupValues[1]
                val contains = requestUrl.contains(needle)
                if (!contains) {
                    allMatch = false
                    break
                }
            } else {
                allMatch = false
                break
            }
        }
        if (allMatch) {
            return true
        }
    }
    return false
}
