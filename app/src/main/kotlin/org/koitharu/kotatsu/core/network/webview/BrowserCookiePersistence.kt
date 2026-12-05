package org.koitharu.kotatsu.core.network.webview

import android.webkit.CookieManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable

/** Flushes Chromium's cookie store without blocking activity transitions. Requests are coalesced. */
internal class CookiePersistence(scope: CoroutineScope, private val persist: () -> Unit) {
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val mutex = Mutex()

    init {
        scope.launch {
            for (request in requests) runCatchingCancellable { flush() }
        }
    }

    fun request() { requests.trySend(Unit) }
    suspend fun flush() = mutex.withLock { persist() }
}

internal object BrowserCookiePersistence {
    private val persistence by lazy {
        CookiePersistence(CoroutineScope(processLifecycleScope.coroutineContext + Dispatchers.IO)) {
            CookieManager.getInstance().flush()
        }
    }

    fun request() = persistence.request()
    suspend fun flush() = withContext(Dispatchers.IO) { persistence.flush() }
}
