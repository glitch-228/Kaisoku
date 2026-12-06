package org.koitharu.kotatsu.backups.data

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.backups.domain.RestorePerformanceReport
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RestorePerformanceStore @Inject constructor(@ApplicationContext context: Context) {

	private val file = AtomicFile(File(context.cacheDir, "backup-restore-performance.json"))
	private val mutex = Mutex()
	private val json = Json { ignoreUnknownKeys = true }

	suspend fun read(): RestorePerformanceReport? = withContext(Dispatchers.IO) {
		mutex.withLock {
			val bytes = try {
				file.readFully()
			} catch (_: FileNotFoundException) {
				return@withLock null
			}
			json.decodeFromString(RestorePerformanceReport.serializer(), bytes.decodeToString())
		}
	}

	suspend fun write(report: RestorePerformanceReport) = withContext(Dispatchers.IO) {
		mutex.withLock {
			val bytes = json.encodeToString(RestorePerformanceReport.serializer(), report).encodeToByteArray()
			val output = file.startWrite()
			try {
				output.write(bytes)
				file.finishWrite(output)
			} catch (error: Throwable) {
				file.failWrite(output)
				throw error
			}
		}
	}
}
