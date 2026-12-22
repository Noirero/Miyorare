package org.koitharu.kotatsu.readerjourney.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.readerjourney.domain.ReaderJourneyRules
import org.koitharu.kotatsu.readerjourney.domain.JourneyHistory
import org.koitharu.kotatsu.readerjourney.domain.JourneyHistoryRow

@Dao
abstract class ReaderJourneyDao {

	@Query("SELECT * FROM reader_journey_profile WHERE id = 0")
	abstract suspend fun getProfile(): ReaderJourneyProfileEntity?

	@Query("SELECT * FROM reader_journey_profile WHERE id = 0")
	abstract fun observeProfile(): Flow<ReaderJourneyProfileEntity?>


	@Query("SELECT * FROM reader_journey_chapters ORDER BY manga_id, chapter_id")
	abstract suspend fun getAllChapterAwards(): List<ReaderJourneyChapterEntity>

	@Query("SELECT * FROM reader_journey_chapters WHERE verified_normal = 1 " +
		"AND (NOT EXISTS(SELECT 1 FROM private_favourites p WHERE p.manga_id = reader_journey_chapters.manga_id AND p.deleted_at = 0) " +
		"OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = reader_journey_chapters.manga_id AND f.deleted_at = 0)) " +
		"ORDER BY manga_id, chapter_id")
	abstract suspend fun normalAwardsForExport(): List<ReaderJourneyChapterEntity>

	@Query(
		"SELECT * FROM private_journey_chapters WHERE :afterId IS NULL OR manga_id > :afterId " +
			"OR (manga_id = :afterId AND chapter_id > :afterChapter) ORDER BY manga_id, chapter_id LIMIT :limit",
	)
	abstract suspend fun privateAwardsForBackup(
		limit: Int,
		afterId: Long?,
		afterChapter: Long?,
	): List<ReaderJourneyChapterEntity>

	@Query("SELECT * FROM private_journey_chapters WHERE manga_id = :mangaId AND chapter_id = :chapterId")
	protected abstract suspend fun findPrivate(mangaId: Long, chapterId: Long): ReaderJourneyChapterEntity?

	@Upsert
	protected abstract suspend fun upsertPrivate(row: PrivateJourneyChapter)

	@Transaction
	open suspend fun mergePrivateAward(remote: ReaderJourneyChapterEntity) {
		val local = findPrivate(remote.mangaId, remote.chapterId)
		val merged = local?.let { strongest(it, remote) } ?: remote
		upsertPrivate(PrivateJourneyChapter(merged.copy(verifiedNormal = false)))
	}

	/** No Normal profile write, milestone, notification or sync invalidation. */
	@Transaction
	open suspend fun awardPrivate(row: ReaderJourneyChapterEntity) {
		val old = findPrivate(row.mangaId, row.chapterId)
		if (old != null && old.completionCount > ReaderJourneyRules.MAX_REREAD_AWARDS) return
		val next = old?.copy(
			completionCount = old.completionCount + 1,
			awardedXp = old.awardedXp + ReaderJourneyRules.REREAD_XP,
			lastCompletedAt = maxOf(old.lastCompletedAt, row.lastCompletedAt),
		) ?: row.copy(verifiedNormal = false)
		upsertPrivate(PrivateJourneyChapter(next))
	}

	@Query("SELECT IFNULL(SUM(awarded_xp), 0) FROM private_journey_chapters")
	abstract fun observePrivateXp(): Flow<Long>

	@Query(
		"""
		SELECT is_novel AS novel, completion_count AS completions, awarded_xp AS xp,
			first_completed_at AS firstAt, last_completed_at AS latestAt
		FROM reader_journey_chapters WHERE verified_normal = 1
		ORDER BY last_completed_at DESC, manga_id, chapter_id LIMIT 30
		""",
	)
	protected abstract suspend fun normalHistoryRows(): List<JourneyHistoryRow>

	@Query(
		"""
		SELECT IFNULL(SUM(CASE WHEN is_novel = 0 THEN awarded_xp - (completion_count - 1) ELSE 0 END), 0) AS manga,
			IFNULL(SUM(CASE WHEN is_novel = 1 THEN awarded_xp - (completion_count - 1) ELSE 0 END), 0) AS novel,
			IFNULL(SUM(completion_count - 1), 0) AS rereads
		FROM reader_journey_chapters WHERE verified_normal = 1
		""",
	)
	protected abstract suspend fun normalTotals(): JourneyTotals

	@Transaction
	open suspend fun normalHistory(): JourneyHistory {
		val sums = normalTotals()
		return JourneyHistory(getProfile()?.totalXp ?: 0L, sums.manga, sums.novel, sums.rereads, normalHistoryRows())
	}

	@Query(
		"""
		SELECT is_novel AS novel, completion_count AS completions, awarded_xp AS xp,
			first_completed_at AS firstAt, last_completed_at AS latestAt
		FROM private_journey_chapters
		ORDER BY last_completed_at DESC, manga_id, chapter_id LIMIT 30
		""",
	)
	protected abstract suspend fun privateHistoryRows(): List<JourneyHistoryRow>

	@Query(
		"""
		SELECT IFNULL(SUM(CASE WHEN is_novel = 0 THEN awarded_xp - (completion_count - 1) ELSE 0 END), 0) AS manga,
			IFNULL(SUM(CASE WHEN is_novel = 1 THEN awarded_xp - (completion_count - 1) ELSE 0 END), 0) AS novel,
			IFNULL(SUM(completion_count - 1), 0) AS rereads
		FROM private_journey_chapters
		""",
	)
	protected abstract suspend fun privateTotals(): JourneyTotals

	@Transaction
	open suspend fun privateHistory(): JourneyHistory {
		val sums = privateTotals()
		return JourneyHistory(sums.manga + sums.novel + sums.rereads, sums.manga, sums.novel, sums.rereads, privateHistoryRows())
	}

	@Query("SELECT MIN(first_completed_at) FROM reader_journey_chapters WHERE first_completed_at > 0")
	abstract suspend fun firstCompletion(): Long?

	@Query("SELECT * FROM reader_journey_achievements ORDER BY unlocked_at, achievement_id")
	abstract suspend fun getAllAchievements(): List<ReaderJourneyAchievementEntity>

	@Query("SELECT COUNT(DISTINCT manga_id) FROM reader_journey_chapters")
	abstract suspend fun countDistinctCompletedTitles(): Long

	@Query("SELECT * FROM reader_journey_achievements WHERE achievement_id = :achievementId LIMIT 1")
	protected abstract suspend fun findAchievement(achievementId: String): ReaderJourneyAchievementEntity?

	@Upsert
	protected abstract suspend fun upsertAchievement(entity: ReaderJourneyAchievementEntity)

	/** Achievement sync/restore is monotonic: once unlocked, keep the earliest known unlock time. */
	@Transaction
	open suspend fun mergeAchievement(remote: ReaderJourneyAchievementEntity): Boolean {
		val local = findAchievement(remote.achievementId)
		upsertAchievement(
			if (local == null) remote else local.copy(
				unlockedAt = minPositive(local.unlockedAt, remote.unlockedAt),
			),
		)
		return local == null
	}

	@Query(
		"""
		SELECT * FROM reader_journey_chapters
		WHERE manga_id = :mangaId AND chapter_id = :chapterId
		""",
	)
	protected abstract suspend fun findChapterAward(
		mangaId: Long,
		chapterId: Long,
	): ReaderJourneyChapterEntity?

	@Upsert
	protected abstract suspend fun upsertChapterAward(entity: ReaderJourneyChapterEntity)

	@Upsert
	protected abstract suspend fun upsertProfile(entity: ReaderJourneyProfileEntity)

	/**
	 * Cross-device/local-backup restore is monotonic. The same logical chapter completion converges
	 * by taking the strongest known state instead of adding two devices' XP together.
	 */
	@Transaction
	open suspend fun mergeChapterAward(remote: ReaderJourneyChapterEntity) {
		val local = findChapterAward(remote.mangaId, remote.chapterId)
		if (local == null) {
			upsertChapterAward(remote)
			return
		}
		upsertChapterAward(strongest(local, remote))
	}

	private fun strongest(local: ReaderJourneyChapterEntity, remote: ReaderJourneyChapterEntity) =
		local.copy(
			isNovel = local.isNovel || remote.isNovel,
			readingUnits = maxOf(local.readingUnits, remote.readingUnits),
			completionCount = maxOf(local.completionCount, remote.completionCount),
			awardedXp = maxOf(local.awardedXp, remote.awardedXp),
			firstCompletedAt = minPositive(local.firstCompletedAt, remote.firstCompletedAt),
			lastCompletedAt = maxOf(local.lastCompletedAt, remote.lastCompletedAt),
			verifiedNormal = local.verifiedNormal && remote.verifiedNormal,
		)


	@Query("SELECT IFNULL(SUM(awarded_xp), 0) FROM reader_journey_chapters")
	protected abstract suspend fun sumAwardedXp(): Long

	@Query("SELECT COUNT(*) FROM reader_journey_chapters")
	protected abstract suspend fun countCompletedChapters(): Long

	@Query("SELECT COUNT(*) FROM reader_journey_chapters WHERE is_novel = 0")
	protected abstract suspend fun countMangaChapters(): Long

	@Query("SELECT COUNT(*) FROM reader_journey_chapters WHERE is_novel = 1")
	protected abstract suspend fun countNovelChapters(): Long

	@Query("SELECT IFNULL(MAX(last_completed_at), 0) FROM reader_journey_chapters")
	protected abstract suspend fun latestCompletionAt(): Long

	/**
	 * A legacy backup can carry more XP than its shareable rows. Never demote the reader
	 * when replaying a backup or coalescing duplicate chapter keys during title migration.
	 */
	@Transaction
	open suspend fun rebuildProfileFromLedger() {
		upsertProfile(
			ReaderJourneyProfileEntity(
				totalXp = maxOf(sumAwardedXp(), getProfile()?.totalXp ?: 0L),
				completedChapters = countCompletedChapters(),
				mangaChapters = countMangaChapters(),
				novelChapters = countNovelChapters(),
				updatedAt = latestCompletionAt(),
			),
		)
	}

	@Transaction
	open suspend fun restoreLifetimeFloor(total: Long) {
		require(total in 0..Long.MAX_VALUE / 2)
		val profile = getProfile() ?: ReaderJourneyProfileEntity()
		if (total > profile.totalXp) upsertProfile(profile.copy(totalXp = total))
	}

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	protected abstract suspend fun insertProfile(entity: ReaderJourneyProfileEntity): Long

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	protected abstract suspend fun insertChapter(entity: ReaderJourneyChapterEntity): Long

	@Query(
		"""
		UPDATE reader_journey_chapters
		SET completion_count = completion_count + 1,
			awarded_xp = awarded_xp + :xp,
			last_completed_at = MAX(last_completed_at, :completedAt)
		WHERE manga_id = :mangaId
			AND chapter_id = :chapterId
			AND completion_count <= :maxRereads
		""",
	)
	protected abstract suspend fun awardReread(
		mangaId: Long,
		chapterId: Long,
		xp: Int,
		completedAt: Long,
		maxRereads: Int,
	): Int

	@Query(
		"""
		UPDATE reader_journey_profile
		SET total_xp = total_xp + :xp,
			completed_chapters = completed_chapters + :firstCompletion,
			manga_chapters = manga_chapters + :mangaCompletion,
			novel_chapters = novel_chapters + :novelCompletion,
			updated_at = :updatedAt
		WHERE id = 0
		""",
	)
	protected abstract suspend fun addToProfile(
		xp: Int,
		firstCompletion: Int,
		mangaCompletion: Int,
		novelCompletion: Int,
		updatedAt: Long,
	)

	/**
	 * Idempotent first-completion award. Existing chapters only receive the deliberately tiny
	 * reread award, capped to prevent reopening one chapter from becoming the easiest XP farm.
	 */
	@Transaction
	open suspend fun awardCompletion(
		mangaId: Long,
		chapterId: Long,
		isNovel: Boolean,
		readingUnits: Int,
		baseXp: Int,
		completedAt: Long,
	): ReaderJourneyAward {
		insertProfile(ReaderJourneyProfileEntity(updatedAt = completedAt))
		val previousTotalXp = getProfile()?.totalXp ?: 0L
		val inserted = insertChapter(
			ReaderJourneyChapterEntity(
				mangaId = mangaId,
				chapterId = chapterId,
				isNovel = isNovel,
				readingUnits = readingUnits.coerceAtLeast(0),
				completionCount = 1,
				awardedXp = baseXp.toLong(),
				firstCompletedAt = completedAt,
				lastCompletedAt = completedAt,
				verifiedNormal = true,
			),
		)
		if (inserted != -1L) {
			addToProfile(
				xp = baseXp,
				firstCompletion = 1,
				mangaCompletion = if (isNovel) 0 else 1,
				novelCompletion = if (isNovel) 1 else 0,
				updatedAt = completedAt,
			)
			return ReaderJourneyAward(
				xp = baseXp,
				isFirstCompletion = true,
				previousTotalXp = previousTotalXp,
				totalXp = previousTotalXp + baseXp,
			)
		}
		val changed = awardReread(
			mangaId = mangaId,
			chapterId = chapterId,
			xp = ReaderJourneyRules.REREAD_XP,
			completedAt = completedAt,
			maxRereads = ReaderJourneyRules.MAX_REREAD_AWARDS,
		)
		if (changed > 0) {
			addToProfile(
				xp = ReaderJourneyRules.REREAD_XP,
				firstCompletion = 0,
				mangaCompletion = 0,
				novelCompletion = 0,
				updatedAt = completedAt,
			)
			return ReaderJourneyAward(
				xp = ReaderJourneyRules.REREAD_XP,
				isFirstCompletion = false,
				previousTotalXp = previousTotalXp,
				totalXp = previousTotalXp + ReaderJourneyRules.REREAD_XP,
			)
		}
		return ReaderJourneyAward(
			xp = 0,
			isFirstCompletion = false,
			previousTotalXp = previousTotalXp,
			totalXp = previousTotalXp,
		)
	}

	@Query("DELETE FROM reader_journey_chapters")
	protected abstract suspend fun clearChapters()

	@Query("DELETE FROM reader_journey_profile")
	protected abstract suspend fun clearProfile()

	@Query("DELETE FROM reader_journey_achievements")
	protected abstract suspend fun clearAchievements()

	@Transaction
	open suspend fun clearJourney() {
		clearChapters()
		clearProfile()
		clearAchievements()
	}
}

data class ReaderJourneyAward(
	val xp: Int,
	val isFirstCompletion: Boolean,
	val previousTotalXp: Long,
	val totalXp: Long,
)

private fun minPositive(a: Long, b: Long): Long = when {
	a <= 0L -> b
	b <= 0L -> a
	else -> minOf(a, b)
}

data class JourneyTotals(val manga: Long, val novel: Long, val rereads: Long)
