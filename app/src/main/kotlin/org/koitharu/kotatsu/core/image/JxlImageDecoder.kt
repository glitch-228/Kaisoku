package org.koitharu.kotatsu.core.image

import androidx.core.graphics.scale
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import coil3.util.component1
import coil3.util.component2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.koitharu.kotatsu.core.util.ext.isLowRamDevice

internal class JxlImageDecoder(private val result: SourceFetchResult, private val options: Options) : Decoder {
    override suspend fun decode(): DecodeResult = runInterruptible(Dispatchers.IO) {
        result.source.source().inputStream().use { input ->
            JxlDecoder.read(input, options.context.isLowRamDevice()).use { decoded ->
                val bitmap = decoded.bitmap
                val (width, height) = DecodeUtils.computeDstSize(
                    srcWidth = bitmap.width, srcHeight = bitmap.height,
                    targetSize = options.size, scale = options.scale, maxSize = options.maxBitmapSize,
                )
                if (width < bitmap.width || height < bitmap.height) {
                    val ratio = minOf(1.0, width.toDouble() / bitmap.width, height.toDouble() / bitmap.height)
                    val scaled = bitmap.scale(maxOf(1, (bitmap.width * ratio).toInt()), maxOf(1, (bitmap.height * ratio).toInt()))
                    try {
                        ReaderDecodeLimits.checkInterrupted()
                        DecodeResult(scaled.asImage(), true)
                    } catch (error: Throwable) {
                        scaled.recycle()
                        throw error
                    }
                } else DecodeResult(decoded.takeBitmap().asImage(), false)
            }
        }
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? =
            if (BitmapDecoderCompat.isJxl(result.source.source())) JxlImageDecoder(result, options) else null
        override fun equals(other: Any?) = other is Factory
        override fun hashCode() = javaClass.hashCode()
    }
}
