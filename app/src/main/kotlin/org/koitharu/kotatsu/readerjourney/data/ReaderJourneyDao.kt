package org.koitharu.kotatsu.readerjourney.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyChapterEntity.Companion.LEGACY
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyChapterEntity.Companion.NORMAL
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyChapterEntity.Companion.PRIVATE
import org.koitharu.kotatsu.readerjourney.domain.ReaderJourneyRules

@Dao
abstract class ReaderJourneyDao {
	@Query(
		"""SELECT EXISTS(SELECT 1 FROM private_favourites WHERE manga_id = :id AND deleted_at = 0)
			AND NOT EXISTS(SELECT 1 FROM favourites WHERE manga_id = :id AND deleted_at = 0)""",
	)
	abstract suspend fun isPrivateOnly(id: Long): Boolean

	// Journey export never inherits the app-wide option to show Private in other surfaces.
	@Query(
		"""SELECT manga_id FROM private_favourites WHERE deleted_at = 0
			EXCEPT SELECT manga_id FROM favourites WHERE deleted_at = 0""",
	)
	abstract suspend fun privateOnlyIds(): List<Long>

	@Query(
		"""SELECT * FROM reader_journey_chapters c WHERE space = 0 AND (
			NOT EXISTS(SELECT 1 FROM private_favourites p WHERE p.manga_id = c.manga_id AND deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = c.manga_id AND deleted_at = 0))
			ORDER BY manga_id, chapter_id""",
	)
	abstract suspend fun normalAwardsForExport(): List<ReaderJourneyChapterEntity>

	@Query("SELECT * FROM reader_journey_profile WHERE id = 0")
	abstract suspend fun getProfile(): ReaderJourneyProfileEntity?

	@Query("SELECT * FROM reader_journey_profile WHERE id = 0")
	abstract fun observeProfile(): Flow<ReaderJourneyProfileEntity?>


	@Query("SELECT * FROM reader_journey_chapters WHERE space = 0 ORDER BY manga_id, chapter_id")
	abstract suspend fun getAllChapterAwards(): List<ReaderJourneyChapterEntity>

	@Query("SELECT * FROM reader_journey_chapters WHERE space = 2 ORDER BY manga_id, chapter_id")
	abstract suspend fun legacyAwards(): List<ReaderJourneyChapterEntity>

	@Query("SELECT * FROM reader_journey_achievements WHERE verified_normal = 1 ORDER BY unlocked_at, achievement_id")
	abstract suspend fun getAllAchievements(): List<ReaderJourneyAchievementEntity>

	@Query("SELECT COUNT(DISTINCT manga_id) FROM reader_journey_chapters WHERE space = 0")
	abstract suspend fun countDistinctCompletedTitles(): Long

	@Query("SELECT * FROM reader_journey_achievements WHERE achievement_id = :achievementId LIMIT 1")
	protected abstract suspend fun findAchievement(achievementId: String): ReaderJourneyAchievementEntity?

	@Upsert
	protected abstract suspend fun upsertAchievement(entity: ReaderJourneyAchievementEntity)

	/** Achievement sync/restore is monotonic: once unlocked, keep the earliest known unlock time. */
	@Transaction
	open suspend fun mergeAchievement(remote: ReaderJourneyAchievementEntity): Boolean {
		require(remote.verifiedNormal)
		val local = findAchievement(remote.achievementId)?.takeIf { it.verifiedNormal }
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
		WHERE manga_id = :mangaId AND chapter_id = :chapterId AND space = :space
		""",
	)
	protected abstract suspend fun findChapterAward(
		mangaId: Long,
		chapterId: Long,
		space: Int,
	): ReaderJourneyChapterEntity?

	@Query("DELETE FROM reader_journey_chapters WHERE manga_id = :mangaId AND chapter_id = :chapterId AND space = 0")
	protected abstract suspend fun removeNormal(mangaId: Long, chapterId: Long)

	@Query("DELETE FROM reader_journey_chapters WHERE manga_id = :mangaId AND chapter_id = :chapterId AND space = :space")
	protected abstract suspend fun removeAward(mangaId: Long, chapterId: Long, space: Int)

	@Query("SELECT * FROM reader_journey_chapters WHERE manga_id = :mangaId")
	abstract suspend fun awardsForTransfer(mangaId: Long): List<ReaderJourneyChapterEntity>

	@Query("SELECT EXISTS(SELECT 1 FROM reader_journey_chapters WHERE prior_keys != '' AND space IN (0,2))")
	protected abstract suspend fun hasTransfers(): Boolean

	@Query("SELECT * FROM reader_journey_chapters WHERE space IN (0,2) AND instr(prior_keys, :key) > 0 LIMIT 1")
	protected abstract suspend fun transferredAward(key: String): ReaderJourneyChapterEntity?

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
		mergeChapterAwards(listOf(remote))
	}

	@Transaction
	open suspend fun mergeChapterAwards(rows: List<ReaderJourneyChapterEntity>) {
		if (rows.isEmpty()) return
		val candidates = rows.filter { it.space != PRIVATE }
		require(candidates.all { it.space == NORMAL || it.space == LEGACY })
		if (candidates.isNotEmpty() && (candidates.any { it.priorKeys.isNotEmpty() } || hasTransfers())) {
			val local = getAllChapterAwards() + legacyAwards()
			val resolved = reconcileAwards(local + candidates)
			val kept = resolved.toHashSet()
			for (row in local) if (!kept.remove(row)) removeAward(row.mangaId, row.chapterId, row.space)
			for (row in kept) upsertChapterAward(row)
		} else {
			for (row in candidates) mergeSameKey(row)
		}
		for (row in rows) if (row.space == PRIVATE) mergeSameKey(row)
	}

	@Transaction
	open suspend fun transferAwards(mangaId: Long, target: Long, chapters: Map<Long, Long>) {
		val original = awardsForTransfer(mangaId)
		if (original.isEmpty()) return
		val moved = original.map { it.moveTo(target, chapters.getValue(it.chapterId)) }
		for (row in original) removeAward(row.mangaId, row.chapterId, row.space)
		mergeChapterAwards(moved)
		rebuildProfileFromLedger()
	}

	private suspend fun mergeSameKey(remote: ReaderJourneyChapterEntity) {
		require(remote.space in NORMAL..LEGACY)
		// An old ZIP and a new read may describe one completion, in either order.
		// A mixed record must never become exportable.
		val local = findChapterAward(remote.mangaId, remote.chapterId, remote.space)
			?: when (remote.space) {
				NORMAL -> findChapterAward(remote.mangaId, remote.chapterId, LEGACY)
				LEGACY -> findChapterAward(remote.mangaId, remote.chapterId, NORMAL)
				else -> null
			}
		if (local == null) {
			upsertChapterAward(remote)
			return
		}
		if (local.space == NORMAL && remote.space == LEGACY) removeNormal(local.mangaId, local.chapterId)
		upsertChapterAward(
			local.copy(
				space = maxOf(local.space, remote.space),
				isNovel = local.isNovel || remote.isNovel,
				readingUnits = maxOf(local.readingUnits, remote.readingUnits),
				completionCount = maxOf(local.completionCount, remote.completionCount),
				awardedXp = maxOf(local.awardedXp, remote.awardedXp),
				firstCompletedAt = minPositive(local.firstCompletedAt, remote.firstCompletedAt),
				lastCompletedAt = maxOf(local.lastCompletedAt, remote.lastCompletedAt),
			),
		)
	}

	@Query("SELECT IFNULL(SUM(awarded_xp), 0) FROM reader_journey_chapters WHERE space IN (0, 2)")
	protected abstract suspend fun sumAwardedXp(): Long

	@Query("SELECT COUNT(*) FROM reader_journey_chapters WHERE space = 0")
	protected abstract suspend fun countCompletedChapters(): Long

	@Query("SELECT COUNT(*) FROM reader_journey_chapters WHERE space = 0 AND is_novel = 0")
	protected abstract suspend fun countMangaChapters(): Long

	@Query("SELECT COUNT(*) FROM reader_journey_chapters WHERE space = 0 AND is_novel = 1")
	protected abstract suspend fun countNovelChapters(): Long

	@Query("SELECT IFNULL(MAX(last_completed_at), 0) FROM reader_journey_chapters WHERE space = 0")
	protected abstract suspend fun latestCompletionAt(): Long

	/**
	 * The profile is a cache of the ledger. Rebuilding from chapter awards makes restore/sync
	 * idempotent and guarantees Lifetime XP never depends on merge order.
	 */
	@Transaction
	open suspend fun rebuildProfileFromLedger(restoredCarry: Long = 0L) {
		// Leave headroom for future awards as well as the current ledger (SQLite promotes overflow to REAL).
		require(restoredCarry in 0..Long.MAX_VALUE / 2)
		val previous = getProfile()
		val sum = sumAwardedXp()
		// A transfer can coalesce two chapter identities. Preserve the difference once,
		// independently of later awards, rather than swallowing new XP under a lifetime floor.
		val carry = maxOf(restoredCarry, previous?.carriedXp ?: 0L, (previous?.totalXp ?: 0L) - sum)
		require(Math.addExact(sum, carry) <= Long.MAX_VALUE - Int.MAX_VALUE)
		upsertProfile(
			ReaderJourneyProfileEntity(
				totalXp = Math.addExact(sum, carry),
				carriedXp = carry,
				completedChapters = countCompletedChapters(),
				mangaChapters = countMangaChapters(),
				novelChapters = countNovelChapters(),
				updatedAt = latestCompletionAt(),
			),
		)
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
			last_completed_at = :completedAt
		WHERE manga_id = :mangaId
			AND chapter_id = :chapterId
			AND space = :space
			AND completion_count <= :maxRereads
		""",
	)
	protected abstract suspend fun awardReread(
		mangaId: Long,
		chapterId: Long,
		xp: Int,
		completedAt: Long,
		maxRereads: Int,
		space: Int,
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
		privateRead: Boolean = false,
	): ReaderJourneyAward {
		if (!privateRead) {
			val moved = transferredAward(journeyKey(mangaId, chapterId))
			if (moved != null) {
				return awardCompletion(moved.mangaId, moved.chapterId, isNovel, readingUnits, baseXp, completedAt,
					privateRead = isPrivateOnly(moved.mangaId))
			}
		}
		val legacy = findChapterAward(mangaId, chapterId, LEGACY)
		if (privateRead) {
			// Never spend a Normal reread, update its profile or emit a Normal celebration.
			if (findChapterAward(mangaId, chapterId, PRIVATE) != null) {
				awardReread(mangaId, chapterId, ReaderJourneyRules.REREAD_XP, completedAt,
					ReaderJourneyRules.MAX_REREAD_AWARDS, PRIVATE)
			} else if (legacy == null || legacy.completionCount <= ReaderJourneyRules.MAX_REREAD_AWARDS) {
				insertChapter(ReaderJourneyChapterEntity(
					mangaId, chapterId, isNovel, readingUnits.coerceAtLeast(0),
					(legacy?.completionCount ?: 0) + 1,
					if (legacy == null) baseXp.toLong() else ReaderJourneyRules.REREAD_XP.toLong(),
					completedAt, completedAt, PRIVATE,
				))
			}
			return ReaderJourneyAward(0, false, 0L, 0L)
		}
		insertProfile(ReaderJourneyProfileEntity(updatedAt = completedAt))
		val previousTotalXp = getProfile()?.totalXp ?: 0L
		Math.addExact(previousTotalXp, maxOf(baseXp, ReaderJourneyRules.REREAD_XP).toLong())
		val inserted = if (legacy != null) -1L else insertChapter(
			ReaderJourneyChapterEntity(
				mangaId = mangaId,
				chapterId = chapterId,
				isNovel = isNovel,
				readingUnits = readingUnits.coerceAtLeast(0),
				completionCount = 1,
				awardedXp = baseXp.toLong(),
				firstCompletedAt = completedAt,
				lastCompletedAt = completedAt,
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
			space = legacy?.space ?: NORMAL,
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

internal fun minPositive(a: Long, b: Long): Long = when {
	a <= 0L -> b
	b <= 0L -> a
	else -> minOf(a, b)
}
