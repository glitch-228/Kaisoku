package org.koitharu.kotatsu.core.parser.updates

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** No source cookies, source interceptors, browser/CAPTCHA handlers, or optional SSL bypass. */
internal class NativeParserTransport(private val client: OkHttpClient) {
    suspend fun bytes(url: HttpUrl, limit: Int): ByteArray = fetch(url, limit.toLong()) { input ->
        val output = ByteArrayOutputStream()
        copyBounded(input, limit.toLong()) { bytes, count -> output.write(bytes, 0, count) }
        output.toByteArray()
    }

    suspend fun <T> fetch(url: HttpUrl, limit: Long, consume: (InputStream) -> T): T = suspendCancellableCoroutine { continuation ->
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty()) { "Source-update transport requires HTTPS without credentials" }
        val call = client.newCall(Request.Builder().url(url).get().header("Accept", "application/json,application/zip").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val value = response.use {
                        if (!it.request.url.isHttps) throw IOException("Source update redirected outside HTTPS")
                        if (it.code == 429 || it.code == 503) throw SourceUpdateBackoff(it.code,
                            sourceRetryAfterMillis(it.header("Retry-After"), System.currentTimeMillis()))
                        if (!it.isSuccessful) throw IOException("Source repository returned HTTP ${it.code}")
                        val body = it.body
                        if (body.contentLength() > limit) throw IOException("Parser response exceeds its byte limit")
                        body.byteStream().use(consume)
                    }
                    if (continuation.isActive) continuation.resume(value)
                } catch (error: Exception) { if (continuation.isActive) continuation.resumeWithException(error) }
            }
        })
    }

    companion object {
        fun strictClient(base: OkHttpClient): OkHttpClient = OkHttpClient.Builder()
            .proxySelector(base.proxySelector).proxyAuthenticator(base.proxyAuthenticator).dns(base.dns)
            .cookieJar(CookieJar.NO_COOKIES).cache(null).retryOnConnectionFailure(false).followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS)
            .dispatcher(Dispatcher().apply { maxRequests = 2; maxRequestsPerHost = 2 }).build()

        fun copyBounded(input: InputStream, limit: Long, write: (ByteArray, Int) -> Unit) {
            val bytes = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                total += count
                if (count == 0 || total > limit) throw IOException("Parser response exceeds its byte limit")
                write(bytes, count)
            }
        }
    }
}

internal class SourceUpdateBackoff(val code: Int, val retryMillis: Long) : IOException("Source repository returned HTTP $code; retry later")

internal fun sourceRetryAfterMillis(value: String?, now: Long): Long {
    val delay = value?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let { minOf(it, 86400L) * 1000 }
        ?: runCatching {
            val text = value ?: return@runCatching null
            val position = java.text.ParsePosition(0)
            val format = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US).apply { isLenient = false }
            format.parse(text, position)?.takeIf { position.index == text.length }?.time?.minus(now)
        }.getOrNull()
    return (delay ?: 15L * 60 * 1000).coerceIn(60_000, 24L * 60 * 60 * 1000)
}
