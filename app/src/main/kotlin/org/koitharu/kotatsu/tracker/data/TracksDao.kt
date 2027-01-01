package org.koitharu.kotatsu.tracker.data

import android.database.DatabaseUtils
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.core.db.dao.NORMAL_EXPORT_OWNER
import org.koitharu.kotatsu.core.db.dao.PRIVATE_FEED_OWNERS
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.data.PRIVATE_ISOLATION_DISABLED
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.domain.ListFilterOption

class CheckCandidate(
	@Embedded val row: TrackWithManga,
	val origin: Int,
	val reason: Int,
	val pending: Int,
	val memberships: String,
)

private const val MEMBERSHIPS = """IFNULL((SELECT group_concat(f.category_id || ':' || f.created_at || ':' || c.track || ':' || c.download_new_chapters)
	FROM favourites f JOIN favourite_categories c USING(category_id)
	WHERE f.manga_id=item.manga_id AND f.deleted_at=0 AND c.deleted_at=0 AND c.space=0),'') || '/' ||
	IFNULL((SELECT group_concat(p.category_id || ':' || p.created_at || ':' || c.track || ':' || c.download_new_chapters)
	FROM private_favourites p JOIN favourite_categories c USING(category_id)
	WHERE p.manga_id=item.manga_id AND p.deleted_at=0 AND c.deleted_at=0 AND c.space=1),'')"""

// Keep the reason (history, favourite, or both) from selection through publication.
// Decide ambiguity before skip rules: an unread counter cannot choose the other space.
private const val CHECKS = """
	WITH reasons AS (
		SELECT item.*, $MEMBERSHIPS AS memberships,
			(:trackHistory AND EXISTS(SELECT 1 FROM history h WHERE h.manga_id=item.manga_id AND h.deleted_at=0 AND h.space=0))
			+ 2 * (:trackFavourites AND EXISTS(SELECT 1 FROM favourites f JOIN favourite_categories c USING(category_id)
				WHERE f.manga_id=item.manga_id AND f.deleted_at=0 AND c.deleted_at=0 AND c.space=0 AND (c.track OR c.download_new_chapters))) AS normal_reason,
			(:trackHistory AND EXISTS(SELECT 1 FROM history h WHERE h.manga_id=item.manga_id AND h.deleted_at=0 AND h.space=1))
			+ 2 * (:trackFavourites AND EXISTS(SELECT 1 FROM private_favourites p JOIN favourite_categories c USING(category_id)
				WHERE p.manga_id=item.manga_id AND p.deleted_at=0 AND c.deleted_at=0 AND c.space=1 AND (c.track OR c.download_new_chapters))) AS private_reason
		FROM tracks item WHERE (:onlyId IS NULL OR item.manga_id=:onlyId)
	), selected AS (
		SELECT item.*, CASE
			WHEN normal_reason>0 AND (:manual OR private_reason=0) AND $NORMAL_EXPORT_OWNER THEN 0
			WHEN NOT :manual AND normal_reason=0 AND private_reason>0 AND $PRIVATE_ISOLATION_DISABLED THEN 1
		END AS origin FROM reasons item
	)
	SELECT manga_id,last_chapter_id,chapters_new,last_check_time,last_chapter_date,last_result,last_error,feed_space,
		origin, memberships, CASE origin WHEN 0 THEN normal_reason ELSE private_reason END AS reason,
		IFNULL((SELECT count FROM feed_counters fc WHERE fc.manga_id=selected.manga_id AND fc.space=selected.origin),0) AS pending
	FROM selected WHERE origin IS NOT NULL
"""

// Updates is a Normal-only destination. Its grouping key and counter must come from
// the same space even when Private was the last writer of the shared tracker cursor.
private const val UPDATES = """(SELECT item.manga_id, item.last_chapter_id, fc.count AS chapters_new,
	item.last_check_time, IFNULL((SELECT MAX(created_at) FROM track_logs l
	WHERE l.manga_id=item.manga_id AND l.space=0),0) AS last_chapter_date,
	item.last_result,item.last_error,item.feed_space FROM tracks item
	JOIN feed_counters fc ON fc.manga_id=item.manga_id AND fc.space=0 AND fc.count>0
	WHERE $NORMAL_EXPORT_OWNER) AS tracks"""

@Dao
abstract class TracksDao : MangaQueryBuilder.ConditionCallback {

	@Query("SELECT $MEMBERSHIPS FROM (SELECT :id AS manga_id) item")
	abstract suspend fun memberships(id: Long): String

	@Query("""SELECT item.manga_id || ':' || $MEMBERSHIPS FROM manga item
		WHERE item.manga_id IN ($PRIVATE_FEED_OWNERS) ORDER BY item.manga_id""")
	abstract suspend fun privateFeedMemberships(): List<String>

	@Query("SELECT :id IN ($PRIVATE_FEED_OWNERS)")
	abstract suspend fun isPrivateFeedOwner(id: Long): Boolean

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
		"""$CHECKS
		AND (NOT :skipCompleted OR manga_id NOT IN (SELECT manga_id FROM manga WHERE state = 'FINISHED'))
		AND (NOT :skipUnstarted OR manga_id IN (SELECT manga_id FROM history WHERE deleted_at = 0 AND percent > 0 AND space=selected.origin))
		AND (NOT :skipUnread OR pending = 0)
		ORDER BY last_check_time ASC, manga_id LIMIT :limit OFFSET :offset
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
		manual: Boolean,
		onlyId: Long? = null,
	): List<CheckCandidate>

	@Transaction
	@Query(
		"""
		SELECT * FROM tracks AS item WHERE feed_space = 0 AND $NORMAL_EXPORT_OWNER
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
		SELECT * FROM $UPDATES ORDER BY last_chapter_date DESC, manga_id
		""",
	)
	abstract fun observeUpdatedManga(): Flow<List<MangaWithTrack>>

	fun observeUpdatedManga(
		limit: Int,
		filterOptions: Set<ListFilterOption>,
	): Flow<List<MangaWithTrack>> = observeMangaImpl(
		MangaQueryBuilder(UPDATES, this)
			.filters(filterOptions)
			.limit(limit)
			.orderBy("last_chapter_date DESC, manga_id")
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
		clearCounters(FavouriteSpace.NORMAL.dbValue)
		clearTracks()
	}

	@Query("UPDATE tracks SET chapters_new = 0 WHERE chapters_new != 0")
	protected abstract suspend fun clearProjection()

	@Query("DELETE FROM feed_counters WHERE space = 0")
	protected abstract suspend fun clearNormal()

	@Query("DELETE FROM feed_counters WHERE space = 1 AND manga_id IN ($PRIVATE_FEED_OWNERS)")
	protected abstract suspend fun clearPrivate()

	@Transaction
	open suspend fun clearCounters(space: Int) {
		require(space in 0..1)
		if (space == 1) {
			clearPrivate()
		} else {
			clearNormal()
			clearProjection()
		}
	}

	suspend fun clearCounter(mangaId: Long, space: Int) = setCounter(mangaId, 0, space)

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

	@Query("""DELETE FROM tracks WHERE feed_space != 1 AND manga_id NOT IN (
		SELECT manga_id FROM history WHERE deleted_at = 0
		UNION SELECT manga_id FROM favourites WHERE deleted_at = 0 AND category_id IN (
			SELECT category_id FROM favourite_categories WHERE deleted_at = 0 AND track = 1)
		UNION SELECT manga_id FROM private_favourites WHERE deleted_at = 0 AND $PRIVATE_ISOLATION_DISABLED
		UNION SELECT manga_id FROM track_logs
		UNION SELECT manga_id FROM feed_counters WHERE space != 0)""")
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

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	abstract suspend fun initialize(entity: TrackEntity)

	@Query("""UPDATE tracks SET last_chapter_id=:chapter, last_check_time=:checked,
		last_chapter_date=:date, last_result=:result, last_error=:error, feed_space=:space WHERE manga_id=:id""")
	protected abstract suspend fun updateCursor(id: Long, chapter: Long, checked: Long, date: Long, result: Int, error: String?, space: Int)

	@Transaction
	open suspend fun saveCursor(entity: TrackEntity) {
		if (find(entity.mangaId) == null) initialize(entity)
		else updateCursor(entity.mangaId, entity.lastChapterId, entity.lastCheckTime, entity.lastChapterDate,
			entity.lastResult, entity.lastError, entity.feedSpace)
	}

	@Transaction
	open suspend fun upsert(entity: TrackEntity) {
		writeTrack(entity)
		// Private updates already wrote their own counter. Do not create or rewrite a Normal row.
		if (entity.feedSpace != FavouriteSpace.PRIVATE.dbValue) {
			writeCounter(FeedCounter(entity.mangaId, FavouriteSpace.NORMAL.dbValue, entity.newChapters))
		}
	}

	@Transaction
	@RawQuery(observedEntities = [TrackEntity::class, FeedCounter::class, TrackLogEntity::class, HistoryEntity::class, FavouriteEntity::class, PrivateFavouriteEntity::class, FavouriteCategoryEntity::class])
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
		val PRIVATE_SAFE_CONDITION = NORMAL_EXPORT_OWNER.replace("item.manga_id", "tracks.manga_id")
	}
}
