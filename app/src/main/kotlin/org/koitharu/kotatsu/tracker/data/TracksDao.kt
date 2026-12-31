package org.koitharu.kotatsu.tracker.data

import android.database.DatabaseUtils
import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.core.db.dao.NORMAL_EXPORT_OWNER
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.domain.ListFilterOption

@Dao
abstract class TracksDao : MangaQueryBuilder.ConditionCallback {

	@Transaction
	@Query(
		"""
		SELECT * FROM tracks
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = tracks.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = tracks.manga_id AND f.deleted_at = 0)
		ORDER BY last_check_time ASC LIMIT :limit OFFSET :offset
		""",
	)
	abstract suspend fun findAll(offset: Int, limit: Int): List<TrackWithManga>

	@Transaction
	@Query(
		"""
		SELECT * FROM tracks
		WHERE (
			EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = tracks.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites nf WHERE nf.manga_id = tracks.manga_id AND nf.deleted_at = 0)
		)
		AND (
			(:trackHistory AND manga_id IN (SELECT manga_id FROM history WHERE deleted_at = 0))
			OR (
				:trackFavourites AND (
					manga_id IN (
						SELECT DISTINCT manga_id FROM favourites
						WHERE deleted_at = 0 AND category_id IN (
							SELECT category_id FROM favourite_categories
							WHERE (`track` = 1 OR download_new_chapters = 1) AND deleted_at = 0 AND space = 0
						)
					)
					OR (
						EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
						AND manga_id IN (
							SELECT DISTINCT pf.manga_id FROM private_favourites pf
							WHERE pf.deleted_at = 0 AND pf.category_id IN (
								SELECT category_id FROM favourite_categories
								WHERE (`track` = 1 OR download_new_chapters = 1) AND deleted_at = 0 AND space = 1
							)
						)
					)
				)
			)
		)
		AND (NOT :skipCompleted OR manga_id NOT IN (SELECT manga_id FROM manga WHERE state = 'FINISHED'))
		AND (NOT :skipUnstarted OR manga_id IN (SELECT manga_id FROM history WHERE deleted_at = 0 AND percent > 0))
		AND (NOT :skipUnread OR IFNULL(chapters_new, 0) = 0)
		ORDER BY last_check_time ASC LIMIT :limit OFFSET :offset
		""",
	)
	abstract suspend fun findAllForChecking(
		trackHistory: Boolean,
		trackFavourites: Boolean,
		skipCompleted: Boolean,
		skipUnstarted: Boolean,
		skipUnread: Boolean,
		offset: Int,
		limit: Int,
	): List<TrackWithManga>

	@Transaction
	@Query(
		"""
		SELECT * FROM tracks
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = tracks.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = tracks.manga_id AND f.deleted_at = 0)
		ORDER BY last_check_time DESC
		""",
	)
	abstract fun observeAll(): Flow<List<TrackWithManga>>

	@Query("SELECT manga_id FROM tracks")
	abstract suspend fun findAllIds(): LongArray

	@Query(
		"""
		SELECT * FROM tracks AS item WHERE feed_space = 0 AND $NORMAL_EXPORT_OWNER
		""",
	)
	abstract suspend fun findAllForSync(): List<TrackEntity>

	@Query(
		"""
		SELECT * FROM tracks AS item
		WHERE feed_space = 0 AND $NORMAL_EXPORT_OWNER
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstForBackup(limit: Int): List<TrackEntity>

	@Query(
		"""
		SELECT * FROM tracks AS item
		WHERE manga_id > :afterMangaId AND feed_space = 0
			AND $NORMAL_EXPORT_OWNER
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findAllForBackup(afterMangaId: Long, limit: Int): List<TrackEntity>

	@Query("SELECT * FROM tracks WHERE manga_id = :mangaId")
	abstract suspend fun find(mangaId: Long): TrackEntity?

	@Query("SELECT * FROM tracks WHERE manga_id IN (:mangaIds)")
	abstract suspend fun findByIds(mangaIds: Collection<Long>): List<TrackEntity>

	@Query("SELECT IFNULL((SELECT count FROM feed_counters WHERE manga_id = :mangaId AND space = :space AND space IN (0,1)),0)")
	abstract suspend fun findNewChapters(mangaId: Long, space: Int = 0): Int

	@Query("""SELECT EXISTS(SELECT 1 FROM (SELECT :mangaId AS manga_id) AS item WHERE $NORMAL_EXPORT_OWNER)""")
	abstract suspend fun canExport(mangaId: Long): Boolean

	/** A worker needs a current subscription in the selected space, independent of display mode. */
	@Query("""SELECT (:history AND EXISTS(SELECT 1 FROM history WHERE manga_id=:id AND deleted_at=0 AND space=:space))
		OR (:favourites AND EXISTS(SELECT 1 FROM favourite_categories c WHERE c.deleted_at=0
		AND c.space=:space AND (c.track=1 OR c.download_new_chapters=1) AND (
			(:space=0 AND EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id=:id AND f.category_id=c.category_id AND f.deleted_at=0))
			OR (:space=1 AND EXISTS(SELECT 1 FROM private_favourites p WHERE p.manga_id=:id AND p.category_id=c.category_id AND p.deleted_at=0)))))""")
	abstract suspend fun subscribed(id: Long, space: Int, history: Boolean, favourites: Boolean): Boolean

	@Query(
		"""
		SELECT COUNT(*) FROM tracks
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = tracks.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = tracks.manga_id AND f.deleted_at = 0)
		""",
	)
	abstract suspend fun getTracksCount(): Int

	@Query("SELECT IFNULL((SELECT count FROM feed_counters WHERE manga_id = :mangaId AND space = :space AND space IN (0,1)),0)")
	abstract fun observeNewChapters(mangaId: Long, space: Int = 0): Flow<Int>

	@Transaction
	@Query(
		"""
		SELECT * FROM tracks
		WHERE chapters_new > 0
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = tracks.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = tracks.manga_id AND f.deleted_at = 0)
			)
		ORDER BY last_chapter_date DESC
		""",
	)
	abstract fun observeUpdatedManga(): Flow<List<MangaWithTrack>>

	fun observeUpdatedManga(
		limit: Int,
		filterOptions: Set<ListFilterOption>,
	): Flow<List<MangaWithTrack>> = observeMangaImpl(
		MangaQueryBuilder("tracks", this)
			.where("chapters_new > 0")
			.where(PRIVATE_SAFE_CONDITION)
			.filters(filterOptions)
			.limit(limit)
			.orderBy("last_chapter_date DESC")
			.build(),
	)

	fun observeAllTracks(
		limit: Int,
		filterOptions: Set<ListFilterOption>,
	): Flow<List<MangaWithTrack>> = observeMangaImpl(
		MangaQueryBuilder("tracks", this)
			.where(PRIVATE_SAFE_CONDITION)
			.filters(filterOptions)
			.limit(limit)
			.orderBy("last_chapter_date DESC")
			.build(),
	)

	@Query("DELETE FROM tracks")
	protected abstract suspend fun clearTracks()

	@Transaction
	open suspend fun clear() {
		clearCounters()
		clearTracks()
	}

	@Query("UPDATE tracks SET chapters_new = 0")
	protected abstract suspend fun clearProjection()

	@Query("DELETE FROM feed_counters WHERE space = 0")
	protected abstract suspend fun clearNormal()

	@Transaction
	open suspend fun clearCounters() {
		clearNormal()
		clearProjection()
	}

	suspend fun clearCounter(mangaId: Long, space: Int = 0) = setCounter(mangaId, 0, space)

	@Query("UPDATE tracks SET chapters_new = :count WHERE manga_id = :mangaId")
	protected abstract suspend fun projectNormal(mangaId: Long, count: Int)

	@Upsert
	protected abstract suspend fun writeCounter(counter: FeedCounter)

	@Transaction
	open suspend fun setCounter(mangaId: Long, count: Int, space: Int = 0) {
		require(space in 0..1)
		writeCounter(FeedCounter(mangaId, space, count))
		if (space == 0) projectNormal(mangaId, count)
	}

	@Query("UPDATE feed_counters SET manga_id = :target WHERE manga_id = :source AND space != 0")
	abstract suspend fun rekeyProtectedCounters(source: Long, target: Long)

	@Query("DELETE FROM tracks WHERE manga_id = :mangaId")
	protected abstract suspend fun deleteTrack(mangaId: Long)

	@Query("DELETE FROM feed_counters WHERE manga_id = :mangaId AND space = 0")
	protected abstract suspend fun deleteNormal(mangaId: Long)

	@Transaction
	open suspend fun delete(mangaId: Long) {
		deleteNormal(mangaId)
		deleteTrack(mangaId)
	}

	@Query("DELETE FROM tracks WHERE manga_id NOT IN (SELECT manga_id FROM history WHERE history.deleted_at = 0 UNION SELECT manga_id FROM favourites WHERE favourites.deleted_at = 0 AND category_id IN (SELECT category_id FROM favourite_categories WHERE favourite_categories.deleted_at = 0 AND track = 1) UNION SELECT manga_id FROM private_favourites WHERE private_favourites.deleted_at = 0 AND EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0) UNION SELECT manga_id FROM track_logs)")
	protected abstract suspend fun collectTracks()

	@Query("DELETE FROM feed_counters WHERE space = 0 AND manga_id NOT IN (SELECT manga_id FROM tracks)")
	protected abstract suspend fun collectNormal()

	@Transaction
	open suspend fun gc() {
		collectTracks()
		collectNormal()
	}

	@Upsert
	protected abstract suspend fun writeTrack(entity: TrackEntity)

	@Transaction
	open suspend fun upsert(entity: TrackEntity) {
		writeTrack(entity)
		writeCounter(FeedCounter(entity.mangaId, 0, entity.newChapters))
	}

	@Transaction
	@RawQuery(observedEntities = [TrackEntity::class, FavouriteEntity::class, PrivateFavouriteEntity::class, FavouriteCategoryEntity::class])
	protected abstract fun observeMangaImpl(query: SupportSQLiteQuery): Flow<List<MangaWithTrack>>

	override fun getCondition(option: ListFilterOption): String? = when (option) {
		ListFilterOption.Macro.FAVORITE -> "EXISTS(SELECT * FROM favourites WHERE favourites.manga_id = tracks.manga_id)"
		is ListFilterOption.Favorite -> "EXISTS(SELECT * FROM favourites WHERE favourites.manga_id = tracks.manga_id AND favourites.category_id = ${option.category.id})"
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE manga_tags.manga_id = tracks.manga_id AND tag_id = ${option.tagId})"
		ListFilterOption.Macro.NSFW -> "(SELECT nsfw FROM manga WHERE manga.manga_id = tracks.manga_id) = 1"
		is ListFilterOption.State -> option.state?.let {
			"(SELECT state FROM manga WHERE manga.manga_id = tracks.manga_id) = ${DatabaseUtils.sqlEscapeString(it.name)}"
		}

		else -> null
	}

	private companion object {
		val PRIVATE_SAFE_CONDITION =
			"(" + PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL +
				" OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = tracks.manga_id AND pf.deleted_at = 0) " +
				"OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = tracks.manga_id AND f.deleted_at = 0))"
	}
}
