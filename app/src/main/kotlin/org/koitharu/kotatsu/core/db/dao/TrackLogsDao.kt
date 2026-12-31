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
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.tracker.data.FeedCounter
import org.koitharu.kotatsu.tracker.data.HeldFeedRow
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.data.TrackLogWithManga

private const val NORMAL_LOG = """space = 0 AND (
	EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0)
	OR (NOT EXISTS(SELECT 1 FROM private_favourites p WHERE p.manga_id = track_logs.manga_id AND p.deleted_at = 0)
	AND NOT EXISTS(SELECT 1 FROM history h WHERE h.manga_id = track_logs.manga_id AND h.space != 0)))"""
internal const val PRIVATE_FEED_OWNERS = """SELECT p.manga_id FROM private_favourites p
	JOIN favourite_categories c USING(category_id) WHERE p.deleted_at=0 AND c.deleted_at=0 AND c.space=1"""
private const val PRIVATE_LOG = "space = 1 AND manga_id IN ($PRIVATE_FEED_OWNERS)"

class ReviewTitle(val id: Long, val title: String, val source: String, val url: String)

@Dao
abstract class TrackLogsDao : MangaQueryBuilder.ConditionCallback {

	fun observeAll(
		limit: Int,
		filterOptions: Set<ListFilterOption>,
	): Flow<List<TrackLogWithManga>> = observeAllImpl(
		MangaQueryBuilder("track_logs", this)
			.where(NORMAL_LOG)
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
			.where(PRIVATE_LOG)
			.filters(filterOptions)
			.limit(limit)
			.orderBy("created_at DESC, id DESC")
			.build(),
	)

	@Query("DELETE FROM track_logs WHERE space = :space AND (($NORMAL_LOG) OR ($PRIVATE_LOG))")
	protected abstract suspend fun clearOwned(space: Int)

	@Query("SELECT * FROM track_logs WHERE id = :id AND space = :space AND (($NORMAL_LOG) OR ($PRIVATE_LOG))")
	abstract suspend fun findOwned(id: Long, space: Int): TrackLogEntity?

	@Query("INSERT OR IGNORE INTO feed_deletions SELECT event_id FROM track_logs WHERE $NORMAL_LOG AND (:id IS NULL OR id = :id)")
	protected abstract suspend fun recordDeletion(id: Long?)

	@Transaction
	open suspend fun clear(space: Int) {
		require(space in 0..1)
		if (space == 0) recordDeletion(null)
		clearOwned(space)
	}

	@Query("SELECT identity FROM feed_deletions")
	abstract suspend fun deletions(): List<String>

	@Query("SELECT EXISTS(SELECT 1 FROM feed_deletions WHERE identity = :identity)")
	abstract suspend fun wasDeleted(identity: String): Boolean

	@Query("DELETE FROM feed_deletions WHERE identity = :identity")
	abstract suspend fun undoDeletion(identity: String)

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	abstract suspend fun hold(row: HeldFeedRow)

	@Query("SELECT * FROM feed_quarantine ORDER BY `key`")
	abstract suspend fun heldForReview(): List<HeldFeedRow>

	@Query("SELECT manga_id AS id, title, source, url FROM manga WHERE manga_id IN (:ids)")
	abstract suspend fun reviewTitles(ids: List<Long>): List<ReviewTitle>

	@Query("SELECT * FROM track_logs WHERE space = -1 ORDER BY created_at DESC, id DESC")
	abstract suspend fun logsForReview(): List<TrackLogEntity>

	@Query("SELECT * FROM feed_counters WHERE space = -1 ORDER BY manga_id")
	abstract suspend fun countersForReview(): List<FeedCounter>

	@Query("DELETE FROM feed_quarantine WHERE `key` = :key AND payload = :payload")
	abstract suspend fun removeHeld(key: String, payload: String): Int

	@Query("DELETE FROM feed_counters WHERE manga_id = :id AND space = -1 AND count = :count")
	abstract suspend fun removeLegacyCounter(id: Long, count: Int): Int

	@Query("DELETE FROM track_logs WHERE id = :id AND space = -1 AND event_id = :event")
	abstract suspend fun removeUnknown(id: Long, event: String): Int

	@Query("""UPDATE track_logs SET space = :space, event_id = :identity
		WHERE id = :id AND space = -1 AND event_id = :event AND :space IN (0,1)""")
	abstract suspend fun assignUnknown(id: Long, event: String, space: Int, identity: String): Int

	@Query("SELECT * FROM track_logs WHERE $NORMAL_LOG")
	abstract suspend fun findAllForSync(): List<TrackLogEntity>

	@Query(
		"""
		SELECT * FROM track_logs AS item
		WHERE space = 0 AND $NORMAL_EXPORT_OWNER
		ORDER BY id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstForBackup(limit: Int): List<TrackLogEntity>

	@Query(
		"""
		SELECT * FROM track_logs AS item
		WHERE id > :afterId AND space = 0
			AND $NORMAL_EXPORT_OWNER
		ORDER BY id
		LIMIT :limit
		""",
	)
	abstract suspend fun findAllForBackup(afterId: Long, limit: Int): List<TrackLogEntity>

	@Query("SELECT DISTINCT manga_id FROM track_logs")
	abstract suspend fun findMangaIds(): LongArray

	@Query("SELECT * FROM track_logs WHERE manga_id = :mangaId ORDER BY id")
	abstract suspend fun findAllForManga(mangaId: Long): List<TrackLogEntity>

	@Insert
	abstract suspend fun insert(entity: TrackLogEntity): Long

	@Query("UPDATE track_logs SET manga_id = :target, chapter_ids = :chapters WHERE id = :id")
	abstract suspend fun rekey(id: Long, target: Long, chapters: String)

	@Query("SELECT * FROM track_logs WHERE event_id = :eventId")
	abstract suspend fun findEvent(eventId: String): TrackLogEntity?

	@Query("DELETE FROM track_logs WHERE id = :id AND space = :space AND (($NORMAL_LOG) OR ($PRIVATE_LOG))")
	protected abstract suspend fun deleteOwned(id: Long, space: Int): Int

	@Transaction
	open suspend fun delete(id: Long, space: Int): Int {
		if (space == 0) recordDeletion(id)
		return deleteOwned(id, space)
	}

	@Query("SELECT * FROM track_logs WHERE id = :id")
	abstract suspend fun findById(id: Long): TrackLogEntity?

	@Query("UPDATE track_logs SET unread = 0 WHERE manga_id = :mangaId AND unread = 1 AND space = :space AND space IN (0,1)")
	abstract suspend fun markAsRead(mangaId: Long, space: Int)

	@Query("SELECT id FROM track_logs WHERE manga_id = :mangaId AND unread = 1 AND space = :space AND space IN (0,1)")
	abstract suspend fun findUnreadIds(mangaId: Long, space: Int = 0): LongArray

	@Query("SELECT * FROM track_logs WHERE manga_id = :mangaId AND unread = 1 AND space = :space AND space IN (0,1)")
	abstract suspend fun findUnreadByManga(mangaId: Long, space: Int = 0): List<TrackLogEntity>

	/** A partial or malformed list is not evidence that the whole event was read. */
	@Transaction
	open suspend fun acknowledgeThrough(mangaId: Long, space: Int, readIds: Set<Long>): Boolean {
		val unread = findUnreadByManga(mangaId, space)
		var remaining = false
		for (log in unread) {
			val ids = log.chapterIds.split('\n')
			if (ids.size == log.chapters.split('\n').size && ids.distinct().size == ids.size &&
				ids.all { value -> value.toLongOrNull()?.let { it.toString() == value && it != 0L && it in readIds } == true }) {
				markLogAsRead(log.id, space)
			} else {
				remaining = true
			}
		}
		return !remaining
	}

	@Query("UPDATE track_logs SET unread = 0 WHERE id = :id AND space = :space AND space IN (0,1)")
	abstract suspend fun markLogAsRead(id: Long, space: Int)

	@Query("UPDATE track_logs SET unread = 1 WHERE id IN (:ids) AND space = :space AND space IN (0,1)")
	abstract suspend fun markUnread(ids: Collection<Long>, space: Int)

	@Query("DELETE FROM track_logs WHERE $NORMAL_LOG AND manga_id NOT IN (SELECT manga_id FROM tracks)")
	abstract suspend fun gc()

	@Query("SELECT COUNT(*) FROM track_logs")
	abstract suspend fun physicalSize(): Int

	@Query("""SELECT id FROM track_logs WHERE space = :space AND (($NORMAL_LOG) OR ($PRIVATE_LOG))
		ORDER BY created_at, id LIMIT :limit""")
	protected abstract suspend fun oldest(space: Int, limit: Int): List<Long>

	@Query("DELETE FROM track_logs WHERE id IN (:ids) AND space = :space AND space IN (0,1)")
	protected abstract suspend fun evict(ids: List<Long>, space: Int)

	/** Reserve the entire slot or evict nothing. Caller holds the insertion transaction. */
	@Transaction
	open suspend fun trim(size: Int, space: Int = 0): Boolean {
		require(space in 0..1 && size >= 0)
		val excess = physicalSize() - size
		if (excess <= 0) return true
		val victims = oldest(space, excess)
		if (victims.size != excess) return false
		for (batch in victims.chunked(500)) evict(batch, space)
		return true
	}

	@Query("SELECT COUNT(*) FROM track_logs WHERE $NORMAL_LOG")
	abstract suspend fun count(): Int

	@Query("SELECT COUNT(*) FROM track_logs WHERE unread = 1 AND space = :space AND (($NORMAL_LOG) OR ($PRIVATE_LOG))")
	abstract fun observeUnreadCount(space: Int = 0): Flow<Int>

	@Transaction
	@RawQuery(observedEntities = [TrackLogEntity::class, HistoryEntity::class, FavouriteEntity::class, PrivateFavouriteEntity::class, FavouriteCategoryEntity::class])
	protected abstract fun observeAllImpl(query: SupportSQLiteQuery): Flow<List<TrackLogWithManga>>

	override fun getCondition(option: ListFilterOption): String? = when (option) {
		ListFilterOption.Macro.FEED_UNREAD -> "track_logs.unread = 1"
		ListFilterOption.Macro.FAVORITE -> membership("")
		is ListFilterOption.Favorite -> membership(" AND f.category_id = ${option.category.id}")
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE manga_tags.manga_id = track_logs.manga_id AND tag_id = ${option.tagId})"
		ListFilterOption.Macro.NSFW -> "(SELECT nsfw FROM manga WHERE manga.manga_id = track_logs.manga_id) = 1"
		is ListFilterOption.State -> option.state?.let {
			"(SELECT state FROM manga WHERE manga.manga_id = track_logs.manga_id) = ${DatabaseUtils.sqlEscapeString(it.name)}"
		}

		else -> null
	}

	private fun membership(category: String) = """(
		(track_logs.space = 0 AND EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0 $category))
		OR (track_logs.space = 1 AND EXISTS(SELECT 1 FROM private_favourites f WHERE f.manga_id = track_logs.manga_id AND f.deleted_at = 0 $category)))"""

}
