package org.koitharu.kotatsu.reader.translate

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.preference.PreferenceManager
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.internal.platform.PlatformRegistry
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.details.translation.SynopsisTranslationRequest
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TranslationSplittingIntegrationTest {
    private lateinit var settings: AppSettings
    private val payloads = mutableListOf<JSONObject>()

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication() as Application
        PlatformRegistry.applicationContext = app
        PreferenceManager.getDefaultSharedPreferences(app).edit().clear().commit()
        settings = AppSettings(app).apply {
            translateProvider = TranslateProvider.OPENAI_COMPATIBLE
            translateEndpoint = "https://translation.invalid/v1"
            translateApiKey = "fixture-key"
            translateRpm = 60
            translateSourceLanguage = "en"
            translateTargetLanguage = "ru"
        }
    }

    private fun translator(image: Boolean = false): MultimodalTranslator {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val payload = JSONObject(chain.request().body!!.text())
            payloads += payload
            val content = if (image) """[{"coordinates":[100,100,900,900],"original_text":"Text","translated_text":"Перевод"}]""" else "Полный перевод."
            val response = JSONObject().put("choices", JSONArray().put(JSONObject().put("finish_reason", "stop")
                .put("message", JSONObject().put("content", content))))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response.toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        return MultimodalTranslator(client, settings, GoogleLensTranslator(client, settings))
    }

    @Test fun actualTextCallerUsesCapturedCountAndInvalidatesOnlyChangedSplitCaches() = runBlocking {
        val original = "A sentence for the first half. ".repeat(120)
        settings.translateTextRequests = 1
        val captured = TextTranslationConfig.capture(settings)
        val singleKey = SynopsisTranslationRequest(original, captured).cacheKey()
        settings.translateTextRequests = 3
        val progress = mutableListOf<Int>()
        val translated = translator().translateText(original, captured) { _, total -> progress += total }
        assertEquals(1, payloads.size)
        assertTrue(progress.all { it == 1 })
        assertEquals(original.trim(), payloads.single().getJSONArray("messages").getJSONObject(1).getString("content"))
        assertTrue("Trailing source whitespace is preserved locally", translated.endsWith(" "))
        payloads.clear()
        translator().translateText(original, TextTranslationConfig.capture(settings))
        assertEquals(3, payloads.size)
        assertNotEquals(singleKey, SynopsisTranslationRequest(original, TextTranslationConfig.capture(settings)).cacheKey())
    }

    @Test fun actualImageCallerSendsOneOrChosenPartsAndRemapsTheirCoordinates() = runBlocking {
        val bitmap = Bitmap.createBitmap(120, 400, Bitmap.Config.ARGB_8888)
        try {
            for (count in listOf(1, 3)) {
                payloads.clear()
                settings.translateImageRequests = count
                val totals = mutableListOf<Int>()
                val completed = mutableListOf<Boolean>()
                val translated = translator(image = true).translate(bitmap, "en", "ru", totals::add, completed::add)
                    as PageTranslationResult.Blocks
                assertEquals(count, payloads.size)
                assertEquals(listOf(count), totals)
                assertEquals(List(count) { true }, completed)
                assertEquals(count, translated.blocks.size)
                assertTrue(translated.blocks.zipWithNext().all { (left, right) -> left.rect.top < right.rect.top })
                assertTrue(translated.blocks.all { it.rect.top >= 0 && it.rect.bottom <= 1 })
            }
        } finally { bitmap.recycle() }
    }

    @Test fun imageRequestAndCacheIdentityKeepTheCapturedSettingsAfterLaterEdits() = runBlocking {
        settings.translateImageRequests = 1
        val configuration = PageTranslationConfig.capture(settings)
        val cache = RenderedPageCache(RuntimeEnvironment.getApplication())
        val originalKey = cache.keyFor(5, configuration)
        settings.translateImageRequests = 3
        settings.translateEndpoint = "https://different.invalid/v1"
        settings.translateTargetLanguage = "ar"
        assertEquals(originalKey, cache.keyFor(5, configuration))
        assertNotEquals(originalKey, cache.keyFor(5, settings))
        val changedBackgroundKey = cache.keyFor(5, configuration.cachePrefix, !configuration.overlayBackground,
            configuration.requestedParts)
        assertNotEquals(originalKey, changedBackgroundKey)
        assertNotEquals(cache.keyFor(5, settings), changedBackgroundKey)
        val bitmap = Bitmap.createBitmap(120, 400, Bitmap.Config.ARGB_8888)
        try {
            translator(image = true).translateConfigured(bitmap, configuration)
            assertEquals(1, payloads.size)
            assertTrue(payloads.single().toString().contains("into ru"))
        } finally { bitmap.recycle() }
    }

    @Test fun settingsAreBoundedAndRenderedCacheReflectsTheSelectedImageCount() {
        val cache = RenderedPageCache(RuntimeEnvironment.getApplication())
        val automatic = cache.keyFor(1, settings)
        assertEquals(0, settings.translateTextRequests)
        assertEquals(0, settings.translateImageRequests)
        settings.translateImageRequests = 1
        assertNotEquals(automatic, cache.keyFor(1, settings))
        settings.translateImageRequests = 0
        assertEquals(automatic, cache.keyFor(1, settings))
        settings.translateTextRequests = 99
        assertEquals(20, settings.translateTextRequests)
        settings.translateImageRequests = -1
        assertEquals(0, settings.translateImageRequests)
        PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication()).edit()
            .putInt(AppSettings.KEY_TRANSLATE_TEXT_REQUESTS, 4)
            .putString(AppSettings.KEY_TRANSLATE_IMAGE_REQUESTS, "invalid").commit()
        assertEquals(0, settings.translateTextRequests)
        assertEquals(0, settings.translateImageRequests)
    }

    @Test fun actualGoogleTextCallerHonorsTheChosenCount() = runBlocking {
        val queries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            queries += requireNotNull(chain.request().url.queryParameter("q"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""[[["Полный перевод.","original"]]]""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        settings.translateProvider = TranslateProvider.GOOGLE_LENS
        val translator = MultimodalTranslator(client, settings, GoogleLensTranslator(client, settings))
        val original = "First sentence.\n\nSecond sentence.\n\nLast sentence."
        for (count in listOf(1, 3)) {
            queries.clear()
            settings.translateTextRequests = count
            translator.translateText(original)
            assertEquals(count, queries.size)
            assertEquals(TranslationRequestSplitting.textParts(original, count, google = true)
                .filter { it.translate }.map { it.text }.toSet(), queries.toSet())
        }
    }

    @Test fun actualLensOcrCallerHonorsImageSplittingBeforeAnyTextRequests() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("lensfrontend-pa.googleapis.com", chain.request().url.host)
            calls++
            // A valid empty protobuf response has no recognized text, so no follow-up text calls.
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(byteArrayOf().toResponseBody("application/x-protobuf".toMediaType())).build()
        }.build()
        val translator = GoogleLensTranslator(client, settings)
        val bitmap = Bitmap.createBitmap(120, 400, Bitmap.Config.ARGB_8888)
        try {
            for (count in listOf(1, 3)) {
                calls = 0
                settings.translateImageRequests = count
                val totals = mutableListOf<Int>()
                translator.translate(bitmap, "en", "ru", totals::add) { assertTrue(it) }
                assertEquals(count, calls)
                assertEquals(listOf(count), totals)
            }
        } finally { bitmap.recycle() }
    }

    @Test fun boundedUploadScalingUsesTheExactTileWithoutRecyclingTheSource() {
        val source = Bitmap.createBitmap(120, 400, Bitmap.Config.ARGB_8888)
        try {
            source.eraseColor(Color.BLUE)
            for (y in 200 until 400) for (x in 0 until 120) source.setPixel(x, y, Color.RED)
            assertSame(source, TranslationBitmapRegion.render(source, 0, 400, 120))
            val tile = TranslationBitmapRegion.render(source, 200, 400, 60)
            try {
                assertEquals(60, tile.width)
                assertEquals(100, tile.height)
                assertEquals(Color.RED, tile.getPixel(30, 50))
                assertFalse(source.isRecycled)
                assertEquals(Color.BLUE, source.getPixel(30, 50))
            } finally { tile.recycle() }
        } finally { source.recycle() }
    }

    private fun RequestBody.text() = Buffer().also { writeTo(it) }.readUtf8()
}
