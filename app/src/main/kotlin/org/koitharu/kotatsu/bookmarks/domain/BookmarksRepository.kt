package org.koitharu.kotatsu.bookmarks.domain

import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import androidx.room.withTransaction
import dagger.Reusable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity
import org.koitharu.kotatsu.bookmarks.data.toBookmark
import org.koitharu.kotatsu.bookmarks.data.toEntity
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.ui.util.ReversibleHandle
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject

enum class SwipeBookmarkWriteResult { ADDED, ALREADY_SWIPED, PAGE_ALREADY_BOOKMARKED }

@Reusable
class BookmarksRepository @Inject constructor(private val db: MangaDatabase) {
	@Inject lateinit var session: javax.inject.Provider<PrivateFavouritesSession>

	fun access(space: FavouriteSpace) = when (space) {
		FavouriteSpace.NORMAL -> BookmarkAccess.normal
		FavouriteSpace.PRIVATE -> BookmarkAccess.open(space, session.get())
	}

	private val dao get() = db.getBookmarksDao()

	fun observeBookmarks(manga: Manga, access: BookmarkAccess): Flow<List<Bookmark>> =
		access.observe(dao.observe(manga.id, access.id), emptyList()).map { rows ->
			rows.map { it.toBookmark(manga, access) }
		}

	fun observeBookmarks(limit: Int, access: BookmarkAccess): Flow<Map<Manga, List<Bookmark>>> =
		access.observe(dao.observe(access.id, limit, 0), emptyMap()).map { groups ->
			groups.entries.associate { (owner, rows) ->
				val manga = owner.toManga()
				manga to rows.map { it.toBookmark(manga, access) }
			}
		}

	private suspend fun <T> write(access: BookmarkAccess, block: suspend () -> T): T = db.withTransaction {
		access.checkActive()
		block().also { access.checkActive() }
	}

	private suspend fun insert(bookmark: Bookmark) {
		val tags = bookmark.manga.tags.toEntities()
		db.getTagsDao().upsert(tags)
		db.getMangaDao().upsert(bookmark.manga.toEntity(), tags)
		dao.insertNew(bookmark.toEntity())
	}

	suspend fun addBookmark(bookmark: Bookmark) = write(bookmark.access) { insert(bookmark) }

	private suspend fun update(bookmark: Bookmark, change: (BookmarkEntity) -> BookmarkEntity) = write(bookmark.access) {
		val current = dao.findForMangaPage(bookmark.manga.id, bookmark.pageId, bookmark.access.id)
			?: return@write
		if (current.createdAt != bookmark.createdAt.toEpochMilli() || current.chapterId != bookmark.chapterId) return@write
		val stamp = maxOf(System.currentTimeMillis(), maxOf(current.createdAt, current.updatedAt) + 1)
		dao.upsert(listOf(change(current).copy(updatedAt = stamp)))
	}

	suspend fun updateBookmark(bookmark: Bookmark, imageUrl: String) =
		update(bookmark) { it.copy(imageUrl = imageUrl) }

	suspend fun updateBookmarkNote(bookmark: Bookmark, note: String?) = update(bookmark) {
		val value = note?.trim()?.takeIf(String::isNotEmpty)
		it.copy(note = value, origin = if (value != null) BOOKMARK_ORIGIN_READER else it.origin)
	}

	suspend fun removeSwipeBookmark(mangaId: Long, chapterId: Long, access: BookmarkAccess) = write(access) {
		val row = dao.findByChapterOrigin(mangaId, chapterId, BOOKMARK_ORIGIN_DETAILS_SWIPE, access.id)
			?: return@write false
		dao.remove(row)
		true
	}

	suspend fun addSwipeBookmark(bookmark: Bookmark) = write(bookmark.access) {
		val id = bookmark.manga.id
		val space = bookmark.access.id
		when {
			dao.findByChapterOrigin(id, bookmark.chapterId, BOOKMARK_ORIGIN_DETAILS_SWIPE, space) != null ->
				SwipeBookmarkWriteResult.ALREADY_SWIPED
			dao.findForMangaPage(id, bookmark.pageId, space) != null -> SwipeBookmarkWriteResult.PAGE_ALREADY_BOOKMARKED
			else -> {
				insert(bookmark.copy(origin = BOOKMARK_ORIGIN_DETAILS_SWIPE))
				SwipeBookmarkWriteResult.ADDED
			}
		}
	}

	suspend fun removeBookmarks(rows: List<Bookmark>): ReversibleHandle {
		val access = rows.first().access
		val removed = write(access) {
			rows.map { mark ->
				require(mark.access === access)
				val row = mark.toEntity()
				check(dao.findForMangaPage(row.mangaId, row.pageId, access.id) == row)
				row to dao.remove(row).deletedAt
			}
		}
		return object : ReversibleHandle {
			override suspend fun reverse() = write(access) {
				for ((row, stamp) in removed) {
					if (dao.deletedAt(row.mangaId, row.pageId, access.id) == stamp &&
						dao.findForMangaPage(row.mangaId, row.pageId, access.id) == null
					) dao.insertNew(row)
				}
			}
		}
	}
}
