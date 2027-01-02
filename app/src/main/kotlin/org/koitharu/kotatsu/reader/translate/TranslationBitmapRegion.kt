package org.koitharu.kotatsu.reader.translate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

/** Scale directly into the bounded upload bitmap, without copying a full-resolution tall tile first. */
internal object TranslationBitmapRegion {
    fun render(source: Bitmap, y0: Int, y1: Int, targetWidth: Int): Bitmap {
        require(y0 >= 0 && y1 <= source.height && y1 > y0)
        val size = TranslationRequestSplitting.imageSize(source.width, y1 - y0, targetWidth)
        if (y0 == 0 && y1 == source.height && size.width == source.width && size.height == source.height) return source
        val result = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(result).drawBitmap(
                source, Rect(0, y0, source.width, y1), Rect(0, 0, size.width, size.height),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            return result
        } catch (error: Throwable) {
            result.recycle()
            throw error
        }
    }
}
