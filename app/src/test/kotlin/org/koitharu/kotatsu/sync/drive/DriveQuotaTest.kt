package org.koitharu.kotatsu.sync.drive

import org.junit.Assert.*
import org.junit.Test

class DriveQuotaTest {
	@Test fun googleDetailsAreClassifiedAndRawBodyIsExcludedFromDiagnostics() {
		val body = """{"error":{"details":[{"reason":"SERVICE_DISABLED"}],"message":"private response"}}"""
		val stats = DriveRunStats {}
		stats.lastFailure = DriveApiException(403, body, operation = "list")
		assertEquals(DriveApiException.Reason.SETUP, stats.lastFailure?.reason)
		val report = stats.report("incomplete", 0)
		assertTrue(report.contains("operation=list HTTP=403 reason=SETUP"))
		assertFalse(report.contains("private response"))
		assertTrue(DriveApiException(403, body.replace("SERVICE_DISABLED", "RATE_LIMIT_EXCEEDED")).retryable)
	}

	@Test fun googleReasonsAndRetryDeadlines() {
		fun error(reason: String) = DriveApiException(403, """{"error":{"errors":[{"reason":"$reason"}]}}""")
		for (reason in listOf("rateLimitExceeded", "userRateLimitExceeded")) {
			assertTrue(error(reason).retryable)
			assertFalse(error(reason).message.orEmpty().contains(reason))
		}
		assertTrue(DriveApiException(429, "").retryable)
		assertFalse(error("dailyLimitExceeded").retryable)
		assertEquals(DriveApiException.Reason.POLICY, error("domainPolicy").reason)
		assertEquals(DriveApiException.Reason.PERMISSION, error("insufficientPermissions").reason)
		assertEquals(DriveApiException.Reason.SIZE, DriveApiException(413, "").reason)
		assertEquals(62000L, DriveApiException.retryDeadline("60", 2000L))
		assertEquals(60000L, DriveApiException.retryDeadline("Thu, 01 Jan 1970 00:01:00 GMT", 0))
		assertNull(DriveApiException.retryDeadline("-1", 0))
		assertNull(DriveApiException.retryDeadline(Long.MAX_VALUE.toString(), 0))
	}

	@Test fun onlyStorageErrorsAreTreatedAsQuotaFailures() {
		val body = """{"error":{"code":403,"errors":[{"reason":"storageQuotaExceeded"}]}}"""
		assertTrue(DriveApiException(403, body).quotaExceeded)
		assertFalse(DriveApiException(403, body.replace("storageQuotaExceeded", "rateLimitExceeded")).quotaExceeded)
		assertFalse(DriveApiException(403, "storageQuotaExceeded").quotaExceeded)
		assertFalse(DriveApiException(401, body).quotaExceeded)
	}
	@Test fun quotaUsesTotalGoogleUsageAndHandlesUnknownLimits() {
		assertEquals(5_000_000_000L, GoogleDriveApi.StorageQuota("15000000000", "10000000000").availableBytes())
		assertEquals(0L, GoogleDriveApi.StorageQuota("1", "2").availableBytes())
		assertNull(GoogleDriveApi.StorageQuota(null, "123").availableBytes())
		assertNull(GoogleDriveApi.StorageQuota("123", "unknown").availableBytes())
	}
}
