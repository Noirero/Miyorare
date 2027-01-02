package org.koitharu.kotatsu.alternatives.domain

import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.parsers.model.Manga

internal class ReadingNoteMigrationException : MigrateUseCase.SourceChangedException()

/** Called inside the same Room transaction as bookmark and membership transfer. */
internal suspend fun MangaDatabase.moveScopedNotes(
	source: Manga,
	target: Manga,
	chapterIds: Map<Long, Long>,
	access: BookmarkAccess,
) {
	val space = access.requireMigrationAccess().id
	val dao = getReadingNotesDao()
	val rows = dao.activeForTitle(source.id, space)
	if (rows.isEmpty()) return
	if (source.id == target.id) throw ReadingNoteMigrationException()
	val oldChapters = source.chapters.orEmpty().groupBy { it.source.name to it.url }
	val newChapters = target.chapters.orEmpty().groupBy { it.id }
	for (row in rows) {
		val moved = if (row.source.isEmpty()) {
			row.copy(mangaId = target.id)
		} else {
			val oldId = oldChapters[row.source to row.url]?.singleOrNull()?.id
				?: throw ReadingNoteMigrationException()
			val newId = chapterIds[oldId] ?: throw ReadingNoteMigrationException()
			val chapter = newChapters[newId]?.singleOrNull()
				?: throw ReadingNoteMigrationException()
			row.copy(mangaId = target.id, source = chapter.source.name, url = chapter.url)
		}
		val current = dao.find(target.id, moved.source, moved.url, space)
		if (current?.text != null && current.text != moved.text) throw ReadingNoteMigrationException()
		if (current?.text == null) {
			val time = maxOf(System.currentTimeMillis(), moved.updatedAt, (current?.updatedAt ?: 0) + 1)
			dao.restore(moved.copy(updatedAt = time))
		}
		dao.edit(source.id, row.source, row.url, space, null)
	}
	access.requireMigrationAccess()
}
