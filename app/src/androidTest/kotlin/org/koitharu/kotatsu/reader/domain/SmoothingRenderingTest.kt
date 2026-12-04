package org.koitharu.kotatsu.reader.domain

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.media.ImageReader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class SmoothingRenderingTest {
    @Test fun smoothingReducesNoiseAndPreservesHighContrastLettering() {
        val source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val output = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val images = ImageReader.newInstance(64, 64, PixelFormat.RGBA_8888, 1)
        val renderer = HardwareRenderer()
        val node = RenderNode("smoothing-acceptance")
        try {
            for (y in 0 until 64) for (x in 0 until 64) {
                val value = if (x in 10..13 && y in 10..50) 0 else if (x > 32) 125 + (x + y) % 2 * 6 else 255
                source.setPixel(x, y, Color.rgb(value, value, value))
            }
            val shader = RuntimeShader(UpscaleEffect.SMOOTHING_AGSL)
            shader.setFloatUniform("px", 1f)
            shader.setInputShader("src", BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            node.setPosition(0, 0, 64, 64)
            val canvas = node.beginRecording(64, 64)
            try { canvas.drawRect(0f, 0f, 64f, 64f, Paint().apply { this.shader = shader }) }
            finally { node.endRecording() }
            renderer.setSurface(images.surface)
            renderer.setContentRoot(node)
            renderer.setLightSourceGeometry(0f, 0f, 0f, 0f)
            renderer.setLightSourceAlpha(0f, 0f)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val image = checkNotNull(images.acquireNextImage()) { "No rendered shader output" }
            try {
                val plane = image.planes.single()
                val bytes = plane.buffer
                val start = bytes.position()
                for (y in 0 until 64) for (x in 0 until 64) {
                    val offset = start + y * plane.rowStride + x * plane.pixelStride
                    fun component(at: Int) = bytes.get(offset + at).toInt() and 255
                    output.setPixel(x, y, Color.argb(component(3), component(0), component(1), component(2)))
                }
            } finally { image.close() }
            assertTrue(Color.red(output.getPixel(11, 30)) < 10)
            assertTrue(Color.red(output.getPixel(14, 30)) > 245)
            val before = kotlin.math.abs(Color.red(source.getPixel(40, 30)) - Color.red(source.getPixel(41, 30)))
            val after = kotlin.math.abs(Color.red(output.getPixel(40, 30)) - Color.red(output.getPixel(41, 30)))
            assertTrue(after < before)
        } finally {
            renderer.destroy()
            node.discardDisplayList()
            images.close()
            source.recycle()
            output.recycle()
        }
    }
}
