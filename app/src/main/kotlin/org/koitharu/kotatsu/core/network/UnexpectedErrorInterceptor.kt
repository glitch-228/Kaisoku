package org.koitharu.kotatsu.core.network

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** OkHttp's asynchronous dispatcher can deliver only IO failures without rethrowing on its worker. */
class UnexpectedErrorInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = try {
        chain.proceed(chain.request())
    } catch (e: IOException) {
        throw e
    } catch (e: RuntimeException) {
        throw IOException(e.message ?: e.javaClass.simpleName, e)
    }
}
