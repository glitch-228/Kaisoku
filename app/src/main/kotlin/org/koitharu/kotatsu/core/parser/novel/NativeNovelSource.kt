@file:OptIn(org.koitharu.kotatsu.parsers.InternalParsersApi::class)

package org.koitharu.kotatsu.core.parser.novel

import org.koitharu.kotatsu.parsers.model.MangaSource

/** App-owned identities do not collide with parser JAR or extension names. */
data class NativeNovelSource private constructor(
    val key: String,
    val title: String,
    val domain: String,
    val defaultUrl: String,
) : MangaSource {
    override val name: String get() = PREFIX + key
    val locale: String get() = "en"

    companion object {
        const val PREFIX = "native-novel:"
        val NOVELROLL = NativeNovelSource("NOVELROLL", "NovelRoll", "novelroll.com", "https://novelroll.com")
        val NOVELNUKU = NativeNovelSource("NOVELNUKU", "NovelNuku", "novelnuku.com", "https://novelnuku.com")
        val LUNOVEL = NativeNovelSource("LUNOVEL", "LuNovel", "lunovel.me", "https://lunovel.me")
        val SCROLLERSPUB = NativeNovelSource("SCROLLERSPUB", "ScrollersPub", "scrollerspub.com", "https://www.scrollerspub.com")
        val KATNOVELS = NativeNovelSource("KATNOVELS", "KatNovels", "katnovels.com", "https://www.katnovels.com")
        val entries = listOf(NOVELROLL, NOVELNUKU, LUNOVEL, SCROLLERSPUB, KATNOVELS)
        fun fromName(name: String?): NativeNovelSource? = entries.firstOrNull { it.name == name }
    }
}
