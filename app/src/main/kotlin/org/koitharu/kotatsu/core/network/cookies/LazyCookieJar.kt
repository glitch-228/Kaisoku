package org.koitharu.kotatsu.core.network.cookies

import androidx.core.util.Predicate
import okhttp3.Cookie
import okhttp3.HttpUrl

/** Do not start Chromium merely because an HTTP client is injected. Preserve the first caller's thread. */
internal class LazyCookieJar(factory: () -> MutableCookieJar) : MutableCookieJar {
    private val delegate by lazy(LazyThreadSafetyMode.SYNCHRONIZED, factory)

    override fun loadForRequest(url: HttpUrl) = delegate.loadForRequest(url)
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isNotEmpty()) {
            delegate.saveFromResponse(url, cookies)
            org.koitharu.kotatsu.core.cache.MemoryContentCache.Accounts.changed()
        }
    }
    override fun removeCookies(url: HttpUrl, predicate: Predicate<Cookie>?) = delegate.removeCookies(url, predicate).also { org.koitharu.kotatsu.core.cache.MemoryContentCache.Accounts.changed() }
    override suspend fun clear() = delegate.clear().also { org.koitharu.kotatsu.core.cache.MemoryContentCache.Accounts.changed() }
}
