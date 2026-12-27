package org.koitharu.kotatsu.sync.drive

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody

internal object DriveTransferPolicy {

	fun canRecover(available: Long?, size: Long): Boolean =
		available != null && size > 0 && available >= size

	const val DIRECT_LIMIT = 5_000_000L

	fun multipart(metadata: RequestBody, media: RequestBody): MultipartBody {
		require(media.contentLength() in 1..DIRECT_LIMIT)
		return MultipartBody.Builder().setType("multipart/related".toMediaType())
			.addPart(metadata).addPart(media).build()
	}

	fun acknowledgedOffset(range: String?): Long = range
		?.substringAfterLast('-')
		?.toLongOrNull()
		?.plus(1)
		?: 0L

	fun contentRangeStart(contentRange: String?): Long? = contentRange
		?.substringAfter("bytes ")
		?.substringBefore('-')
		?.toLongOrNull()

	fun isRetryableHttp(code: Int): Boolean = code == 408 || code == 429 || code >= 500
}
