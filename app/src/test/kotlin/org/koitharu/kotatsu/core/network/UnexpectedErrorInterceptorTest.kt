package org.koitharu.kotatsu.core.network

import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class UnexpectedErrorInterceptorTest {
    @Test fun malformedSourceHeadersBecomeAnAsyncFailureWithTheirCause() {
        val error = IllegalArgumentException("Unexpected character in header")
        val client = OkHttpClient.Builder().addInterceptor(UnexpectedErrorInterceptor())
            .addInterceptor { throw error }.build()
        val received = AtomicReference<IOException>()
        val done = CountDownLatch(1)
        try {
            client.newCall(Request.Builder().url("https://fixture.invalid/").build()).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { received.set(e); done.countDown() }
                override fun onResponse(call: Call, response: Response) { response.close(); done.countDown() }
            })
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertSame(error, received.get()?.cause)
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }

    @Test fun networkErrorsKeepTheirOriginalIdentityAndCancellation() {
        val error = IOException("Canceled")
        val client = OkHttpClient.Builder().addInterceptor(UnexpectedErrorInterceptor())
            .addInterceptor { throw error }.build()
        try {
            val actual = assertThrows(IOException::class.java) {
                client.newCall(Request.Builder().url("https://fixture.invalid/").build()).execute()
            }
            assertSame(error, actual)
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }
}
