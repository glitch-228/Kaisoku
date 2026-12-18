package org.koitharu.kotatsu.local.data.output

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.local.data.input.PdfOutline
import org.koitharu.kotatsu.local.data.input.PdfPages
import java.io.ByteArrayOutputStream
import java.io.File

/** Does not change the PDF or publish an incomplete output file. */
object PdfToEpubConverter {
    suspend fun convert(file: File, output: File, title: String, authors: Set<String>): Boolean = withContext(Dispatchers.IO) {
        check(PdfPages.isTextSupported) { "PDF text extraction is unavailable" }
        val context = currentCoroutineContext()
        val count = PdfPages.count(file)
        require(count <= 5_000) { "Too many PDF pages to export" }
        val headings = PdfOutline.read(file).associate { it.pageIndex to it.title }
        require(output.createNewFile()) { "Export target already exists" }
        var hasText = false
        var completed = false
        try {
            output.outputStream().use { stream ->
                ReflowEpubWriter.write(stream, title, authors, count, context::ensureActive) { index ->
                    context.ensureActive()
                    val text = PdfPages.selectAll(file, index)?.text.orEmpty()
                    require(text.length <= 2 * 1024 * 1024) { "PDF page text is too large" }
                    val readable = text.any(Char::isLetter)
                    hasText = hasText || readable
                    val illustration = if (readable) null else {
                        val bitmap = PdfPages.render(file, index, 1080, 1620)
                        try {
                            ByteArrayOutputStream().use { bytes ->
                                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, bytes))
                                bytes.toByteArray()
                            }
                        } finally { bitmap.recycle() }
                    }
                    ReflowEpubWriter.Page(headings[index] ?: "${index + 1}",
                        if (readable) reflowPdfText(text) else "", illustration)
                }
            }
            completed = hasText
            hasText
        } finally {
            if (!completed) output.delete() // The caller supplies its own newly created temporary file.
        }
    }
}
