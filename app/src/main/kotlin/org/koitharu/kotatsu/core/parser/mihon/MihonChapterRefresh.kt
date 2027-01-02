package org.koitharu.kotatsu.core.parser.mihon

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koitharu.kotatsu.parsers.exception.AuthRequiredException
import org.koitharu.kotatsu.core.exceptions.CloudFlareProtectedException
import org.koitharu.kotatsu.parsers.exception.NotFoundException

/** A saved chapter may need fresh extension-private fields, but a different edition is never a replacement. */
internal suspend fun <T> loadWithMihonChapterRefresh(
    chapterUrl: String,
    original: SChapter,
    load: suspend (SChapter) -> T,
    refresh: suspend () -> List<SChapter>,
): T = try {
    load(original)
} catch (error: Exception) {
    currentCoroutineContext().ensureActive()
    if (chapterUrl.isBlank() || !isStaleMihonChapterFailure(error)) throw error
    val exact = refresh().filter { runCatching { it.url }.getOrNull() == chapterUrl }.singleOrNull()
        ?: throw error
    currentCoroutineContext().ensureActive()
    load(exact) // A failure here is final; there is no recursive retry or number/name fallback.
}

internal fun isStaleMihonChapterFailure(error: Throwable): Boolean {
    val causes = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
    if (causes.any { it is CancellationException || it is InterruptedException ||
            it is AuthRequiredException || it is CloudFlareProtectedException || it is LinkageError ||
            it is HttpException && it.code != 404 && it.code != 410 }) return false
    return causes.any { it is NotFoundException || it is HttpException && (it.code == 404 || it.code == 410) }
}
