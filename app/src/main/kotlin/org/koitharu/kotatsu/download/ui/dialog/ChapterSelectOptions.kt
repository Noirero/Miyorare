package org.koitharu.kotatsu.download.ui.dialog

import androidx.collection.ArrayMap
import androidx.collection.ArraySet
import androidx.collection.MutableLongLongMap
import org.koitharu.kotatsu.core.model.getPreferredBranch
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.parsers.model.Manga

data class ChapterSelectOptions(
	val wholeManga: ChaptersSelectMacro.WholeManga,
	val wholeBranch: ChaptersSelectMacro.WholeBranch?,
	val firstChapters: ChaptersSelectMacro.FirstChapters?,
	val unreadChapters: ChaptersSelectMacro.UnreadChapters?,
)

internal suspend fun HistoryRepository.downloadOptions(details: List<Manga>, space: FavouriteSpace): ChapterSelectOptions {
	var totalChapters = 0
	val branches = ArrayMap<String?, Int>()
	var maxChapters = 0
	var maxUnreadChapters = 0
	val preferredBranches = ArraySet<String?>(details.size)
	val currentChaptersIds = MutableLongLongMap(details.size)
	for (manga in details) {
		val history = getOne(manga, space)
		val chapters = manga.chapters.orEmpty()
		val unread = if (history != null) {
			currentChaptersIds[manga.id] = history.chapterId
			val index = chapters.indexOfFirst { it.id == history.chapterId }
			if (index < 0) 0 else chapters.size - index - 1
		} else chapters.size
		maxUnreadChapters = maxOf(maxUnreadChapters, unread)
		maxChapters = maxOf(maxChapters, chapters.size)
		preferredBranches.add(manga.getPreferredBranch(history))
		for (chapter in chapters) {
			totalChapters++
			branches[chapter.branch] = (branches[chapter.branch] ?: 0) + 1
		}
	}
	val defaultBranch = preferredBranches.firstOrNull()
	return ChapterSelectOptions(
		wholeManga = ChaptersSelectMacro.WholeManga(totalChapters),
		wholeBranch = if (branches.size > 1) ChaptersSelectMacro.WholeBranch(branches, defaultBranch) else null,
		firstChapters = if (maxChapters > 0) {
			ChaptersSelectMacro.FirstChapters(minOf(5, maxChapters), maxChapters, defaultBranch)
		} else null,
		unreadChapters = if (currentChaptersIds.isNotEmpty()) {
			ChaptersSelectMacro.UnreadChapters(minOf(5, maxUnreadChapters), maxUnreadChapters, currentChaptersIds)
		} else null,
	)
}
