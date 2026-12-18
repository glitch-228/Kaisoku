package org.koitharu.kotatsu.core.db

import androidx.sqlite.db.SimpleSQLiteQuery
import org.koitharu.kotatsu.remote.library.LibraryListContentPolicy
import org.koitharu.kotatsu.search.domain.SearchKind

internal data class LibraryTerm(val text: String, val exclude: Boolean)

internal fun libraryTerms(query: String): List<LibraryTerm> {
    val words = query.trim().split(Regex("\\s+"), limit = 8)
    return words.filter(String::isNotBlank).map {
        if (it.startsWith('-') && it.length > 1) LibraryTerm(it.drop(1), true) else LibraryTerm(it, false)
    }
}

internal fun librarySearch(
    query: String, kind: SearchKind, favorites: Boolean, limit: Int, policy: LibraryListContentPolicy,
): SimpleSQLiteQuery {
    val args = mutableListOf<Any>()
    val table = if (favorites) "favourites" else "history"
    val sql = buildString {
        append("SELECT DISTINCT manga.* FROM $table JOIN manga ON manga.manga_id=$table.manga_id ")
        append("WHERE $table.deleted_at=0 AND (").append(policy.allowedSql).append(")")
        if (favorites) append(" AND EXISTS (SELECT 1 FROM favourite_categories c " +
            "WHERE c.category_id=favourites.category_id AND c.deleted_at=0 AND c.show_in_lib=1)")
        val terms = if (kind == SearchKind.SIMPLE) libraryTerms(query) else listOf(LibraryTerm(query, false))
        if (terms.isEmpty() || terms.all { it.exclude }) append(" AND 0")
        for (term in terms) {
            val value = "%" + term.text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
            fun match(column: String): String {
                args.add(value)
                return "COALESCE($column,'') LIKE ? ESCAPE '!'"
            }
            val clauses = mutableListOf<String>()
            if (kind == SearchKind.SIMPLE || kind == SearchKind.TITLE) {
                clauses += match("manga.title")
                clauses += match("manga.alt_title")
            }
            if (kind == SearchKind.SIMPLE || kind == SearchKind.AUTHOR) clauses += match("manga.author")
            if (kind == SearchKind.SIMPLE) clauses += match("manga.source")
            if (kind == SearchKind.SIMPLE || kind == SearchKind.TAG) {
                clauses += "EXISTS (SELECT 1 FROM manga_tags mt JOIN tags t ON mt.tag_id=t.tag_id " +
                    "WHERE mt.manga_id=manga.manga_id AND " + match("t.title") + ")"
            }
            append(if (term.exclude) " AND NOT (" else " AND (")
            append(clauses.joinToString(" OR ")).append(')')
        }
        append(" ORDER BY manga.title COLLATE NOCASE, manga.manga_id LIMIT ?")
        args.add(limit)
    }
    return SimpleSQLiteQuery(sql, args.toTypedArray())
}
