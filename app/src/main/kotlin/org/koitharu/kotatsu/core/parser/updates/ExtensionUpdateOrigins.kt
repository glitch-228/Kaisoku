package org.koitharu.kotatsu.core.parser.updates

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** An origin is explicit user consent, never inferred from an extension ID or matching code. */
@Singleton
class ExtensionUpdateOrigins @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("source_update_origins", Context.MODE_PRIVATE)
    fun get(kind: String, id: String): String? = preferences.getString("$kind:$id", null)
    fun isDisabled(kind: String, id: String): Boolean = preferences.getBoolean("disabled:$kind:$id", false)
    @Synchronized fun bind(kind: String, id: String, repository: String) {
        require(kind in setOf("lnreader", "mihon") && id.isNotBlank() && id.length <= 512)
        checkedParserUrl(repository)
        check(preferences.edit().putString("$kind:$id", repository).remove("disabled:$kind:$id").commit()) { "Could not save source update repository" }
    }
    @Synchronized fun remove(kind: String, id: String) {
        check(preferences.edit().remove("$kind:$id").putBoolean("disabled:$kind:$id", true).commit()) { "Could not remove source update repository" }
    }
}

/** Unknown/non-numeric versions require manual review; never automatically downgrade them. */
internal fun newerExtensionVersion(candidate: String, installed: String): Boolean {
    fun parts(value: String): List<Long>? {
        if (value.length > 128) return null
        val parts = value.split('.')
        if (parts.size !in 1..8) return null
        return parts.map { it.toLongOrNull()?.takeIf { number -> number >= 0 } ?: return null }
    }
    val next = parts(candidate) ?: return false
    val previous = parts(installed) ?: return false
    for (index in 0 until maxOf(next.size, previous.size)) {
        val comparison = (next.getOrNull(index) ?: 0).compareTo(previous.getOrNull(index) ?: 0)
        if (comparison != 0) return comparison > 0
    }
    return false
}
