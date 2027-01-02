package org.koitharu.kotatsu.reader.translate

import org.koitharu.kotatsu.core.prefs.AppSettings

/** One page's immutable request and rendering settings. Credentials never enter [toString]. */
class PageTranslationConfig private constructor(
    internal val text: TextTranslationConfig,
    internal val requestedParts: Int,
    internal val overlayBackground: Boolean,
    internal val cachePrefix: String,
) {
    companion object {
        fun capture(
            settings: AppSettings,
            source: String = settings.translateSourceLanguage,
            target: String = settings.translateTargetLanguage,
        ): PageTranslationConfig {
            val parts = settings.translateImageRequests
            val background = settings.translateOverlayBackground
            val text = TextTranslationConfig.capture(settings, source, target)
            // Retain the old automatic-cache identity, including its raw configured model.
            val identity = buildString {
                append(text.provider.name).append('|')
                append(settings.translateEndpoint.trim()).append('|')
                append(settings.translateModel.trim()).append('|')
                append(source).append('|').append(target).append('|')
            }
            return PageTranslationConfig(text, parts, background, identity)
        }
    }
}
