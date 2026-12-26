package org.koitharu.kotatsu.sync.drive

import org.json.JSONObject
import org.koitharu.kotatsu.R
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

// Never propagate the raw response to settings, work history or crash reports.
class DriveApiException(val code: Int, body: String, retryAfter: String? = null, internal val operation: String = "Drive") : IOException("Drive HTTP $code") {
	internal enum class Reason {
		STORAGE, RATE, DAILY, SIGN_IN, POLICY, PERMISSION, SETUP, SIZE, OTHER
	}

	internal val reason = when (code) {
		401 -> Reason.SIGN_IN
		413 -> Reason.SIZE
		429 -> Reason.RATE
		507 -> Reason.STORAGE
		403 -> forbiddenReason(body)
		else -> Reason.OTHER
	}
	val quotaExceeded get() = reason == Reason.STORAGE
	internal val retryable = reason == Reason.RATE ||
		(reason == Reason.OTHER && DriveTransferPolicy.isRetryableHttp(code))
	internal val retryAt = retryAfter?.let { retryDeadline(it, System.currentTimeMillis()) }

	internal val messageId get() = when (reason) {
		Reason.STORAGE -> R.string.drive_quota_error
		Reason.RATE -> R.string.drive_rate_limit
		Reason.DAILY -> R.string.drive_project_limit
		Reason.POLICY -> R.string.drive_domain_policy
		Reason.PERMISSION -> R.string.drive_forbidden
		Reason.SIGN_IN -> R.string.drive_authorization_required
		Reason.SETUP -> R.string.drive_setup
		Reason.SIZE -> R.string.drive_request_too_large
		Reason.OTHER -> R.string.drive_request_failed
	}

	companion object {
		private fun forbiddenReason(body: String): Reason {
			val error = runCatching { JSONObject(body.take(16384)).optJSONObject("error") }.getOrNull()
				?: return Reason.OTHER
			for (field in listOf("errors", "details")) {
				val errors = error.optJSONArray(field) ?: continue
				for (i in 0 until errors.length()) {
					return when (errors.optJSONObject(i)?.optString("reason")) {
						"storageQuotaExceeded" -> Reason.STORAGE
						"rateLimitExceeded", "userRateLimitExceeded", "RATE_LIMIT_EXCEEDED" -> Reason.RATE
						"dailyLimitExceeded", "dailyLimitExceededUnreg" -> Reason.DAILY
						"domainPolicy" -> Reason.POLICY
						"accessNotConfigured", "SERVICE_DISABLED" -> Reason.SETUP
						"forbidden", "insufficientPermissions", "insufficientFilePermissions", "appNotAuthorizedToFile" -> Reason.PERMISSION
						else -> continue
					}
				}
			}
			return Reason.OTHER
		}

		internal fun retryDeadline(value: String, now: Long): Long? {
			value.trim().toLongOrNull()?.let { seconds ->
				return if (seconds in 0..(Long.MAX_VALUE - now) / 1000) now + seconds * 1000 else null
			}
			return runCatching {
				SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { isLenient = false }
					.parse(value)?.time?.takeIf { it > now }
			}.getOrNull()
		}
	}
}
