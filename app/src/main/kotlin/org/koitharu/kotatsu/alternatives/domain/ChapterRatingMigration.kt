package org.koitharu.kotatsu.alternatives.domain

import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.details.data.ChapterPersonalKey
import org.koitharu.kotatsu.parsers.model.Manga

/** Use the caller's ownership transaction. Unmapped or conflicting ratings keep their original key. */
internal suspend fun MangaDatabase.transferChapterRatings(
	oldManga: Manga,
	newManga: Manga,
	chapterIds: Map<Long, Long>,
	access: BookmarkAccess,
	copy: Boolean = false,
): Boolean {
	access.requireMigrationAccess().checkRatingActive()
	if (oldManga.id == newManga.id) return false
	val dao = getChapterRatingsDao()
	val oldChapters = oldManga.chapters.orEmpty().groupBy(ChapterPersonalKey::of)
	val newChapters = newManga.chapters.orEmpty().groupBy { it.id }
	val targetKeys = newManga.chapters.orEmpty().groupingBy(ChapterPersonalKey::of).eachCount()
	val targetMatches = chapterIds.values.groupingBy { it }.eachCount()
	var preserved = false
	for (rating in dao.findAll(oldManga.id, access.id)) {
		if (rating.rating == null) continue
		val key = ChapterPersonalKey(rating.source, rating.url)
		val targetId = oldChapters[key]?.singleOrNull()?.id?.let(chapterIds::get)
		val mapped = targetId?.takeIf { targetMatches[it] == 1 }?.let(newChapters::get)?.singleOrNull()
		val targetKey = mapped?.let(ChapterPersonalKey::of)
		if (targetKey == null || targetKeys[targetKey] != 1) {
			preserved = true
			continue
		}
		val target = rating.copy(mangaId = newManga.id, source = targetKey.source, url = targetKey.url)
		val alreadyThere = dao.find(newManga.id, access.id, targetKey.source, targetKey.url)
		if (alreadyThere != null && alreadyThere != target) {
			preserved = true
			continue
		}
		access.checkRatingActive()
		if (alreadyThere == null) dao.insertIfAbsent(target)
		if (!copy) dao.edit(oldManga.id, access.id, key, null)
	}
	access.checkRatingActive()
	return preserved
}
