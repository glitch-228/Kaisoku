package org.koitharu.kotatsu.core.parser.updates

import okhttp3.Headers
import okhttp3.Response
import org.koitharu.kotatsu.parsers.modules.api.ProtectionModuleV2
import org.koitharu.kotatsu.parsers.modules.api.ProtectionState
import org.koitharu.kotatsu.parsers.modules.impl.BundledProtectionModuleV2

/** Policy is replaceable; ownership of WebViews, retry ceilings, credentials and UI remains in the host. */
internal object ProtectionRuntime {
    private val bundled: ProtectionModuleV2 = BundledProtectionModuleV2()
    private fun <T> read(block: (ProtectionModuleV2) -> T): T {
        val loaded = NativeModuleRuntime.protection() ?: return block(bundled)
        return try { NativeModuleRuntime.property(loaded) { block(requireNotNull(loaded.protection)) } }
        catch (error: Exception) { NativeModuleRuntime.quarantine(loaded, error); block(bundled) }
        catch (error: LinkageError) { NativeModuleRuntime.quarantine(loaded, error); block(bundled) }
    }

    fun inspect(response: Response): ProtectionState {
        if (response.code !in CODES) return ProtectionState.NONE
        // Ordinary successful images/JSON never acquire an HTML parsing cost.
        if (response.code == 200 && response.body.contentType()?.subtype?.contains("html", ignoreCase = true) != true) {
            return ProtectionState.NONE
        }
        val limit = if (response.code == 200) 8192L else 128L * 1024
        val prefix = try { response.peekBody(limit).use { it.source().readUtf8() } }
        catch (_: IllegalStateException) { return ProtectionState.NONE }
        return read { it.inspectResponse(response.code, response.headers, prefix) }
    }
    fun browserProbeScript(): String = read { it.browserProbeScript().also { script -> require(script.length in 1..65536) } }
    fun isClearanceCookie(name: String): Boolean = read { it.isClearanceCookie(name) }
    fun mayRestartPendingBrowser(state: String): Boolean = read { it.mayRestartPendingBrowser(state) }
    fun headers(sourceId: String, url: String, configured: Headers): Headers {
        val proposed = read { it.requestHeaders(sourceId, url, configured) }
        if (proposed === configured) return configured
        return proposed.newBuilder().apply {
            for (name in CREDENTIAL_HEADERS) {
                removeAll(name)
                configured.values(name).forEach { add(name, it) }
            }
        }.build()
    }
    private val CREDENTIAL_HEADERS = listOf("Authorization", "Proxy-Authorization", "Cookie", "Set-Cookie")
    private val CODES = setOf(200, 403, 503)
}
