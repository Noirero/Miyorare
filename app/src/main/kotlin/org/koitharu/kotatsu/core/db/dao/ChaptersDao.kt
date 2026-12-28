package org.koitharu.kotatsu.core.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.core.db.DetailsCachePolicy
import org.koitharu.kotatsu.core.db.entity.ChapterEntity
import org.koitharu.kotatsu.details.data.ReleasePredictionBranch
import org.koitharu.kotatsu.details.data.ReleasePredictionDate

data class ChapterLogicalCount(
	val mangaId: Long,
	val chapterCount: Int,
)

data class ChapterUnreadAfterCurrent(
	val mangaId: Long,
	val chapterId: Long,
	val unreadCount: Int,
)

@Dao
abstract class ChaptersDao {

	@Query("SELECT * FROM chapters WHERE manga_id = :mangaId ORDER BY `index` ASC")
	abstract suspend fun findAll(mangaId: Long): List<ChapterEntity>

	@Query("SELECT * FROM chapters WHERE manga_id = :mangaId ORDER BY `index` ASC")
	abstract fun observeAll(mangaId: Long): Flow<List<ChapterEntity>>

	@Query("SELECT * FROM chapters WHERE manga_id IN (:mangaIds) ORDER BY manga_id, `index` ASC")
	abstract suspend fun findAll(mangaIds: Collection<Long>): List<ChapterEntity>

	@Query(
		"""
		SELECT DISTINCT c.manga_id AS mangaId, c.source, c.branch,
			CASE WHEN TRIM(c.scanlator) = '' THEN NULL ELSE TRIM(c.scanlator) END AS scanlator
		FROM chapters c INNER JOIN manga m ON m.manga_id = c.manga_id
		WHERE c.manga_id IN (:mangaIds) AND c.source = m.source
			AND c.upload_date > 0 AND c.upload_date <= :nowMillis
		ORDER BY c.manga_id, c.branch, scanlator
		""",
	)
	abstract suspend fun findReleasePredictionBranches(
		mangaIds: Collection<Long>,
		nowMillis: Long,
	): List<ReleasePredictionBranch>

	/** Bounded UNION queries return recent source events, never whole chapter histories. */
	@RawQuery
	abstract suspend fun findReleasePredictionDates(
		query: SupportSQLiteQuery,
	): List<ReleasePredictionDate>

	@Query("SELECT url FROM chapters WHERE manga_id = :mangaId AND chapter_id = :chapterId LIMIT 1")
	abstract suspend fun findChapterUrl(mangaId: Long, chapterId: Long): String?

	@Query(
		"""
		SELECT manga_id AS mangaId, MAX(branch_count) AS chapterCount
		FROM (
			SELECT manga_id, branch, COUNT(*) AS branch_count
			FROM chapters
			WHERE manga_id IN (:mangaIds)
			GROUP BY manga_id, branch
		) AS branch_counts
		GROUP BY manga_id
		""",
	)
	abstract suspend fun findLogicalCounts(mangaIds: Collection<Long>): List<ChapterLogicalCount>

	@Query(
		"""
		SELECT cur.manga_id AS mangaId,
			cur.chapter_id AS chapterId,
			(
				SELECT COUNT(*)
				FROM chapters AS candidate
				WHERE candidate.manga_id = cur.manga_id
					AND candidate.branch IS cur.branch
					AND candidate.`index` > cur.`index`
			) AS unreadCount
		FROM chapters AS cur
		WHERE cur.manga_id IN (:mangaIds)
			AND cur.chapter_id IN (:chapterIds)
		""",
	)
	abstract suspend fun findUnreadAfterCurrent(
		mangaIds: Collection<Long>,
		chapterIds: Collection<Long>,
	): List<ChapterUnreadAfterCurrent>

	@Query("SELECT COUNT(*) FROM chapters WHERE manga_id = :mangaId")
	abstract suspend fun count(mangaId: Long): Int

	@Query("SELECT EXISTS(SELECT 1 FROM chapters WHERE manga_id = :mangaId LIMIT 1)")
	abstract suspend fun hasAny(mangaId: Long): Boolean

	@Query("DELETE FROM chapters WHERE manga_id = :mangaId")
	protected abstract suspend fun deleteAll(mangaId: Long)

	@Query("INSERT OR IGNORE INTO private_chapter_cache(manga_id) VALUES (:mangaId)")
	abstract suspend fun markPrivateCache(mangaId: Long)

	@Query("""DELETE FROM private_chapter_cache WHERE NOT EXISTS
		(SELECT 1 FROM chapters c WHERE c.manga_id = private_chapter_cache.manga_id)""")
	protected abstract suspend fun clearExpiredOrigins()

	@Query("""DELETE FROM private_chapter_cache WHERE manga_id IN (:ids) AND NOT EXISTS
		(SELECT 1 FROM chapters c WHERE c.manga_id = private_chapter_cache.manga_id)""")
	protected abstract suspend fun clearExpiredOrigins(ids: Collection<Long>)

	/** Cached chapters are internal data; Private membership pins them just like History/Normal. */
	@Query(
		"""
		DELETE FROM chapters
		WHERE manga_id NOT IN (SELECT manga_id FROM history WHERE deleted_at = 0)
			AND manga_id NOT IN (SELECT manga_id FROM favourites WHERE deleted_at = 0)
			AND manga_id NOT IN (SELECT manga_id FROM private_favourites WHERE deleted_at = 0)
			AND manga_id NOT IN (
				SELECT manga_id FROM manga
				WHERE preserved_to_manga_id IS NOT NULL OR (chapters_initialized = 1 AND details_updated_at >= :recentDetailsCutoff)
			)
		""",
	)
	protected abstract suspend fun gcAll(recentDetailsCutoff: Long)

	@Transaction
	open suspend fun gc() {
		gc(DetailsCachePolicy.recentDetailsCutoff())
	}

	@Transaction
	open suspend fun gc(recentDetailsCutoff: Long) {
		resetInitializedForGcAll(recentDetailsCutoff)
		gcAll(recentDetailsCutoff)
		clearExpiredOrigins()
	}

	/**
	 * Interactive removals already know which manga changed. Limit cache GC to those ids instead of
	 * scanning the entire chapters table; chunking keeps large Select All operations below SQLite's
	 * bind-parameter limit.
	 */
	@Transaction
	open suspend fun gc(mangaIds: Collection<Long>) {
		// A targeted GC represents an explicit ownership/history removal for these ids. Preserve the
		// old purge semantics (especially Private isolation) while global routine GC keeps recent
		// Extension Details snapshots.
		gc(mangaIds, Long.MAX_VALUE)
	}

	@Transaction
	open suspend fun gc(mangaIds: Collection<Long>, recentDetailsCutoff: Long) {
		if (mangaIds.isEmpty()) return
		for (chunk in mangaIds.chunked(GC_CHUNK_SIZE)) {
			resetInitializedForGcChunk(chunk, recentDetailsCutoff)
			gcChunk(chunk, recentDetailsCutoff)
			clearExpiredOrigins(chunk)
		}
	}

	@Query(
		"""
		UPDATE manga
		SET chapters_initialized = 0
		WHERE manga_id IN (
			SELECT DISTINCT manga_id FROM chapters
			WHERE manga_id NOT IN (SELECT manga_id FROM history WHERE deleted_at = 0)
				AND manga_id NOT IN (SELECT manga_id FROM favourites WHERE deleted_at = 0)
				AND manga_id NOT IN (SELECT manga_id FROM private_favourites WHERE deleted_at = 0)
				AND manga_id NOT IN (
					SELECT manga_id FROM manga
					WHERE preserved_to_manga_id IS NOT NULL OR (chapters_initialized = 1 AND details_updated_at >= :recentDetailsCutoff)
				)
		)
		""",
	)
	protected abstract suspend fun resetInitializedForGcAll(recentDetailsCutoff: Long)

	@Query(
		"""
		UPDATE manga
		SET chapters_initialized = 0
		WHERE manga_id IN (
			SELECT DISTINCT manga_id FROM chapters
			WHERE manga_id IN (:mangaIds)
				AND manga_id NOT IN (SELECT manga_id FROM history WHERE deleted_at = 0)
				AND manga_id NOT IN (SELECT manga_id FROM favourites WHERE deleted_at = 0)
				AND manga_id NOT IN (SELECT manga_id FROM private_favourites WHERE deleted_at = 0)
				AND manga_id NOT IN (
					SELECT manga_id FROM manga
					WHERE preserved_to_manga_id IS NOT NULL OR (chapters_initialized = 1 AND details_updated_at >= :recentDetailsCutoff)
				)
		)
		""",
	)
	protected abstract suspend fun resetInitializedForGcChunk(
		mangaIds: Collection<Long>,
		recentDetailsCutoff: Long,
	)

	@Query(
		"""
		DELETE FROM chapters
		WHERE manga_id IN (:mangaIds)
			AND manga_id NOT IN (SELECT manga_id FROM history WHERE deleted_at = 0)
			AND manga_id NOT IN (SELECT manga_id FROM favourites WHERE deleted_at = 0)
			AND manga_id NOT IN (SELECT manga_id FROM private_favourites WHERE deleted_at = 0)
			AND manga_id NOT IN (
				SELECT manga_id FROM manga
				WHERE preserved_to_manga_id IS NOT NULL OR (chapters_initialized = 1 AND details_updated_at >= :recentDetailsCutoff)
			)
		""",
	)
	protected abstract suspend fun gcChunk(
		mangaIds: Collection<Long>,
		recentDetailsCutoff: Long,
	)

	@Transaction
	open suspend fun replaceAll(mangaId: Long, entities: Collection<ChapterEntity>) {
		deleteAll(mangaId)
		insert(entities)
		// A refresh or import can retain old chapters. Only an empty cache retires its origin.
		if (entities.isEmpty()) clearExpiredOrigins(listOf(mangaId))
		markInitialized(mangaId)
	}

	@Query("UPDATE manga SET chapters_initialized = 1 WHERE manga_id = :mangaId")
	protected abstract suspend fun markInitialized(mangaId: Long)

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	protected abstract suspend fun insert(entities: Collection<ChapterEntity>)

	private companion object {
		const val GC_CHUNK_SIZE = 500
	}
}
