package org.koitharu.kotatsu.core.util

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Stage, validate and atomically replace an executable. A failed operation retains the original inode. */
internal object AtomicCodeFile {
    @Synchronized fun replace(target: File, input: InputStream, maximumBytes: Long,
        validate: (File) -> Unit = {}) {
        input.use { stream ->
            val parent = target.parentFile ?: throw IOException("Missing executable directory")
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create executable directory")
            val temporary = File.createTempFile(".source-code-", ".staging", parent)
            try {
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var size = 0L
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Source installation cancelled")
                        val count = stream.read(buffer)
                        if (count < 0) break
                        size += count
                        if (count == 0 || size > maximumBytes) throw IOException("Source code exceeds its size limit")
                        output.write(buffer, 0, count)
                    }
                    if (size == 0L) throw IOException("Source code is empty")
                    output.fd.sync()
                }
                validate(temporary)
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Source installation cancelled")
                if (!temporary.setReadOnly()) throw IOException("Cannot protect installed source code")
                // Android's same-directory rename is atomic and works on every supported SDK.
                if (!temporary.renameTo(target)) throw IOException("Cannot publish staged source code")
            } finally { temporary.delete() }
        }
    }
}
