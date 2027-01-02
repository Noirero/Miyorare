package org.koitharu.kotatsu.details.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.core.db.dao.NORMAL_PERSONAL_OWNER
import org.koitharu.kotatsu.backup.local.data.model.ChapterRatingBackupRow
import org.koitharu.kotatsu.core.db.dao.NORMAL_RATING_EXPORT_OWNER

@Dao
abstract class ChapterRatingsDao {
	@Query("SELECT * FROM chapter_ratings WHERE manga_id = :mangaId AND space = :space AND rating IS NOT NULL")
	abstract fun observe(mangaId: Long, space: Int): Flow<List<ChapterRatingEntity>>

	@Query("SELECT * FROM chapter_ratings WHERE manga_id = :mangaId AND space = :space AND source = :source AND url = :url")
	abstract suspend fun find(mangaId: Long, space: Int, source: String, url: String): ChapterRatingEntity?

	@Query("SELECT * FROM chapter_ratings WHERE manga_id = :mangaId AND space = :space ORDER BY source, url")
	abstract suspend fun findAll(mangaId: Long, space: Int): List<ChapterRatingEntity>

	@Query("SELECT EXISTS(SELECT 1 FROM chapter_ratings WHERE manga_id = :mangaId AND rating IS NOT NULL)")
	abstract suspend fun hasRating(mangaId: Long): Boolean

	@Query("SELECT count(*) FROM chapter_ratings WHERE space = :space AND rating IS NOT NULL")
	internal abstract suspend fun countRated(space: Int): Int

	@Query("""
		SELECT r.*, item.source AS manga_source, item.url AS manga_url
		FROM chapter_ratings r JOIN manga item ON item.manga_id = r.manga_id
		WHERE r.space = 0 AND $NORMAL_RATING_EXPORT_OWNER
		ORDER BY r.manga_id, r.source, r.url
	""")
	internal abstract suspend fun normalBackup(): List<ChapterRatingBackupRow>

	@Query("""
		SELECT EXISTS (
			SELECT 1 FROM manga AS item JOIN chapters r ON r.manga_id = item.manga_id
			WHERE r.manga_id = :mangaId AND r.source = :source AND r.url = :url
			AND ($NORMAL_RATING_EXPORT_OWNER OR (:restoredParent AND $NORMAL_PERSONAL_OWNER))
		)
	""")
	internal abstract suspend fun hasNormalChapter(mangaId: Long, source: String, url: String, restoredParent: Boolean): Boolean

	@Query("""
		SELECT r.*, item.source AS manga_source, item.url AS manga_url
		FROM chapter_ratings r JOIN manga item ON item.manga_id = r.manga_id
		WHERE r.space = 1
		ORDER BY r.manga_id, r.source, r.url
	""")
	internal abstract suspend fun privateBackup(): List<ChapterRatingBackupRow>

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	abstract suspend fun insertIfAbsent(rating: ChapterRatingEntity): Long

	@Upsert
	protected abstract suspend fun upsert(rating: ChapterRatingEntity)

	@Transaction
	open suspend fun edit(mangaId: Long, space: Int, key: ChapterPersonalKey, rating: Int?) {
		val existing = find(mangaId, space, key.source, key.url)
		if (existing?.rating == rating) return
		val timestamp = maxOf(System.currentTimeMillis(), (existing?.updatedAt ?: 0) + 1)
		upsert(ChapterRatingEntity(mangaId, space, key.source, key.url, rating, timestamp))
	}

	@Transaction
	open suspend fun restore(row: ChapterRatingEntity) {
		val current = find(row.mangaId, row.space, row.source, row.url)
		if (current == null || row.updatedAt > current.updatedAt) upsert(row)
	}
}
