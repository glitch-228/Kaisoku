package org.koitharu.kotatsu.core.parser.updates

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NativeParserTransportTest {
    @Test fun dedicatedClientDoesNotInheritSourceInterceptorsCookiesOrUnsafeTlsOverrides() {
        val base = OkHttpClient.Builder().addInterceptor { throw AssertionError("source interceptor used") }
            .cookieJar(object : CookieJar {
                override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("secret").value("source-session").domain(url.host).build())
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            }).hostnameVerifier { _, _ -> true }.build()
        val strict = NativeParserTransport.strictClient(base)
        assertTrue(strict.interceptors.isEmpty())
        assertTrue(strict.networkInterceptors.isEmpty())
        assertSame(CookieJar.NO_COOKIES, strict.cookieJar)
        assertNotSame(base.hostnameVerifier, strict.hostnameVerifier)
        assertNull(strict.cache)
        assertFalse(strict.retryOnConnectionFailure)
        assertFalse(strict.followSslRedirects)
        assertEquals(2, strict.dispatcher.maxRequests)
        assertEquals(2, strict.dispatcher.maxRequestsPerHost)
        strict.connectionPool.evictAll()
        strict.dispatcher.executorService.shutdown()
    }

    @Test fun boundedTransportRejectsOversizeResponsesErrorsAndNonHttps() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (chain.request().url.encodedPath == "/error") 503 else 200).message("fixture")
                .body("12345".toResponseBody()).build()
        }.build()
        try {
            val transport = NativeParserTransport(client)
            assertArrayEquals("12345".toByteArray(), transport.bytes("https://fixture.invalid/".toHttpUrl(), 5))
            try { transport.bytes("https://fixture.invalid/".toHttpUrl(), 4); fail() } catch (_: IOException) { }
            try { transport.bytes("https://fixture.invalid/error".toHttpUrl(), 5); fail() } catch (_: IOException) { }
            try { transport.bytes("http://fixture.invalid/".toHttpUrl(), 5); fail() } catch (_: IllegalArgumentException) { }
            assertThrows(IOException::class.java) {
                NativeParserTransport.copyBounded("12345".byteInputStream(), 4) { _, _ -> }
            }
            Unit
        } finally { client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }

    @Test fun cancellationCancelsTheActualCallWithoutRetryOrDeliveryOfStaleBytes() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var recorded: Call? = null
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            recorded = chain.call()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body("stale".toResponseBody()).build()
        }.build()
        try {
            val request = async(Dispatchers.Default) { NativeParserTransport(client).bytes("https://fixture.invalid/".toHttpUrl(), 10) }
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            request.cancelAndJoin()
            assertTrue(recorded!!.isCanceled())
            assertTrue(request.isCancelled)
        } finally { release.countDown(); client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll() }
    }
}
