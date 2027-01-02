package org.koitharu.kotatsu.alternatives.domain

import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.details.data.ReadingNoteEntity
import org.koitharu.kotatsu.parsers.model.Manga

internal class ReadingNoteMigrationException : MigrateUseCase.SourceChangedException()

/** Called inside the same Room transaction as bookmark and membership transfer. */
internal suspend fun MangaDatabase.moveScopedNotes(
	source: Manga,
	target: Manga,
	chapterIds: Map<Long, Long>,
	access: BookmarkAccess,
	copy: Boolean = false,
	preserveUnmatched: Boolean = false,
): Boolean {
	val space = access.requireMigrationAccess().id
	val dao = getReadingNotesDao()
	if (space == 0) {
		for (row in getChapterPersonalDao().findAll(listOf(source.id, target.id))) {
			val text = row.note ?: continue
			dao.restore(ReadingNoteEntity(row.mangaId, row.source, row.url, space, text, 0, 0))
		}
	}
	val rows = dao.activeForTitle(source.id, space)
	if (rows.isEmpty()) return false
	if (source.id == target.id) throw ReadingNoteMigrationException()
	var preserved = false
	val oldChapters = source.chapters.orEmpty().groupBy { it.source.name to it.url }
	val newChapters = target.chapters.orEmpty().groupBy { it.id }
	for (row in rows) {
		val moved = if (row.source.isEmpty()) {
			row.copy(mangaId = target.id)
		} else {
			val oldId = oldChapters[row.source to row.url]?.singleOrNull()?.id
			val chapter = oldId?.let(chapterIds::get)?.let(newChapters::get)?.singleOrNull()
			if (chapter == null) {
				if (!preserveUnmatched) throw ReadingNoteMigrationException()
				preserved = true
				continue
			}
			row.copy(mangaId = target.id, source = chapter.source.name, url = chapter.url)
		}
		val current = dao.find(target.id, moved.source, moved.url, space)
		if (current?.text != null && current.text != moved.text) {
			if (!preserveUnmatched) throw ReadingNoteMigrationException()
			preserved = true
			continue
		}
		if (current?.text == null) {
			val time = maxOf(System.currentTimeMillis(), moved.updatedAt, (current?.updatedAt ?: 0) + 1)
			dao.restore(moved.copy(updatedAt = time))
		}
		if (!copy) dao.edit(source.id, row.source, row.url, space, null)
	}
	access.requireMigrationAccess()
	return preserved
}
