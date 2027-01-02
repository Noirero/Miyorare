package org.koitharu.kotatsu.alternatives.domain

import androidx.lifecycle.SavedStateHandle
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity
import org.koitharu.kotatsu.bookmarks.data.BookmarksDao
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession

internal const val MIGRATION_SESSION = "bookmark_migration_session"

internal fun SavedStateHandle.migrationAccess(session: PrivateFavouritesSession): BookmarkAccess? {
	val raw = get<Any>(EXTRA_FAVOURITE_SPACE)
	val space = FavouriteSpace.entries.singleOrNull { it.dbValue == raw } ?: return null
	if (space == FavouriteSpace.PRIVATE && get<Any>(MIGRATION_SESSION) != session.migrationSession) return null
	return BookmarkAccess.open(space, session)
}

internal class BookmarkMigrationException : MigrateUseCase.SourceChangedException()

internal fun BookmarkAccess?.requireMigrationAccess(): BookmarkAccess =
	this?.takeIf { it.valid() } ?: throw BookmarkMigrationException()

internal fun BookmarkEntity.sameLocation(other: BookmarkEntity): Boolean =
	pageId == other.pageId || (chapterId == other.chapterId && page == other.page &&
		(scroll == other.scroll || origin == "DETAILS_SWIPE" || other.origin == "DETAILS_SWIPE"))

/** Called inside the ownership transaction. Abort the whole move on an ambiguous chapter or collision. */
internal suspend fun BookmarksDao.moveBookmarks(
	oldId: Long, newId: Long, access: BookmarkAccess, chapters: Map<Long, Long>,
) {
	val space = access.requireMigrationAccess().id
	val source = findAll(oldId, space)
	if (source.isEmpty()) return
	if (oldId == newId) throw BookmarkMigrationException()
	val destination = findAll(newId, space).toMutableList()
	for (row in source) {
		val chapter = chapters[row.chapterId] ?: throw BookmarkMigrationException()
		val moved = row.copy(mangaId = newId, chapterId = chapter)
		val collisions = destination.filter { it.sameLocation(moved) }
		if (collisions.isEmpty()) {
			insertNew(moved)
			destination.add(moved)
		} else if (collisions.singleOrNull() != moved) {
			throw BookmarkMigrationException()
		}
		remove(row)
	}
	access.requireMigrationAccess()
}
