package org.koitharu.kotatsu.scrobbling.common.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Response
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class TrackerHttpException(val code: Int, val retryAfterMillis: Long = 0L, detail: String = "") :
    IOException(if (code == 429) "Too many requests. Retry in ${(retryAfterMillis + 999) / 1000} seconds."
        else "Tracker HTTP $code${detail.takeIf(String::isNotBlank)?.let { ": $it" }.orEmpty()}")

/** Shared across library, search and progress calls for one service. */
class TrackerRequestGate(
    private val spacingMillis: Long,
    private val bulkSpacingMillis: Long = maxOf(spacingMillis, 1_500L),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private var nextRequestAt = 0L
    private var remaining: Int? = null
    private var reserve = 2
    private var budgetResetAt = 0L

    suspend fun <T> execute(block: suspend () -> T): T = mutex.withLock {
        val bulk = currentCoroutineContext()[TrackerBulkRequest.Key] != null
        if (bulk && nowMillis() < budgetResetAt && remaining?.let { it <= reserve } == true) {
            throw TrackerHttpException(429, budgetResetAt - nowMillis())
        }
        delay((nextRequestAt - nowMillis()).coerceAtLeast(0L))
        nextRequestAt = nowMillis() + if (bulk) bulkSpacingMillis else spacingMillis
        if (nowMillis() < budgetResetAt) remaining = remaining?.minus(1)?.coerceAtLeast(0)
        block()
    }

    fun update(response: Response) {
        val now = nowMillis()
        val retry = retryDelay(response.header("Retry-After"), now)
        if (response.code == 429) nextRequestAt = maxOf(nextRequestAt, now + (retry ?: 60_000L))
        // Prefer live network headers over a cached quota snapshot.
        if (response.cacheResponse != null && response.networkResponse == null) return
        val headers = response.networkResponse?.headers ?: response.headers
        val available = (headers["X-RateLimit-Remaining"] ?: headers["RateLimit-Remaining"])
            ?.toIntOrNull()?.takeIf { it >= 0 } ?: return
        val limit = (headers["X-RateLimit-Limit"] ?: headers["RateLimit-Limit"])
            ?.toIntOrNull()?.takeIf { it > 0 }
        val rawReset = (headers["X-RateLimit-Reset"] ?: headers["RateLimit-Reset"])?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it >= 0 }
        val serverNow = headers["Date"]?.let { value ->
            runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                .getOrNull()
        } ?: now
        val resetDelay = when {
            rawReset == null -> 60_000L
            rawReset >= 1_000_000_000_000 -> (rawReset - serverNow).toLong()
            rawReset >= 1_000_000_000 -> (rawReset * 1000 - serverNow).toLong()
            else -> (rawReset * 1000).toLong()
        }.coerceIn(0L, 3_600_000L)
        remaining = available
        reserve = ((limit ?: 20) / 10).coerceIn(2, 10)
        budgetResetAt = now + resetDelay
        if (available == 0) nextRequestAt = maxOf(nextRequestAt, budgetResetAt)
    }

    internal fun retryDelay(value: String?, now: Long): Long? = value?.let {
        it.toLongOrNull()?.coerceIn(0L, 86_400L)?.times(1000) ?: runCatching {
            (ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now)
                .coerceIn(0L, 86_400_000L)
        }.getOrNull()
    }
}

/** Request-local bulk classification leaves interactive callers outside proactive quota pauses. */
internal object TrackerBulkRequest : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<TrackerBulkRequest>
}

internal suspend fun <T> withBulkTrackerRequest(block: suspend () -> T): T =
    withContext(TrackerBulkRequest) { block() }
