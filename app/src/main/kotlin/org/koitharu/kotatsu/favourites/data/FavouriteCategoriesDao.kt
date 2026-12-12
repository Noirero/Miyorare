package org.koitharu.kotatsu.favourites.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomWarnings
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class FavouriteCategoriesDao {

	@Query("SELECT * FROM favourite_categories WHERE category_id = :id AND deleted_at = 0")
	abstract suspend fun find(id: Int): FavouriteCategoryEntity

	@Query("SELECT * FROM favourite_categories WHERE category_id = :id AND deleted_at = 0")
	abstract suspend fun findOrNull(id: Int): FavouriteCategoryEntity?

	/** Existing callers are intentionally NORMAL-only so Private categories stay organised separately. */
	@Query("SELECT * FROM favourite_categories WHERE deleted_at = 0 AND space = 0 ORDER BY sort_key")
	abstract suspend fun findAll(): List<FavouriteCategoryEntity>

	@Query("SELECT * FROM favourite_categories WHERE deleted_at = 0 AND space = :space ORDER BY sort_key")
	abstract suspend fun findAllInSpace(space: Int): List<FavouriteCategoryEntity>

	/** Cloud category sync remains normal-only; Private organisation is handled by its private backup. */
	@Query("SELECT * FROM favourite_categories WHERE space = 0")
	abstract suspend fun findAllForSync(): List<FavouriteCategoryEntity>

	@Query("SELECT category_id FROM favourite_categories")
	abstract suspend fun getAllIds(): List<Int>

	@Query("SELECT * FROM favourite_categories WHERE deleted_at = 0 AND space = 0 ORDER BY sort_key")
	abstract fun observeAll(): Flow<List<FavouriteCategoryEntity>>

	@Query("SELECT * FROM favourite_categories WHERE deleted_at = 0 AND space = :space ORDER BY sort_key")
	abstract fun observeAllInSpace(space: Int): Flow<List<FavouriteCategoryEntity>>

	@Query("SELECT * FROM favourite_categories WHERE deleted_at = 0 AND show_in_lib = 1 AND space = 0 ORDER BY sort_key")
	abstract fun observeAllVisible(): Flow<List<FavouriteCategoryEntity>>

	@Query("SELECT * FROM favourite_categories WHERE deleted_at = 0 AND show_in_lib = 1 AND space = :space ORDER BY sort_key")
	abstract fun observeAllVisibleInSpace(space: Int): Flow<List<FavouriteCategoryEntity>>

	@Query("SELECT * FROM favourite_categories WHERE category_id = :id AND deleted_at = 0")
	abstract fun observe(id: Long): Flow<FavouriteCategoryEntity?>

	@Query("SELECT category_id FROM favourite_categories WHERE space = :space AND deleted_at != 0")
	abstract fun observeDeletedIds(space: Int): Flow<List<Long>>

	@Insert(onConflict = OnConflictStrategy.ABORT)
	abstract suspend fun insert(category: FavouriteCategoryEntity): Long

	suspend fun delete(id: Long) = setDeletedAt(id, System.currentTimeMillis())

	@Query("UPDATE favourite_categories SET title = :title, `order` = :order, `track` = :tracker, download_new_chapters = :downloadNewChapters, `show_in_lib` = :onShelf WHERE category_id = :id")
	abstract suspend fun update(
		id: Long,
		title: String,
		order: String,
		tracker: Boolean,
		downloadNewChapters: Boolean,
		onShelf: Boolean,
	)

	@Query("UPDATE favourite_categories SET `order` = :order WHERE category_id = :id")
	abstract suspend fun updateOrder(id: Long, order: String)

	@Query("UPDATE favourite_categories SET `track` = :isEnabled WHERE category_id = :id")
	abstract suspend fun updateTracking(id: Long, isEnabled: Boolean)

	@Query("UPDATE favourite_categories SET download_new_chapters = :isEnabled WHERE category_id = :id")
	abstract suspend fun updateNewChaptersDownload(id: Long, isEnabled: Boolean)

	@Query("UPDATE favourite_categories SET `show_in_lib` = :isEnabled WHERE category_id = :id")
	abstract suspend fun updateVisibility(id: Long, isEnabled: Boolean)

	@Query("UPDATE favourite_categories SET sort_key = :sortKey WHERE category_id = :id")
	abstract suspend fun updateSortKey(id: Long, sortKey: Int)

	@Query("DELETE FROM favourite_categories WHERE deleted_at != 0 AND deleted_at < :maxDeletionTime AND category_id NOT IN (SELECT category_id FROM favourite_category_set_assignments)")
	abstract suspend fun gc(maxDeletionTime: Long)

	@Query("SELECT MAX(sort_key) FROM favourite_categories WHERE deleted_at = 0 AND space = 0")
	protected abstract suspend fun getMaxSortKey(): Int?

	@Query("SELECT MAX(sort_key) FROM favourite_categories WHERE deleted_at = 0 AND space = :space")
	protected abstract suspend fun getMaxSortKeyInSpace(space: Int): Int?

	/** Clear Normal automation plus Private automation only in the explicit no-isolation mode. */
	@Query(
		"UPDATE favourite_categories SET download_new_chapters = 0 WHERE deleted_at = 0 AND (" +
			"space = 0 OR (space = 1 AND EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode " +
			"WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)))",
	)
	abstract suspend fun clearNewChaptersDownload()

	@Query(
		"UPDATE favourite_categories SET download_new_chapters = 1 WHERE `track` = 1 AND deleted_at = 0 AND (" +
			"space = 0 OR (space = 1 AND EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode " +
			"WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)))",
	)
	abstract suspend fun enableNewChaptersDownloadForTracked()

	@SuppressWarnings(RoomWarnings.QUERY_MISMATCH)
	@Query(
		"SELECT favourite_categories.*, (SELECT SUM(chapters_new) FROM tracks WHERE tracks.manga_id IN (" +
			"SELECT manga_id FROM favourites WHERE favourites.category_id = favourite_categories.category_id " +
			"UNION SELECT manga_id FROM private_favourites WHERE private_favourites.category_id = favourite_categories.category_id" +
			")) AS new_chapters FROM favourite_categories WHERE track = 1 AND show_in_lib = 1 AND deleted_at = 0 AND (" +
			"space = 0 OR (space = 1 AND EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode " +
			"WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0))) " +
			"AND new_chapters > 0 ORDER BY new_chapters DESC LIMIT :limit",
	)
	abstract suspend fun getMostUpdatedCategories(limit: Int): List<FavouriteCategoryEntity>

	suspend fun getNextSortKey(): Int = (getMaxSortKey() ?: 0) + 1

	suspend fun getNextSortKey(space: FavouriteSpace): Int =
		(getMaxSortKeyInSpace(space.dbValue) ?: 0) + 1

	@Upsert
	abstract suspend fun upsert(entity: FavouriteCategoryEntity)

	@Query("UPDATE favourite_categories SET deleted_at = :deletedAt WHERE category_id = :id")
	protected abstract suspend fun setDeletedAt(id: Long, deletedAt: Long)
}
