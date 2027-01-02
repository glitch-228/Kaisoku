package org.koitharu.kotatsu.browser

import android.graphics.Bitmap
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.WorkerThread
import org.koitharu.kotatsu.core.network.webview.adblock.AdBlock
import java.io.ByteArrayInputStream

open class BrowserClient(
	private val callback: BrowserCallback,
	private val adBlock: AdBlock?,
    private val cosmeticHiding: Boolean = false,
) : WebViewClient() {

	// WebView request callbacks run on Chromium workers. Never synchronously ask the UI thread
	// for view.url: teardown can be waiting for those same workers.
	@Volatile
	private var mainFrameUrl: String? = null

	/**
	 * https://stackoverflow.com/questions/57414530/illegalstateexception-reasonphrase-cant-be-empty-with-android-webview
	 */

	override fun onPageFinished(webView: WebView, url: String) {
		super.onPageFinished(webView, url)
		if (cosmeticHiding && webView.url == url) adBlock?.cosmeticScript(url)?.let { webView.evaluateJavascript(it, null) }
		callback.onLoadingStateChanged(isLoading = false)
	}

	override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
		mainFrameUrl = url
		super.onPageStarted(view, url, favicon)
		callback.onLoadingStateChanged(isLoading = true)
	}

	override fun onReceivedError(
		view: WebView?,
		request: WebResourceRequest?,
		error: WebResourceError?,
	) {
		super.onReceivedError(view, request, error)
		// Main-frame load errors (DNS, TLS, offline, 4xx/5xx) often skip onPageFinished, leaving the
		// toolbar spinner stuck. Flip isLoading=false here so the UI recovers. Guarded on isForMainFrame
		// so a single blocked sub-resource can't kill the spinner while the main page is still loading.
		if (request?.isForMainFrame == true) {
			callback.onLoadingStateChanged(isLoading = false)
		}
	}

	override fun onPageCommitVisible(view: WebView, url: String) {
		mainFrameUrl = url
		super.onPageCommitVisible(view, url)
		callback.onTitleChanged(view.title.orEmpty(), url)
	}

	override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
		mainFrameUrl = url
		super.doUpdateVisitedHistory(view, url, isReload)
		callback.onHistoryChanged()
	}

	@WorkerThread
	@Deprecated("Deprecated in Java")
	override fun shouldInterceptRequest(
		view: WebView?,
		url: String?
	): WebResourceResponse? = if (url.isNullOrEmpty() || adBlock?.shouldLoadUrl(url, mainFrameUrl) ?: true) {
		super.shouldInterceptRequest(view, url)
	} else {
		emptyResponse()
	}

	@WorkerThread
	override fun shouldInterceptRequest(
		view: WebView?,
		request: WebResourceRequest?
	): WebResourceResponse? =
		if (request == null || adBlock?.shouldLoadUrl(request.url.toString(),
			if (request.isForMainFrame) request.url.toString() else mainFrameUrl,
            request.method, request.requestHeaders["Accept"]?.let(::resourceType), request.isForMainFrame) ?: true) {
			super.shouldInterceptRequest(view, request)
		} else {
			emptyResponse()
		}

	private fun emptyResponse(): WebResourceResponse =
		WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))

    private fun resourceType(accept: String): String? = when {
        accept.startsWith("image/") -> "image"
        accept.startsWith("text/css") -> "stylesheet"
        accept.contains("javascript") -> "script"
        else -> null
    }

}
