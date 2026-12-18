package org.koitharu.kotatsu.core.network.cookies

import androidx.core.util.Predicate
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LazyCookieJarTest {
    private val url = "https://example.org/".toHttpUrl()
    private val cookie = Cookie.Builder().name("session").value("kept").domain(url.host).build()

    @Test fun constructionAndEmptyResponsesDoNotInitializeWebView() {
        var initialized = false
        val jar = LazyCookieJar { initialized = true; FakeJar() }
        jar.saveFromResponse(url, emptyList())
        assertFalse(initialized)
    }

    @Test fun concurrentFirstRequestsShareOneJar() {
        val count = AtomicInteger()
        val backend = FakeJar()
        val jar = LazyCookieJar { count.incrementAndGet(); backend }
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 24).map { pool.submit<List<Cookie>> { start.await(); jar.loadForRequest(url) } }
            start.countDown()
            tasks.forEach { assertEquals(emptyList<Cookie>(), it.get(5, TimeUnit.SECONDS)) }
            assertEquals(1, count.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun cookiesRemovalAndClearUseTheSameBackendAndCallingThread() = runBlocking {
        val owner = Thread.currentThread()
        val backend = FakeJar()
        val jar = LazyCookieJar { assertSame(owner, Thread.currentThread()); backend }
        jar.saveFromResponse(url, listOf(cookie))
        assertEquals(listOf(cookie), jar.loadForRequest(url))
        jar.removeCookies(url, Predicate { it.name == "session" })
        assertTrue(jar.loadForRequest(url).isEmpty())
        jar.saveFromResponse(url, listOf(cookie))
        assertTrue(jar.clear())
        assertSame(owner, backend.clearThread)
        assertTrue(jar.loadForRequest(url).isEmpty())
    }

    private class FakeJar : MutableCookieJar {
        var cookies = emptyList<Cookie>()
        var clearThread: Thread? = null
        override fun loadForRequest(url: HttpUrl) = cookies
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { this.cookies = cookies }
        override fun removeCookies(url: HttpUrl, predicate: Predicate<Cookie>?) {
            cookies = cookies.filterNot { predicate?.test(it) ?: true }
        }
        override suspend fun clear(): Boolean { clearThread = Thread.currentThread(); cookies = emptyList(); return true }
    }
}
