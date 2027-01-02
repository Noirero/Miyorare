package org.koitharu.kotatsu.scrobbling.common.data

import androidx.room.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.core.db.dao.NORMAL_PERSONAL_OWNER

@Dao
abstract class ScrobblingDao {

	@Query("SELECT * FROM scrobblings WHERE scrobbler = :scrobbler AND manga_id = :mangaId")
	abstract suspend fun find(scrobbler: Int, mangaId: Long): ScrobblingEntity?

	@Query("SELECT * FROM scrobblings WHERE scrobbler = :scrobbler AND manga_id = :mangaId")
	abstract fun observe(scrobbler: Int, mangaId: Long): Flow<ScrobblingEntity?>

	@Query(
		"""
		SELECT * FROM scrobblings
		WHERE scrobbler = :scrobbler
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = scrobblings.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = scrobblings.manga_id AND f.deleted_at = 0)
			)
		""",
	)
	abstract fun observe(scrobbler: Int): Flow<List<ScrobblingEntity>>

	@Query("SELECT * FROM scrobblings WHERE manga_id = :mangaId")
	abstract suspend fun findAll(mangaId: Long): List<ScrobblingEntity>

	@Query("SELECT EXISTS(SELECT 1 FROM scrobblings WHERE manga_id = :mangaId AND (rating != 0 OR score_updated_at > 0))")
	abstract suspend fun hasRating(mangaId: Long): Boolean

	/** Reverse a persisted, explicitly selected provider association; never a title match. */
	@Query("SELECT * FROM scrobblings WHERE scrobbler = :scrobbler AND target_id = :targetId ORDER BY manga_id, id LIMIT 65")
	abstract suspend fun findByTarget(scrobbler: Int, targetId: Long): List<ScrobblingEntity>

	/** Raw association authority; does not fetch enriched tracker info or mutate tracking. */
	@Query("SELECT * FROM scrobblings WHERE manga_id = :mangaId")
	abstract fun observeAll(mangaId: Long): Flow<List<ScrobblingEntity>>

	@Query(
		"SELECT DISTINCT s2.manga_id FROM scrobblings s1 " +
			"INNER JOIN scrobblings s2 ON s1.scrobbler = s2.scrobbler " +
			"AND s1.target_id = s2.target_id AND s1.manga_id != s2.manga_id " +
			"WHERE s1.manga_id = :mangaId",
	)
	abstract suspend fun findLinkedMangaIds(mangaId: Long): LongArray

	@Upsert
	abstract suspend fun upsert(entity: ScrobblingEntity)

	@Transaction
	open suspend fun saveProviderResponse(entity: ScrobblingEntity) {
		val existing = findAll(entity.mangaId).singleOrNull { it.matchesLink(entity) }
		val edit = currentCoroutineContext()[TrackerScoreWrite]
		if (edit != null) {
			if (existing == null || !edit.link.matchesLink(existing) || !edit.accountIsCurrent()) return
			val saved = entity.copy(rating = existing.rating, scoreAccountId = existing.scoreAccountId, scoreUpdatedAt = existing.scoreUpdatedAt)
			upsert(saved)
			confirmScore(existing, edit.accountId, entity.rating, edit.startedAt)
		} else {
			upsert(if (existing == null) entity else entity.copy(
				rating = existing.rating,
				scoreAccountId = existing.scoreAccountId,
				scoreUpdatedAt = existing.scoreUpdatedAt,
			))
		}
	}

	@Transaction
	open suspend fun confirmScore(entity: ScrobblingEntity, accountId: Long, score: Float, startedAt: Long): Boolean {
		val current = findAll(entity.mangaId).singleOrNull { it.matchesLink(entity) } ?: return false
		if (accountId <= 0 || score !in 0f..1f || startedAt <= current.scoreUpdatedAt) return false
		upsert(current.copy(rating = score, scoreAccountId = accountId, scoreUpdatedAt = startedAt))
		return true
	}

	@Transaction
	open suspend fun restoreProgress(entity: ScrobblingEntity): Boolean {
		val links = findAll(entity.mangaId).filter { it.scrobbler == entity.scrobbler }
		val existing = links.singleOrNull { it.matchesLink(entity) }
		if (links.isNotEmpty() && existing == null) return false
		val restored = if (existing == null) {
			if (entity.hasVerifiedScore()) entity else entity.copy(rating = 0f, scoreAccountId = null, scoreUpdatedAt = 0L)
		} else {
			val progress = if (entity.chapter > existing.chapter) entity else existing
			val score = entity.takeIf {
				it.hasVerifiedScore() && (existing.scoreAccountId == null || it.scoreAccountId == existing.scoreAccountId) &&
					it.scoreUpdatedAt > existing.scoreUpdatedAt
			} ?: existing
			progress.copy(rating = score.rating, scoreAccountId = score.scoreAccountId, scoreUpdatedAt = score.scoreUpdatedAt)
		}
		upsert(restored)
		return true
	}

	@Query("DELETE FROM scrobblings WHERE scrobbler = :scrobbler AND manga_id = :mangaId")
	abstract suspend fun delete(scrobbler: Int, mangaId: Long)

	@Query(
		"""
		SELECT * FROM scrobblings AS item
		WHERE $NORMAL_PERSONAL_OWNER
		ORDER BY scrobbler, id, manga_id
		LIMIT :limit
		""",
	)
	protected abstract suspend fun findFirstForBackup(limit: Int): List<ScrobblingEntity>

	@Query(
		"""
		SELECT * FROM scrobblings AS item
		WHERE (
			scrobbler > :afterScrobbler OR
			(scrobbler = :afterScrobbler AND id > :afterId) OR
			(scrobbler = :afterScrobbler AND id = :afterId AND manga_id > :afterMangaId)
		)
			AND $NORMAL_PERSONAL_OWNER
		ORDER BY scrobbler, id, manga_id
		LIMIT :limit
		""",
	)
	protected abstract suspend fun findAllForBackup(
		afterScrobbler: Int,
		afterId: Int,
		afterMangaId: Long,
		limit: Int,
	): List<ScrobblingEntity>

	fun dumpEnabled(): Flow<ScrobblingEntity> = flow {
		val window = 256
		var cursor: Triple<Int, Int, Long>? = null
		while (currentCoroutineContext().isActive) {
			val list = cursor?.let { (scrobbler, id, mangaId) ->
				findAllForBackup(scrobbler, id, mangaId, window)
			} ?: findFirstForBackup(window)
			if (list.isEmpty()) break
			list.forEach { emit(it) }
			val last = list.last()
			cursor = Triple(last.scrobbler, last.id, last.mangaId)
		}
	}
}

