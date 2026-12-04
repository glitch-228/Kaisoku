package org.koitharu.kotatsu.core.parser

import android.content.Context
import android.net.Uri
import androidx.annotation.WorkerThread
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

object PluginFileLoader {

	private const val DIR_NAME = "plugins"
	private const val PARTIAL_SUFFIX = ".partial"

	fun pluginsDir(context: Context): File =
		File(context.filesDir, DIR_NAME).also { it.mkdirs() }

	@WorkerThread
	@Throws(IOException::class)
	fun copyFromUri(context: Context, uri: Uri, destJar: File) {
		val input = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
		copyFromStream(destJar, input)
	}

	@WorkerThread
	@Throws(IOException::class)
	fun copyFromStream(destJar: File, input: InputStream) = copyFromStream(destJar, input) { true }

    internal fun copyFromStream(destJar: File, input: InputStream, canCommit: () -> Boolean) {
        org.koitharu.kotatsu.core.util.AtomicCodeFile.replace(destJar, input, 64L * 1024 * 1024) {
            java.util.zip.ZipFile(it).use { zip ->
                require(zip.entries().asSequence().any { entry -> !entry.isDirectory && entry.name.matches(Regex("classes(?:[2-9][0-9]*)?\\.dex")) }) {
                    "Plugin archive contains no Android executable code"
                }
            }
            check(canCommit()) { "Plugin update was disabled or its origin changed" }
        }

	}
}
