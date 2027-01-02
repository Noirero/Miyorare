package org.koitharu.kotatsu.bookmarks.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.core.db.dao.NORMAL_PERSONAL_OWNER
import org.koitharu.kotatsu.core.db.entity.MangaWithTags

@Dao
abstract class BookmarksDao {
	// Guard only: an unscoped parent retirement must never cascade through either workspace.
	@Query("SELECT EXISTS(SELECT 1 FROM bookmarks WHERE manga_id = :id AND space IN (0, 1))")
	abstract suspend fun hasBookmarks(id: Long): Boolean


	@Query(
		"""
		SELECT DISTINCT item.manga_id FROM bookmarks AS item
		WHERE item.space = 0 AND $NORMAL_PERSONAL_OWNER
		ORDER BY item.manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstMangaIdsForBackup(limit: Int): List<Long>

	@Query(
		"""
		SELECT DISTINCT item.manga_id FROM bookmarks AS item
		WHERE item.manga_id > :afterMangaId AND item.space = 0 AND $NORMAL_PERSONAL_OWNER
		ORDER BY item.manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findMangaIdsForBackup(afterMangaId: Long, limit: Int): List<Long>

	@Transaction
	@Query(
		"""
		SELECT * FROM manga JOIN bookmarks AS item ON item.manga_id = manga.manga_id
		WHERE item.manga_id IN (:mangaIds) AND item.space = 0 AND $NORMAL_PERSONAL_OWNER
		ORDER BY item.manga_id, item.page_id
		""",
	)
	abstract suspend fun findAllForBackup(
		mangaIds: Collection<Long>,
	): Map<MangaWithTags, List<BookmarkEntity>>

	@Query("SELECT * FROM bookmarks WHERE manga_id = :mangaId AND page_id = :pageId AND space = :space")
	abstract suspend fun findForMangaPage(mangaId: Long, pageId: Long, space: Int): BookmarkEntity?

	@Query("SELECT * FROM bookmarks WHERE manga_id = :mangaId AND chapter_id = :chapterId AND origin = :origin AND space = :space LIMIT 1")
	abstract suspend fun findByChapterOrigin(mangaId: Long, chapterId: Long, origin: String, space: Int): BookmarkEntity?

	@Query("SELECT * FROM bookmarks WHERE manga_id = :mangaId AND space = :space")
	abstract suspend fun findAll(mangaId: Long, space: Int): List<BookmarkEntity>

	@Query("SELECT * FROM bookmarks WHERE manga_id = :mangaId AND space = :space ORDER BY percent, rowid")
	abstract fun observe(mangaId: Long, space: Int): Flow<List<BookmarkEntity>>

	@Query("SELECT COUNT(*) FROM bookmarks WHERE space = :space")
	abstract suspend fun count(space: Int): Int

	@Transaction
	@Query("""
		SELECT * FROM manga JOIN bookmarks ON bookmarks.manga_id = manga.manga_id
		WHERE bookmarks.space = :space
		ORDER BY percent, bookmarks.rowid DESC LIMIT :limit OFFSET :offset
	""")
	abstract fun observe(space: Int, limit: Int, offset: Int): Flow<Map<MangaWithTags, List<BookmarkEntity>>>

	@Insert
	abstract suspend fun insert(entity: BookmarkEntity)

	@Delete
	abstract suspend fun delete(entity: BookmarkEntity)

	@Query("SELECT * FROM bookmark_deletions WHERE space = 0")
	abstract suspend fun normalDeletions(): List<BookmarkDeletion>

	@Query("SELECT deleted_at FROM bookmark_deletions WHERE manga_id = :id AND page_id = :page AND space = :space")
	abstract suspend fun deletedAt(id: Long, page: Long, space: Int): Long?

	@Upsert
	abstract suspend fun recordDeletion(row: BookmarkDeletion)

	@Transaction
	open suspend fun remove(row: BookmarkEntity): BookmarkDeletion {
		val previous = deletedAt(row.mangaId, row.pageId, row.space) ?: 0
		val stamp = maxOf(System.currentTimeMillis(), maxOf(row.updatedAt, row.createdAt, previous) + 1)
		val deletion = BookmarkDeletion(row.mangaId, row.pageId, row.space, stamp)
		recordDeletion(deletion)
		delete(row)
		return deletion
	}

	@Transaction
	open suspend fun insertNew(row: BookmarkEntity) {
		val deleted = deletedAt(row.mangaId, row.pageId, row.space)
		insert(if (deleted == null) row else row.copy(updatedAt = maxOf(System.currentTimeMillis(), deleted + 1)))
	}

	// Third-party chapter flags carry neither a page identity nor a modification clock.
	// Reimport must not replace a Reader label or resurrect a deleted synthetic key.
	@Transaction
	open suspend fun importChapterMarks(rows: List<BookmarkEntity>, space: Int) {
		for (row in rows) {
			require(row.space == space)
			if (deletedAt(row.mangaId, row.pageId, space) != null) continue
			if (findForMangaPage(row.mangaId, row.pageId, space) != null) continue
			if (!hasChapterPage(row.mangaId, row.chapterId, row.page, space)) insert(row)
		}
	}

	@Query("""SELECT EXISTS(SELECT 1 FROM bookmarks WHERE manga_id = :id AND space = :space
		AND chapter_id = :chapter AND page = :page AND image NOT LIKE 'epub-highlight:%')""")
	abstract suspend fun hasChapterPage(id: Long, chapter: Long, page: Int, space: Int): Boolean

	@Transaction
	open suspend fun restore(rows: List<BookmarkEntity>, space: Int) {
		for (row in rows) {
			require(row.space == space)
			val deletion = deletedAt(row.mangaId, row.pageId, space)
			if (deletion != null && deletion >= maxOf(row.updatedAt, row.createdAt)) continue
			val current = findForMangaPage(row.mangaId, row.pageId, space)
			if (current == null || row.preferredTo(current)) {
				upsert(listOf(row))
			}
		}
	}

	@Upsert
	abstract suspend fun upsert(bookmarks: Collection<BookmarkEntity>)

	fun dump(): Flow<Pair<MangaWithTags, List<BookmarkEntity>>> = flow {
		val window = 256
		var afterMangaId: Long? = null
		while (currentCoroutineContext().isActive) {
			val mangaIds = afterMangaId?.let { findMangaIdsForBackup(it, window) }
				?: findFirstMangaIdsForBackup(window)
			if (mangaIds.isEmpty()) break
			val entriesById = findAllForBackup(mangaIds)
				.entries
				.associateBy { it.key.manga.id }
			for (mangaId in mangaIds) {
				val entry = entriesById[mangaId] ?: continue
				emit(entry.key to entry.value)
			}
			afterMangaId = mangaIds.last()
		}
	}
}
