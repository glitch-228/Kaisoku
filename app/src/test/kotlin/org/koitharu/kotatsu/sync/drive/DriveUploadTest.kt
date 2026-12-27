package org.koitharu.kotatsu.sync.drive

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.sync.extended.server.ServerReplicaFixture
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DriveUploadTest {
	@Test fun quotaErrorAndCancellationWhileWaitingForDrive() = runBlocking<Unit> {
		val server = ServerReplicaFixture.create(InetSocketAddress("127.0.0.1", 0))
		val executor = Executors.newCachedThreadPool()
		val received = CompletableDeferred<Unit>()
		val release = CountDownLatch(1)
		server.executor = executor
		server.createContext("/") { exchange ->
			if (exchange.requestURI.path == "/slow") {
				received.complete(Unit)
				release.await(15, TimeUnit.SECONDS)
			} else {
				val body = """{"error":{"code":403,"errors":[{"reason":"storageQuotaExceeded"}]}}""".toByteArray()
				exchange.sendResponseHeaders(403, body.size.toLong())
				exchange.responseBody.use { it.write(body) }
			}
		}
		server.start()
		try {
			val url = "http://127.0.0.1:${server.address.port}"
			val api = GoogleDriveApi(OkHttpClient(), url, url)
			val wrongHost = runCatching { api.queryUpload("fixture", "https://example.invalid/quota", 1024) }
			assertTrue(wrongHost.exceptionOrNull() is IllegalArgumentException)
			val failure = runCatching { api.queryUpload("fixture", "$url/quota", 1024) }.exceptionOrNull()
			assertTrue(failure is DriveApiException && failure.quotaExceeded)
			val upload = launch { api.uploadChunk("fixture", "data.gz", "$url/slow", ByteArray(16), 0, 16) }
			withTimeout(5_000) {
				received.await()
				upload.cancelAndJoin()
			}
			assertTrue(upload.isCancelled)
		} finally {
			release.countDown()
			server.stop()
			executor.shutdown()
		}
	}
}
