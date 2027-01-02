package org.koitharu.kotatsu.core.parser.mihon

import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/** Transient extension context belongs to its source, never to a guessed title match or library identity. */
internal class MihonMangaMemos(
    private val maxEntries: Int = 128,
    private val maxMemoChars: Int = 16_384,
    private val maxTotalMemoChars: Int = 65_536,
    private val retryDelayMillis: Long = 60_000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val search: suspend (String) -> List<SManga>,
) {
    private data class Entry(val memo: JsonObject?, val retryAt: Long, val chars: Int = 0)
    private val entries = LinkedHashMap<String, Entry>(maxEntries, 0.75f, true)
    private var memoChars = 0

    init {
        require(maxEntries > 0 && maxMemoChars > 0 && maxTotalMemoChars >= maxMemoChars && retryDelayMillis >= 0)
    }

    @Synchronized
    fun remember(manga: SManga) {
        val url = runCatching { manga.url }.getOrNull()?.takeIf(String::isNotBlank) ?: return
        val memo = manga.memo
        val chars = memoSize(memo) ?: return
        put(url, Entry(memo, 0, chars))
    }

    @Synchronized
    fun invalidate(url: String) {
        memoChars -= entries.remove(url)?.chars ?: 0
    }

    /** Called under the update loader's title mutex, including metadata-only refreshes. */
    suspend fun restore(seed: SManga) {
        if (seed.memo.isNotEmpty()) return remember(seed)
        val url = seed.url
        synchronized(this) {
            val entry = entries[url]
            entry?.memo?.let { seed.memo = it; return }
            if (entry != null && now() < entry.retryAt) return
            // Numeric keys may need a canonical path kept only in the extension's catalogue memo.
            // Legacy/path-based sources do not need an extra discovery request.
            if (url.isEmpty() || !url.all { it in '0'..'9' } || seed.title.isBlank()) return
            put(url, Entry(null, now() + retryDelayMillis))
        }
        val candidates = try {
            search(seed.title)
        } catch (e: CancellationException) {
            clearPending(url)
            throw e
        } catch (e: InterruptedException) {
            clearPending(url)
            throw e
        } catch (_: Exception) {
            return
        } catch (_: LinkageError) {
            // Optional catalogue recovery must not disable a working details implementation.
            return
        }
        if (candidates.size > 500) return
        var matched: JsonObject? = null
        var matchedChars = 0
        for (candidate in candidates) {
            if (runCatching { candidate.url }.getOrNull() != url) continue
            val chars = memoSize(candidate.memo) ?: continue
            if (matched != null && matched != candidate.memo) return // Conflicting exact identities stay unresolved.
            matched = candidate.memo
            matchedChars = chars
        }
        matched?.let { memo ->
            // A concurrent fresh catalogue result takes precedence over an older recovery response.
            synchronized(this) {
                val current = entries[url]?.takeIf { it.memo != null } ?: Entry(memo, 0, matchedChars)
                put(url, current)
                seed.memo = requireNotNull(current.memo)
            }
        }
    }

    private fun memoSize(memo: JsonObject): Int? = if (memo.isEmpty()) null else {
        memo.toString().length.takeIf { it <= maxMemoChars }
    }

    @Synchronized
    private fun clearPending(url: String) {
        if (entries[url]?.memo == null) entries.remove(url)
    }

    private fun put(url: String, entry: Entry) {
        memoChars -= entries.put(url, entry)?.chars ?: 0
        memoChars += entry.chars
        while (entries.size > maxEntries || memoChars > maxTotalMemoChars) {
            memoChars -= requireNotNull(entries.remove(entries.keys.first())).chars
        }
    }
}
