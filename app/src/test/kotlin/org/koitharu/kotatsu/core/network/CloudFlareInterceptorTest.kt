package org.koitharu.kotatsu.core.network

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.koitharu.kotatsu.core.exceptions.CloudFlareBlockedException
import org.koitharu.kotatsu.core.exceptions.CloudFlareProtectedException
import org.koitharu.kotatsu.core.model.TestMangaSource
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.core.parser.mihon.MihonMangaSource
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class CloudFlareInterceptorTest {
    @Test
    fun untaggedRedirectKeepsTheInitiatingRegisteredSource() {
        val original = Request.Builder().url("https://old.example/api").build()
        val effective = original.newBuilder().url("https://shared.example/api").build()
        val source = MihonMangaSource("source", 1)
        val other = MihonMangaSource("other", 2)
        val hosts = mutableListOf<String>()
        val resolved = eu.kanade.tachiyomi.network.interceptor.challengeSource(original, effective) {
            hosts += it
            if (it == "old.example") source else other
        }
        assertSame(source, resolved)
        assertEquals(listOf("old.example"), hosts)
    }

    @Test
    fun finalHostLookupIsOnlyAFallbackAndSameHostIsNotLookedUpTwice() {
        val original = Request.Builder().url("https://old.example/api").build()
        val source = MihonMangaSource("source", 1)
        val hosts = mutableListOf<String>()
        assertSame(source, eu.kanade.tachiyomi.network.interceptor.challengeSource(
            original, original.newBuilder().url("https://current.example/api").build(),
        ) { host -> hosts += host; source.takeIf { host == "current.example" } })
        assertEquals(listOf("old.example", "current.example"), hosts)
        hosts.clear()
        eu.kanade.tachiyomi.network.interceptor.challengeSource(original, original) { hosts += it; null }
        assertEquals(listOf("old.example"), hosts)
    }

    @Test
    fun nativeChallengeUsesTheFinalUrlAndEffectiveHeaders() {
        val original = request("https://old.example/list")
        val effective = original.newBuilder().url("https://current.example/list?page=2")
            .header("User-Agent", "effective source agent").build()
        val client = client(original, effective, "<title>Just a moment...</title>")
        val error = assertThrows(CloudFlareProtectedException::class.java) { client.newCall(original).execute() }
        assertEquals(effective.url.toString(), error.url)
        assertEquals("effective source agent", error.headers["User-Agent"])
        assertSame(TestMangaSource, error.source)
    }

    @Test
    fun nativeBlockedPagesAlsoReferToTheFinalUrl() {
        val original = request("https://old.example/list")
        val effective = original.newBuilder().url("https://current.example/list").build()
        val client = client(original, effective, "<h2 data-translate='blocked_why_headline'>Blocked</h2>")
        val error = assertThrows(CloudFlareBlockedException::class.java) { client.newCall(original).execute() }
        assertEquals(effective.url.toString(), error.url)
        assertSame(TestMangaSource, error.source)
    }

    @Test
    fun hostedChallengeKeepsItsRootPolicyOnTheActualChallengedHost() {
        val original = request("https://old.example/api/list")
            .newBuilder().header("Referer", "https://old.example/manga/work").build()
        val effective = original.newBuilder().url("https://current.example/api/list?cursor=2")
            .header("User-Agent", "effective hosted agent").build()
        val client = client(original, effective, "<title>Just a moment...</title>", hosted = true)
        val error = assertThrows(CloudFlareProtectedException::class.java) { client.newCall(original).execute() }
        assertEquals("https://current.example/", error.url)
        assertEquals("effective hosted agent", error.headers["User-Agent"])
        assertSame(TestMangaSource, error.source)
    }

    @Test
    fun hostedChallengeRetainsASameHostRefererWithoutItsQuery() {
        val original = request("https://current.example/api/list")
        val effective = original.newBuilder().header("Referer", "https://current.example/work?chapter=1").build()
        val client = client(original, effective, "<title>Just a moment...</title>", hosted = true)
        val error = assertThrows(CloudFlareProtectedException::class.java) { client.newCall(original).execute() }
        assertEquals("https://current.example/work", error.url)
    }

    @Test
    fun ordinaryForbiddenAndSuccessfulResponsesRemainReadable() {
        for (hosted in listOf(false, true)) for (code in listOf(200, 403)) {
            val original = request("https://current.example/work")
            client(original, original, "ordinary source response", hosted, code).newCall(original).execute().use {
                assertEquals(code, it.code)
                assertEquals("ordinary source response", it.body.string())
            }
        }
    }

    @Test
    fun redirectHandoffUsesTheCookieHostAndAgentSeenByTheServer() {
        val solved = AtomicBoolean(false)
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 5_000
        val finalUrl = "http://127.0.0.1:${server.localPort}/challenge"
        val executor = Executors.newSingleThreadExecutor()
        val serving = executor.submit {
            repeat(4) {
                server.accept().use { socket ->
                    socket.soTimeout = 3_000
                    val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val first = input.readLine()
                    val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
                    val output = socket.getOutputStream()
                    if (first == "GET /start HTTP/1.1") {
                        output.write(("HTTP/1.1 302 Found\r\nLocation: $finalUrl\r\n" +
                            "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                    } else {
                        assertEquals("GET /challenge HTTP/1.1", first)
                        assertEquals("source fixture agent", headers.first { it.startsWith("User-Agent:", true) }
                            .substringAfter(':').trim())
                        val hasClearance = headers.any {
                            it.startsWith("Cookie:", true) && it.contains("cf_clearance=fixture")
                        }
                        val body = if (hasClearance) "source content" else "<title>Just a moment...</title>"
                        val bytes = body.toByteArray()
                        output.write(("HTTP/1.1 ${if (hasClearance) "200 OK" else "403 Forbidden"}\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                            .toByteArray(Charsets.ISO_8859_1))
                        output.write(bytes)
                    }
                    output.flush()
                }
            }
        }
        val jar = object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            override fun loadForRequest(url: HttpUrl): List<Cookie> =
                if (solved.get() && url.host == "127.0.0.1") {
                    listOf(Cookie.Builder().hostOnlyDomain(url.host).name("cf_clearance").value("fixture").path("/").build())
                } else emptyList()
        }
        val client = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).cookieJar(jar)
            .callTimeout(5, TimeUnit.SECONDS)
            .addInterceptor(CloudFlareInterceptor())
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", "source fixture agent").build())
            }.build()
        try {
            val original = request("http://localhost:${server.localPort}/start")
            val error = assertThrows(CloudFlareProtectedException::class.java) { client.newCall(original).execute() }
            assertEquals(finalUrl, error.url)
            assertEquals("source fixture agent", error.headers["User-Agent"])
            assertSame(TestMangaSource, error.source)
            // Model the user's successful solve by adding clearance only for the challenged host.
            solved.set(true)
            client.newCall(original).execute().use {
                assertEquals(200, it.code)
                assertEquals("source content", it.body.string())
            }
            serving.get(5, TimeUnit.SECONDS)
        } finally {
            server.close()
            serving.cancel(true)
            executor.shutdownNow()
            executor.awaitTermination(3, TimeUnit.SECONDS)
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    private fun request(url: String): Request = Request.Builder().url(url)
        .tag(MangaSource::class.java, TestMangaSource).build()

    private fun client(original: Request, effective: Request, body: String, hosted: Boolean = false, code: Int = 403) =
        OkHttpClient.Builder()
            .addInterceptor(if (hosted) eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor() else CloudFlareInterceptor())
            .addInterceptor { chain ->
                assertEquals(original.url, chain.request().url)
                Response.Builder().request(effective).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
                    .body(body.toResponseBody()).build()
            }.build()
}
