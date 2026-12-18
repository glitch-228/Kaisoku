package org.koitharu.kotatsu.core.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import org.koitharu.kotatsu.local.data.input.PdfPages
import java.io.File
import kotlin.math.roundToInt

/**
 * Draws the page viewer's tiles of a PDF page straight from the file, at [PdfPages.virtualSize].
 * Zoomed tiles are rendered independently through the platform PDF renderer.
 */
class PdfRegionDecoder : ImageRegionDecoder {

    @Volatile
    private var target: Pair<File, Int>? = null
    private var scale = 1f

    override fun init(context: Context, uri: Uri): Point {
        val (file, index) = PdfPages.parseUri(uri)
        val size = PdfPages.pageSize(file, index)
        scale = PdfPages.virtualScale(size)
        target = file to index
        return PdfPages.virtualSize(size)
    }

    override fun init(context: Context, source: ImageSource): Point =
        init(context, requireNotNull((source as? ImageSource.Uri)?.uri) { "Not a pdf page: $source" })

    override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap {
        require(sampleSize > 0 && !sRect.isEmpty) { "Invalid PDF tile" }
        val (file, index) = checkNotNull(target) { "PdfRegionDecoder has been recycled" }
        // A large GPU texture limit can make the base layer a single, page-sized tile.
        // The viewer maps the actual bitmap back to sRect. Scale its origin and size together
        // so zoomed regions still line up with the page, without allocating a full virtual page.
        val ratio = minOf(1f / sampleSize, PdfPages.IMAGE_LONG_SIDE.toFloat() / maxOf(sRect.width(), sRect.height()))
        return PdfPages.renderRegion(
            file = file,
            index = index,
            scale = scale * ratio,
            left = sRect.left * ratio,
            top = sRect.top * ratio,
            width = (sRect.width() * ratio).roundToInt().coerceAtLeast(1),
            height = (sRect.height() * ratio).roundToInt().coerceAtLeast(1),
        )
    }

    override val isReady: Boolean
        get() = target != null

    override fun recycle() {
        target = null
    }

    companion object {

        /** The whole page, [sampleSize] times smaller than the size the reader shows it at. */
        fun decodeWhole(uri: Uri, sampleSize: Int): Bitmap {
            require(sampleSize > 0) { "Invalid PDF sample size" }
            val (file, index) = PdfPages.parseUri(uri)
            val size = PdfPages.virtualSize(file, index)
            val bound = minOf(1f, 2048f / maxOf(size.x, size.y))
            return PdfPages.render(file, index, (size.x * bound / sampleSize).toInt().coerceAtLeast(1),
                (size.y * bound / sampleSize).toInt().coerceAtLeast(1))
        }
    }
}
