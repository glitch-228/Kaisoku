package org.koitharu.kotatsu.core.parser.updates

import org.koitharu.kotatsu.core.exceptions.InteractiveActionRequiredException
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.parsers.MangaLoaderContext
import org.koitharu.kotatsu.parsers.modules.api.HostServicesV2
import org.koitharu.kotatsu.parsers.bitmap.Bitmap
import org.koitharu.kotatsu.parsers.webview.InterceptionConfig
import okhttp3.Response

internal class ModuleHostServices(private val context: MangaLoaderContext) : HostServicesV2 {
    private val sources = java.util.concurrent.ConcurrentHashMap<String, org.koitharu.kotatsu.parsers.model.MangaSource>()
    private val configurations = java.util.concurrent.ConcurrentHashMap<String, org.koitharu.kotatsu.parsers.config.MangaSourceConfig>()
    override val httpClient get() = context.httpClient
    override val cookieJar get() = context.cookieJar
    override fun source(id: String) = sources.computeIfAbsent(id) { MangaSource(it) }
    override fun config(id: String) = configurations.computeIfAbsent(id) { context.getConfig(source(it)) }
    override fun defaultUserAgent() = context.getDefaultUserAgent()
    override fun preferredLocales() = context.getPreferredLocales()
    override suspend fun evaluateJs(baseUrl: String, script: String, timeout: Long) =
        context.evaluateJs(baseUrl, script, timeout.coerceIn(1, 60_000))
    override fun requestBrowserAction(sourceId: String, url: String): Nothing =
        throw InteractiveActionRequiredException(source(sourceId), url)
    override fun redrawImageResponse(response: Response, redraw: (Bitmap) -> Bitmap) = context.redrawImageResponse(response, redraw)
    override fun createBitmap(width: Int, height: Int) = context.createBitmap(width, height)
    override suspend fun interceptWebViewRequests(url: String, config: InterceptionConfig) = context.interceptWebViewRequests(url, config)
    override suspend fun captureWebViewUrls(pageUrl: String, pattern: Regex, timeout: Long) =
        context.captureWebViewUrls(pageUrl, pattern, timeout.coerceIn(1, 60_000))
}
