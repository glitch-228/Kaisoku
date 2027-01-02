package org.koitharu.kotatsu.core.nav

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = android.app.Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MangaIntentTest {
    @Test
    fun sourceWebsiteNumbersNeverBecomeAppDatabaseIds() {
        for (url in listOf("https://tl.rulate.ru/book/96797/", "https://tl.rulate.ru/book/96797?x=1",
            "https://manga.invalid/title/123", "https://manga.invalid/manga/123?id=456",
            "content://external.provider/manga/123", "file:///storage/123")) {
            val uri = Uri.parse(url)
            assertEquals(url, MangaIntent(Intent(Intent.ACTION_VIEW, uri)).mangaId, 0L)
            val restored = MangaIntent(SavedStateHandle(mapOf(AppRouter.KEY_DATA to uri)))
            assertEquals(url, restored.mangaId, 0L)
            assertEquals(uri, restored.uri)
        }
    }

    @Test
    fun explicitAppIdsKeepPriorityOverTheExternalDataUrl() {
        val uri = Uri.parse("https://tl.rulate.ru/book/96797/")
        assertEquals(-123L, MangaIntent(Intent(Intent.ACTION_VIEW, uri).putExtra(AppRouter.KEY_ID, -123L)).mangaId)
        assertEquals(42L, MangaIntent(Bundle().apply { putLong(AppRouter.KEY_ID, 42L) }).mangaId)
        assertEquals(43L, MangaIntent(SavedStateHandle(mapOf(AppRouter.KEY_ID to 43L, AppRouter.KEY_DATA to uri))).mangaId)
    }

    @Test
    fun currentAndLegacyAppLocalLinksStillResolveDatabaseIds() {
        for (url in listOf("kaisoku:manga?id=-123", "kotatsu:manga?id=-123", "kaisoku://manga?id=-123",
            "kotatsu://manga/-123", "kaisoku:/manga/-123", "kotatsu://kotatsu.app/manga/-123",
            "https://kotatsu.app/manga?id=-123", "https://kaisoku.app/manga/-123")) {
            val uri = Uri.parse(url)
            assertEquals(url, MangaIntent(Intent(Intent.ACTION_VIEW, uri)).mangaId, -123L)
            assertEquals(url, MangaIntent(SavedStateHandle(mapOf(AppRouter.KEY_DATA to uri))).mangaId, -123L)
        }
    }

    @Test
    fun sourceAppLinksKeepTheExactSourceAndTitlePathForTheResolver() {
        val uri = Uri.parse("kaisoku://manga?source=lnreader%3ARulate-api&name=Title&url=96797")
        val intent = MangaIntent(Intent(Intent.ACTION_VIEW, uri))
        assertEquals(0L, intent.mangaId)
        assertEquals("lnreader:Rulate-api", intent.uri?.getQueryParameter("source"))
        assertEquals("96797", intent.uri?.getQueryParameter("url"))
    }

    @Test
    fun unrelatedAppRoutesAreNotDatabaseReferences() {
        for (url in listOf("kaisoku://other/manga/123", "kaisoku://manga/123/extra", "kaisoku://manga?source=x&url=123",
            "kaisoku://other/123", "https://kotatsu.app/not-manga/123")) {
            assertEquals(url, 0L, MangaIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url))).mangaId)
        }
    }
}
