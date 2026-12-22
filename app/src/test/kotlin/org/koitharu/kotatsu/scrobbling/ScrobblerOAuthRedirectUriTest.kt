package org.koitharu.kotatsu.scrobbling

import org.junit.Assert.assertEquals
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.anilist.data.REDIRECT_URI as anilistRedirectUri
import org.koitharu.kotatsu.scrobbling.mal.data.REDIRECT_URI as malRedirectUri
import org.koitharu.kotatsu.scrobbling.mangabaka.data.REDIRECT_URI as mangaBakaRedirectUri
import org.koitharu.kotatsu.scrobbling.shikimori.data.REDIRECT_URI as shikimoriRedirectUri

// The provider registrations determine these exact callbacks, even in renamed or preview builds.
class ScrobblerOAuthRedirectUriTest {

    @Test
    fun `AniList uses its registered callback`() {
        assertEquals("kotatsu://anilist-auth", anilistRedirectUri)
    }

    @Test
    fun `MangaBaka uses its registered callback`() {
        assertEquals("kotatsu://mangabaka-auth", mangaBakaRedirectUri)
    }

    @Test
    fun `MyAnimeList uses its registered callback`() {
        assertEquals("kotatsu://mal-auth", malRedirectUri)
    }

    @Test
    fun `Shikimori uses its registered callback`() {
        assertEquals("kotatsu://shikimori-auth", shikimoriRedirectUri)
    }
}
