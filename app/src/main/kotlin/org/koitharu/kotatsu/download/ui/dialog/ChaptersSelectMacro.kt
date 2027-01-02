package org.koitharu.kotatsu.download.ui.dialog

import androidx.collection.ArraySet
import androidx.collection.LongLongMap
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.mapNotNullToSet

interface ChaptersSelectMacro {

	fun getChaptersIds(mangaId: Long, chapters: List<MangaChapter>): Set<Long>?

	class WholeManga(
		val chaptersCount: Int,
	) : ChaptersSelectMacro {

		override fun getChaptersIds(mangaId: Long, chapters: List<MangaChapter>): Set<Long>? = null
	}

	class WholeBranch(
		val branches: Map<String?, Int>,
		val selectedBranch: String?,
	) : ChaptersSelectMacro {

		val chaptersCount: Int = branches[selectedBranch] ?: 0

		override fun getChaptersIds(
			mangaId: Long,
			chapters: List<MangaChapter>
		): Set<Long> = chapters.mapNotNullToSet { c ->
			if (c.branch == selectedBranch) {
				c.id
			} else {
				null
			}
		}

		fun copy(branch: String?) = WholeBranch(branches, branch)
	}

	class FirstChapters(
		val chaptersCount: Int,
		val maxAvailableCount: Int,
		private val defaultBranches: Map<Long, String?>,
        val branch: String? = defaultBranches.values.toSet().singleOrNull(),
	) : ChaptersSelectMacro {

		override fun getChaptersIds(mangaId: Long, chapters: List<MangaChapter>): Set<Long> {
			if (chaptersCount <= 0 || !defaultBranches.containsKey(mangaId)) return emptySet()
			val branch = defaultBranches[mangaId]
			val result = ArraySet<Long>(minOf(chaptersCount, chapters.size))
			for (c in chapters) {
				if (c.branch == branch) {
					result.add(c.id)
					if (result.size >= chaptersCount) {
						break
					}
				}
			}
			return result
		}

		fun copy(count: Int) = FirstChapters(count, maxAvailableCount, defaultBranches, branch)
	}

	class UnreadChapters(
		val chaptersCount: Int,
		val maxAvailableCount: Int,
		private val currentChaptersIds: LongLongMap,
		private val defaultBranches: Map<Long, String?>,
	) : ChaptersSelectMacro {

		override fun getChaptersIds(mangaId: Long, chapters: List<MangaChapter>): Set<Long>? {
			if (chapters.isEmpty() || chaptersCount <= 0) {
				return emptySet()
			}
			val currentChapterId = if (currentChaptersIds.containsKey(mangaId)) {
				currentChaptersIds[mangaId]
			} else {
				if (!defaultBranches.containsKey(mangaId)) return emptySet()
				chapters.firstOrNull { it.branch == defaultBranches[mangaId] }?.id ?: return emptySet()
			}
			var branch: String? = null
			var isAdding = false
			val result = ArraySet<Long>(minOf(chaptersCount, chapters.size))
			for (c in chapters) {
				if (!isAdding) {
					if (c.id == currentChapterId) {
						branch = c.branch
						isAdding = true
					}
				}
				if (isAdding) {
					if (c.branch == branch) {
						result.add(c.id)
						if (result.size >= chaptersCount) {
							break
						}
					}
				}
			}
			return result
		}

		fun copy(count: Int) = UnreadChapters(count, maxAvailableCount, currentChaptersIds, defaultBranches)
	}
}
