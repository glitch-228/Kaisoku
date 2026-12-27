package org.koitharu.kotatsu.sync.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.parsers.util.await
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GoogleDriveApi internal constructor(baseClient: OkHttpClient, private val driveBase: String, private val uploadBase: String) {
    @Inject constructor(@BaseHttpClient client: OkHttpClient) : this(client, DRIVE_BASE, UPLOAD_BASE)

	private val client = baseClient.newBuilder().apply {
		interceptors().clear()
		networkInterceptors().clear()
		cache(null)
		connectTimeout(20, TimeUnit.SECONDS)
		readTimeout(60, TimeUnit.SECONDS)
		writeTimeout(60, TimeUnit.SECONDS)
		callTimeout(150, TimeUnit.SECONDS)
	}.build()
	private val json = Json { ignoreUnknownKeys = true }

	@Serializable
	data class DriveFile(
		@SerialName("id") val id: String,
		@SerialName("name") val name: String? = null,
		@SerialName("modifiedTime") val modifiedTime: String? = null,
		@SerialName("version") val version: String? = null,
		@SerialName("size") val size: String? = null,
		@SerialName("md5Checksum") val md5Checksum: String? = null,
	)

	@Serializable
	data class DriveUser(
		@SerialName("displayName") val displayName: String? = null,
		@SerialName("emailAddress") val emailAddress: String? = null,
		@SerialName("permissionId") val permissionId: String? = null,
	)

	@Serializable
	private data class FileList(
        @SerialName("files") val files: List<DriveFile> = emptyList(),
        @SerialName("nextPageToken") val nextPageToken: String? = null,
    )

	@Serializable
	data class AboutResponse(val user: DriveUser? = null, val storageQuota: StorageQuota? = null)

	@Serializable
	data class StorageQuota(val limit: String? = null, val usage: String? = null) {
		fun availableBytes(): Long? {
			val total = limit?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
			val used = usage?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
			return (total - used).coerceAtLeast(0)
		}
	}

    suspend fun listSyncFiles(token: String): List<DriveFile> {
        val files = mutableListOf<DriveFile>()
        val seen = hashSetOf<String>()
        var page: String? = null
        do {
            val result = executeJson(Request.Builder().url("$driveBase/files".toHttpUrl().newBuilder()
                .addQueryParameter("spaces", "appDataFolder")
                .addQueryParameter("q", "(name = '$SYNC_FILE_NAME' or name contains '$REPLICA_PREFIX') and trashed = false")
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("pageToken", page)
                .addQueryParameter("fields", "nextPageToken,files(id,name,modifiedTime,version,size,md5Checksum)")
                .build()).bearer(token).build(), FileList.serializer())
            files += result.files.filter { it.name == SYNC_FILE_NAME || it.name?.matches(REPLICA_NAME) == true }
            page = result.nextPageToken
            check(page == null || seen.add(page)) { "Google Drive repeated a listing page" }
        } while (page != null)
        return files.distinctBy(DriveFile::id)
    }

	suspend fun getFile(token: String, fileId: String): DriveFile = executeJson(
		Request.Builder()
			.url(
				"$driveBase/files/$fileId".toHttpUrl().newBuilder()
					.addQueryParameter("fields", "id,name,modifiedTime,version,size,md5Checksum")
					.build(),
		)
			.bearer(token)
			.build(),
		DriveFile.serializer(),
	)

	suspend fun getAbout(token: String): AboutResponse = executeJson(
		Request.Builder()
			.url("$driveBase/about?fields=user,storageQuota(limit,usage)")
			.bearer(token)
			.build(),
		AboutResponse.serializer(),
	)

	suspend fun openDownload(token: String, fileId: String, offset: Long): Response = withContext(Dispatchers.IO) {
		val request = Request.Builder()
			.url("$driveBase/files/$fileId?alt=media")
			.bearer(token)
			.apply { if (offset > 0L) header("Range", "bytes=$offset-") }
			.build()
		newCall(request).await().also { response ->
			if (response.code !in setOf(200, 206)) {
				throw response.use { it.toException() }
			}
		}
	}

	@Serializable
	private data class GeneratedIds(val space: String, val ids: List<String>)

	internal suspend fun generateId(token: String): String {
		val result = executeJson(Request.Builder()
			.url("$driveBase/files/generateIds?space=appDataFolder&count=1&type=files")
			.bearer(token).build(), GeneratedIds.serializer())
		check(result.space == "appDataFolder")
		return result.ids.single().also { check(it.matches(Regex("[A-Za-z0-9_-]{1,256}"))) }
	}

	suspend fun beginResumableUpload(
		token: String,
		fileId: String?,
		length: Long,
		fileName: String = SYNC_FILE_NAME,
		createId: String? = null,
		declareLength: Boolean = true,
	): String = withContext(Dispatchers.IO) {
		val request = uploadRequest(token, fileId, fileName, createId, "resumable")
			.header("X-Upload-Content-Type", mediaType(fileName))
			.apply { if (declareLength) header("X-Upload-Content-Length", length.toString()) }
			.build()
		newCall(request).await().use { response ->
			if (!response.isSuccessful) throw response.toException()
			checkedSession(response.header("Location") ?: throw DriveApiException(response.code, "Missing upload URL"))
		}
	}

	internal suspend fun uploadDirect(
		token: String, fileId: String?, payload: File, fileName: String, createId: String?,
	) = withContext(Dispatchers.IO) {
		val request = uploadRequest(token, fileId, fileName, createId, "multipart", payload).build()
		newCall(request).await().use { response ->
			if (!response.isSuccessful) throw response.toException()
		}
	}

	private fun uploadRequest(
		token: String, fileId: String?, fileName: String, createId: String?, type: String, payload: File? = null,
	): Request.Builder {
		val metadata = if (fileId == null) {
			json.encodeToString(JsonObject.serializer(), JsonObject(mapOf(
				"id" to JsonPrimitive(checkNotNull(createId)),
				"name" to JsonPrimitive(fileName), "parents" to JsonArray(listOf(JsonPrimitive("appDataFolder"))),
			)))
		} else {
			"{}"
		}
		val path = fileId?.let { "/$it" }.orEmpty()
		val description = metadata.toRequestBody(JSON_MEDIA_TYPE)
		val body = if (payload == null) description else DriveTransferPolicy.multipart(
			description, payload.asRequestBody(mediaType(fileName).toMediaType()),
		)
		return Request.Builder().url("$uploadBase/files$path?uploadType=$type").bearer(token)
			.method(if (fileId == null) "POST" else "PATCH", body)
	}

	private fun mediaType(name: String) = if (name.endsWith(".gz")) "application/gzip" else "application/json"

	private fun checkedSession(sessionUrl: String): String {
		val base = uploadBase.toHttpUrl()
		val session = sessionUrl.toHttpUrl()
		require(session.scheme == base.scheme && session.host == base.host && session.port == base.port &&
			session.encodedPath.startsWith(base.encodedPath.trimEnd('/') + "/") && session.username.isEmpty() && session.password.isEmpty())
		return session.toString()
	}

	suspend fun queryUpload(token: String, sessionUrl: String, length: Long): DriveUploadResponse = withContext(Dispatchers.IO) {
		val request = Request.Builder()
			.url(checkedSession(sessionUrl))
			.bearer(token)
			.header("Content-Range", "bytes */$length")
			.put(ByteArray(0).toRequestBody(JSON_MEDIA_TYPE))
			.build()
		newCall(request).await().use(::parseUploadResponse)
	}

	suspend fun uploadChunk(
		token: String,
		fileName: String,
		sessionUrl: String,
		bytes: ByteArray,
		offset: Long,
		length: Long,
	): DriveUploadResponse = withContext(Dispatchers.IO) {
		val end = offset + bytes.size - 1
		val request = Request.Builder()
			.url(checkedSession(sessionUrl))
			.bearer(token)
			.header("Content-Range", "bytes $offset-$end/$length")
			.put(bytes.toRequestBody(mediaType(fileName).toMediaType()))
			.build()
		newCall(request).await().use(::parseUploadResponse)
	}

	suspend fun deleteFile(token: String, fileId: String) = withContext(Dispatchers.IO) {
		newCall(Request.Builder().url("$driveBase/files/$fileId").bearer(token).delete().build()).await().use {
			if (!it.isSuccessful && it.code != 404) throw it.toException()
		}
	}

	private fun parseUploadResponse(response: Response): DriveUploadResponse {
		if (response.code == 308) {
			val acknowledged = DriveTransferPolicy.acknowledgedOffset(response.header("Range"))
			return DriveUploadResponse(acknowledged, complete = false, file = null)
		}
		if (!response.isSuccessful) throw response.toException()
		val body = response.body.string()
		val file = body.takeIf(String::isNotBlank)?.let { json.decodeFromString(DriveFile.serializer(), it) }
		return DriveUploadResponse(file?.size?.toLongOrNull() ?: Long.MAX_VALUE, complete = true, file = file)
	}

	private suspend fun <T> executeJson(
		request: Request,
		serializer: kotlinx.serialization.KSerializer<T>,
	): T = withContext(Dispatchers.IO) {
		newCall(request).await().use { response ->
			if (!response.isSuccessful) throw response.toException()
			json.decodeFromString(serializer, response.body.string())
		}
	}

	private fun newCall(request: Request): okhttp3.Call {
		DriveRunStats.current.get()?.let {
			it.guard()
			it.requests++
			if (request.method == "PUT" || request.url.queryParameter("uploadType") == "multipart") it.uploaded += request.body?.contentLength() ?: 0L
		}
		return client.newCall(request)
	}

	private fun Request.Builder.bearer(token: String) = header("Authorization", "Bearer $token")

	private fun Response.toException() = DriveApiException(code, peekBody(16_384L).string(), header("Retry-After"),
		when {
			request.url.encodedPath.endsWith("/about") -> "about"
			request.url.encodedPath.endsWith("/generateIds") -> "allocate"
			request.method != "GET" -> "upload"
			request.url.queryParameter("alt") == "media" -> "download"
			request.url.encodedPath.endsWith("/files") -> "list"
			else -> "metadata"
		})

	data class DriveUploadResponse(val nextOffset: Long, val complete: Boolean, val file: DriveFile?)

	companion object {
		const val SYNC_FILE_NAME = "kaisoku_sync.json"
        const val REPLICA_PREFIX = "kaisoku_replica_"
        private val REPLICA_NAME = Regex("kaisoku_replica_[a-zA-Z0-9-]+\\.json\\.gz")
        fun replicaName(deviceId: String) = "$REPLICA_PREFIX$deviceId.json.gz"
		private const val DRIVE_BASE = "https://www.googleapis.com/drive/v3"
		private const val UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"
		private val JSON_MEDIA_TYPE = "application/json".toMediaType()
	}
}
