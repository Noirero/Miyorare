package org.koitharu.kotatsu.download.ui.dialog

import androidx.collection.ArraySet
import androidx.collection.LongLongMap
import org.koitharu.kotatsu.parsers.model.Manga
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
		val branch: String?,
	) : ChaptersSelectMacro {

		override fun getChaptersIds(mangaId: Long, chapters: List<MangaChapter>): Set<Long> {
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

		fun copy(count: Int) = FirstChapters(count, maxAvailableCount, branch)
	}

	class UnreadChapters(
		val chaptersCount: Int,
		val maxAvailableCount: Int,
		private val currentChaptersIds: LongLongMap,
	) : ChaptersSelectMacro {

		override fun getChaptersIds(mangaId: Long, chapters: List<MangaChapter>): Set<Long> {
			if (chapters.isEmpty() || chaptersCount <= 0) return emptySet()
			val start: Int
			val branch: String?
			if (mangaId in currentChaptersIds) {
				val currentId = currentChaptersIds[mangaId]
				val index = chapters.indexOfFirst { it.id == currentId }
				if (index < 0) return emptySet()
				start = index + 1
				branch = chapters[index].branch
			} else {
				start = 0
				branch = chapters.first().branch
			}
			val result = ArraySet<Long>(minOf(chaptersCount, chapters.size - start))
			for (index in start until chapters.size) {
				val chapter = chapters[index]
				if (chapter.branch == branch) {
					result.add(chapter.id)
					if (result.size == chaptersCount) break
				}
			}
			return result
		}

		fun copy(count: Int) = UnreadChapters(count, maxAvailableCount, currentChaptersIds)
	}
}

internal fun ChaptersSelectMacro.selectForDownload(manga: List<Manga>): List<Pair<Manga, Set<Long>?>> =
	manga.mapNotNull { item ->
		val chapters = checkNotNull(item.chapters) { "Manga \"${item.title}\" cannot be loaded" }
		val ids = getChaptersIds(item.id, chapters)
		// Only null means the whole manga; never serialize an empty subset as a whole-manga task.
		if (ids != null && ids.isEmpty()) null else item to ids
	}
