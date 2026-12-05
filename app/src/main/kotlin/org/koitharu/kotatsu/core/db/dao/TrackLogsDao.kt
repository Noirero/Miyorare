package org.koitharu.kotatsu.core.db.dao

import android.database.DatabaseUtils
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.data.TrackLogWithManga

@Dao
abstract class TrackLogsDao : MangaQueryBuilder.ConditionCallback {

	fun observeAll(
		limit: Int,
		filterOptions: Set<ListFilterOption>,
	): Flow<List<TrackLogWithManga>> = observeAllImpl(
		MangaQueryBuilder("track_logs", this)
			.where(PRIVATE_SAFE_CONDITION)
			.filters(filterOptions)
			.limit(limit)
			.orderBy("created_at DESC, id DESC")
			.build(),
	)

	fun observeAllPrivate(
		limit: Int,
		filterOptions: Set<ListFilterOption>,
	): Flow<List<TrackLogWithManga>> = observeAllImpl(
		MangaQueryBuilder("track_logs", this)
			.where("EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = track_logs.manga_id AND pf.deleted_at = 0)")
			.filters(filterOptions)
			.limit(limit)
			.orderBy("created_at DESC, id DESC")
			.build(),
	)

	@Query("DELETE FROM track_logs")
	abstract suspend fun clear()

	@Query(
		"""
		SELECT * FROM track_logs
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = track_logs.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0)
		""",
	)
	abstract suspend fun findAllForSync(): List<TrackLogEntity>

	@Query(
		"""
		SELECT * FROM track_logs
		WHERE (
			EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = track_logs.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0)
		)
		ORDER BY id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstForBackup(limit: Int): List<TrackLogEntity>

	@Query(
		"""
		SELECT * FROM track_logs
		WHERE id > :afterId
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = track_logs.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0)
			)
		ORDER BY id
		LIMIT :limit
		""",
	)
	abstract suspend fun findAllForBackup(afterId: Long, limit: Int): List<TrackLogEntity>

	@Query("SELECT DISTINCT manga_id FROM track_logs")
	abstract suspend fun findMangaIds(): LongArray

	@Query("SELECT * FROM track_logs WHERE manga_id = :mangaId ORDER BY id")
	abstract suspend fun findAllForManga(mangaId: Long): List<TrackLogEntity>

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun insert(entity: TrackLogEntity): Long

	@Query("DELETE FROM track_logs WHERE id = :id")
	abstract suspend fun delete(id: Long)

	@Query("SELECT * FROM track_logs WHERE id = :id")
	abstract suspend fun findById(id: Long): TrackLogEntity?

	@Query("UPDATE track_logs SET unread = 0 WHERE manga_id = :mangaId AND unread = 1")
	abstract suspend fun markAsRead(mangaId: Long)

	@Query("SELECT id FROM track_logs WHERE manga_id = :mangaId AND unread = 1")
	abstract suspend fun findUnreadIds(mangaId: Long): LongArray

	@Query("SELECT * FROM track_logs WHERE manga_id = :mangaId AND unread = 1")
	abstract suspend fun findUnreadByManga(mangaId: Long): List<TrackLogEntity>

	@Query("UPDATE track_logs SET unread = 0 WHERE id = :id")
	abstract suspend fun markLogAsRead(id: Long)

	@Query("UPDATE track_logs SET unread = 1 WHERE id IN (:ids)")
	abstract suspend fun markUnread(ids: Collection<Long>)

	@Query("DELETE FROM track_logs WHERE manga_id NOT IN (SELECT manga_id FROM tracks)")
	abstract suspend fun gc()

	@Query("DELETE FROM track_logs WHERE id IN (SELECT id FROM track_logs ORDER BY created_at DESC, id DESC LIMIT -1 OFFSET :size)")
	abstract suspend fun trim(size: Int)

	@Query(
		"""
		SELECT COUNT(*) FROM track_logs
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = track_logs.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0)
		""",
	)
	abstract suspend fun count(): Int

	@Query(
		"""
		SELECT COUNT(*) FROM track_logs
		WHERE unread = 1
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = track_logs.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0)
			)
		""",
	)
	abstract fun observeUnreadCount(): Flow<Int>

	@Transaction
	@RawQuery(observedEntities = [TrackLogEntity::class, FavouriteEntity::class, PrivateFavouriteEntity::class, FavouriteCategoryEntity::class])
	protected abstract fun observeAllImpl(query: SupportSQLiteQuery): Flow<List<TrackLogWithManga>>

	override fun getCondition(option: ListFilterOption): String? = when (option) {
		ListFilterOption.Macro.FEED_UNREAD -> "track_logs.unread = 1"
		ListFilterOption.Macro.FAVORITE -> "EXISTS(SELECT * FROM favourites WHERE favourites.manga_id = track_logs.manga_id)"
		is ListFilterOption.Favorite -> "EXISTS(SELECT * FROM favourites WHERE favourites.manga_id = track_logs.manga_id AND favourites.category_id = ${option.category.id})"
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE manga_tags.manga_id = track_logs.manga_id AND tag_id = ${option.tagId})"
		ListFilterOption.Macro.NSFW -> "(SELECT nsfw FROM manga WHERE manga.manga_id = track_logs.manga_id) = 1"
		is ListFilterOption.State -> option.state?.let {
			"(SELECT state FROM manga WHERE manga.manga_id = track_logs.manga_id) = ${DatabaseUtils.sqlEscapeString(it.name)}"
		}

		else -> null
	}

	private companion object {
		val PRIVATE_SAFE_CONDITION =
			"(" + PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL +
				" OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = track_logs.manga_id AND pf.deleted_at = 0) " +
				"OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0))"
	}
}