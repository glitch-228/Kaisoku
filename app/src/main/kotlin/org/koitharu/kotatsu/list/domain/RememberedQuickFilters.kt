package org.koitharu.kotatsu.list.domain

import android.content.Context
import android.content.SharedPreferences
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.core.prefs.AppSettings
import javax.inject.Inject

/** Local UI state. These keys are deliberately excluded from portable settings. */
@Reusable
class RememberedQuickFilters internal constructor(
    private val preferences: SharedPreferences,
    private val enabled: () -> Boolean,
) {
    @Inject constructor(@ApplicationContext context: Context, settings: AppSettings) : this(
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
        { settings.isRememberQuickFiltersEnabled && !settings.isIncognitoModeEnabled },
    )

    fun read(screen: String): Set<String>? {
        if (!enabled()) return null
        return runCatching { preferences.getStringSet(PREFIX + screen, null)?.toSet() }.getOrNull()
            ?.takeIf { it.size <= MAX_OPTIONS && it.all { token -> token.length <= MAX_TOKEN } }
    }

    fun save(screen: String, options: Set<ListFilterOption>) {
        if (!enabled()) return
        val tokens = options.mapNotNull(QuickFilterKeys::key).filter { it.length <= MAX_TOKEN }.take(MAX_OPTIONS).toSet()
        preferences.edit().putStringSet(PREFIX + screen, tokens).apply()
    }

    fun isActive(): Boolean = enabled()

    companion object {
        const val PREFIX = "local_quick_filters."
        const val FILE_NAME = "local_quick_filters"
        private const val MAX_OPTIONS = 32
        private const val MAX_TOKEN = 1024
    }
}

/** Resolve against current models, never against translated labels or reconstructed category IDs. */
internal object QuickFilterKeys {
    fun key(option: ListFilterOption): String? = when (option) {
        ListFilterOption.Downloaded -> "downloaded"
        is ListFilterOption.Macro -> "macro:${option.name}"
        is ListFilterOption.State -> option.state?.let { "state:${it.name}" }
        is ListFilterOption.ContentType -> "type:${option.contentType.name}"
        is ListFilterOption.Source -> "source:${option.mangaSource.name}"
        is ListFilterOption.Tag -> "tag:${option.tag.source.name.length}:${option.tag.source.name}:${option.tag.key}"
        is ListFilterOption.TagTitle -> "tag-title:${option.titleText}"
        is ListFilterOption.Favorite -> "category:${option.category.id}:${option.category.createdAt.toEpochMilli()}"
        is ListFilterOption.Inverted -> key(option.option)?.let { "not:$it" }
        is ListFilterOption.Branch -> null
    }

    fun restore(tokens: Set<String>, available: List<ListFilterOption>): Set<ListFilterOption> =
        normalizeListFilters(available.filter { key(it) in tokens })
}
