package org.koitharu.kotatsu.scrobbling

import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.scrobbling.anilist.data.REDIRECT_URI as anilistRedirectUri
import org.koitharu.kotatsu.scrobbling.mal.data.REDIRECT_URI as malRedirectUri
import org.koitharu.kotatsu.scrobbling.shikimori.data.REDIRECT_URI as shikimoriRedirectUri

class ScrobblerOAuthRedirectUriTest {

	@Test
	fun `anilist oauth redirect uses isolated preview scheme`() {
		assertTrue(anilistRedirectUri.startsWith("kaisoku://"))
	}

	@Test
	fun `mal oauth redirect uses isolated preview scheme`() {
		assertTrue(malRedirectUri.startsWith("kaisoku://"))
	}

	@Test
	fun `shikimori oauth redirect uses isolated preview scheme`() {
		assertTrue(shikimoriRedirectUri.startsWith("kaisoku://"))
	}
}
