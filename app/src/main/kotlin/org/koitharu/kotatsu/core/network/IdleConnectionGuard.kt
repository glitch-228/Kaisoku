package org.koitharu.kotatsu.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.SystemClock
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.atomic.AtomicLong

/** Owned by the singleton base client. Never interrupt a running call or change its routing. */
internal class IdleConnectionGuard(context: Context, private val pool: ConnectionPool) : Interceptor {
    private val lastSleep = AtomicLong(sleepTime())

    init {
        if (Build.VERSION.SDK_INT >= 24) {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            try {
                manager?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    private var current: Network? = null

                    override fun onAvailable(network: Network) {
                        if (current != null && network != current) pool.evictAll()
                        current = network
                    }

                    override fun onLost(network: Network) {
                        if (network == current) {
                            current = null
                            pool.evictAll()
                        }
                    }
                })
            } catch (_: RuntimeException) {
                // Some devices cap network callbacks. Sleep recovery still works.
            }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val now = sleepTime()
        if (now - lastSleep.getAndSet(now) >= 30_000L) pool.evictAll()
        return chain.proceed(chain.request())
    }

    private fun sleepTime() = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()
}
