package org.koitharu.kotatsu.history.data

import android.database.DatabaseUtils.sqlEscapeString
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.core.db.TABLE_FAVOURITES
import org.koitharu.kotatsu.core.db.TABLE_PRIVATE_FAVOURITES
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.tracker.data.FeedCounter
import org.koitharu.kotatsu.core.db.TABLE_HISTORY
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.MangaPrefsEntity
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.core.db.entity.TagEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.ReadingProgress.Companion.PROGRESS_COMPLETED
import org.koitharu.kotatsu.list.domain.toOrderBy

@Dao
abstract class HistoryDao : MangaQueryBuilder.ConditionCallback {

	/**
	 * Private read-space and Private membership are authoritative while isolation is enabled. A title
	 * read from Private remains hidden even without a favourite membership; a title that exists in both
	 * Normal and Private also remains hidden until its Private membership is removed. The explicit
	 * isolation-disabled marker is the only override that exposes Private history here.
	 */
	@Transaction
	@Query(
		"""
		SELECT * FROM history
		WHERE deleted_at = 0
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		ORDER BY updated_at DESC LIMIT :limit OFFSET :offset
		""",
	)
	abstract suspend fun findAll(offset: Int, limit: Int): List<HistoryWithManga>

	@Transaction
	@Query(
		"""
		SELECT * FROM history
		WHERE deleted_at = 0 AND history.space = 0
			AND (
				NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				OR (${PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL}
					AND EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = history.manga_id AND f.deleted_at = 0))
			)
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstForBackup(limit: Int): List<HistoryWithManga>

	@Transaction
	@Query(
		"""
		SELECT * FROM history
		WHERE deleted_at = 0 AND history.space = 0
			AND manga_id > :afterMangaId
			AND (
				NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				OR (${PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL}
					AND EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = history.manga_id AND f.deleted_at = 0))
			)
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findAllForBackup(afterMangaId: Long, limit: Int): List<HistoryWithManga>

	@Transaction
	@Query(
		"""
		SELECT manga.* FROM history LEFT JOIN manga ON manga.manga_id = history.manga_id
		WHERE history.deleted_at = 0 AND (
				manga.title LIKE :query OR manga.alt_title LIKE :query
				OR EXISTS(SELECT 1 FROM preferences p WHERE p.manga_id = manga.manga_id AND p.title_override LIKE :query)
			)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		LIMIT :limit
		""",
	)
	abstract suspend fun searchByTitle(query: String, limit: Int): List<MangaWithTags>

	@Transaction
	@Query(
		"""
		SELECT manga.* FROM history LEFT JOIN manga ON manga.manga_id = history.manga_id
		WHERE history.deleted_at = 0 AND manga.author LIKE :query
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		LIMIT :limit
		""",
	)
	abstract suspend fun searchByAuthor(query: String, limit: Int): List<MangaWithTags>

	@Transaction
	@Query(
		"""
		SELECT manga.* FROM history LEFT JOIN manga ON manga.manga_id = history.manga_id
		WHERE history.deleted_at = 0
			AND EXISTS(SELECT 1 FROM tags LEFT JOIN manga_tags ON manga_tags.tag_id = tags.tag_id WHERE manga_tags.manga_id = manga.manga_id AND tags.title LIKE :query)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		LIMIT :limit
		""",
	)
	abstract suspend fun searchByTag(query: String, limit: Int): List<MangaWithTags>

	@Transaction
	@Query(
		"""
		SELECT * FROM history
		WHERE deleted_at = 0
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		ORDER BY updated_at DESC
		""",
	)
	abstract fun observeAll(): Flow<List<HistoryWithManga>>

	@Transaction
	@Query(
		"""
		SELECT * FROM history
		WHERE deleted_at = 0
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		ORDER BY updated_at DESC LIMIT :limit
		""",
	)
	abstract fun observeAll(limit: Int): Flow<List<HistoryWithManga>>

	/** Content predicate is applied before LIMIT, so per-tab pagination cannot skip matching titles. */
	fun observeAll(
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		minUpdatedAt: Long = 0L,
		contentPredicate: String? = null,
		maxUpdatedAtExclusive: Long? = null,
	): Flow<List<HistoryWithManga>> = observeAllImpl(
		MangaQueryBuilder(TABLE_HISTORY, this)
			.join("LEFT JOIN manga ON history.manga_id = manga.manga_id")
			.where("history.deleted_at = 0")
			.where(
				"(" + PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL +
					" OR (history.space != 1 AND NOT EXISTS(SELECT 1 FROM private_favourites pf " +
					"WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)))",
			)
			.where("history.updated_at >= $minUpdatedAt")
			.apply { if (maxUpdatedAtExclusive != null) where("history.updated_at < $maxUpdatedAtExclusive") }
			.apply { if (contentPredicate != null) where(contentPredicate) }
			.filters(filterOptions)
			.orderBy(
				orderBy = order.toOrderBy(
					dateAdded = "history.created_at",
					lastRead = "history.updated_at",
					progress = "history.percent",
				),
			)
			.groupBy("history.manga_id")
			.limit(limit)
			.build(),
	)

	fun observeAllPrivate(
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		minUpdatedAt: Long = 0L,
		contentPredicate: String? = null,
		maxUpdatedAtExclusive: Long? = null,
	): Flow<List<HistoryWithManga>> = observeAllImpl(
		MangaQueryBuilder(TABLE_HISTORY, conditionsFor(FavouriteSpace.PRIVATE))
			.join("LEFT JOIN manga ON history.manga_id = manga.manga_id")
			.where("history.deleted_at = 0")
			.where(
				"(history.space = 1 OR EXISTS(SELECT 1 FROM private_favourites pf " +
					"WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0))",
			)
			.where("history.updated_at >= $minUpdatedAt")
			.apply { if (maxUpdatedAtExclusive != null) where("history.updated_at < $maxUpdatedAtExclusive") }
			.apply { if (contentPredicate != null) where(contentPredicate) }
			.filters(filterOptions)
			.orderBy(
				orderBy = order.toOrderBy(
					space = FavouriteSpace.PRIVATE,
					dateAdded = "history.created_at",
					lastRead = "history.updated_at",
					progress = "history.percent",
				),
			)
			.groupBy("history.manga_id")
			.limit(limit)
			.build(),
	)

	/** Lightweight date index. Uses the same filter, section predicate and privacy scope as History rows. */
	fun observeHistoryTimestamps(
		filterOptions: Set<ListFilterOption>,
		space: FavouriteSpace,
		contentPredicate: String?,
	): Flow<List<Long>> {
		val query = MangaQueryBuilder(TABLE_HISTORY, conditionsFor(space))
			.join("LEFT JOIN manga ON history.manga_id = manga.manga_id")
			.where("history.deleted_at = 0")
			.where(if (space == FavouriteSpace.PRIVATE) {
				"(history.space = 1 OR EXISTS(SELECT 1 FROM private_favourites pf " +
					"WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0))"
			} else {
				"(" + PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL +
					" OR (history.space != 1 AND NOT EXISTS(SELECT 1 FROM private_favourites pf " +
					"WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)))"
			})
			.apply { if (contentPredicate != null) where(contentPredicate) }
			.filters(filterOptions)
			.groupBy("history.manga_id")
			.build()
		return observeHistoryTimestampsImpl(
			SimpleSQLiteQuery(query.sql.replaceFirst("SELECT * FROM ", "SELECT history.updated_at FROM ")),
		)
	}

	@RawQuery(
		observedEntities = [
			HistoryEntity::class, MangaEntity::class, FavouriteEntity::class, FeedCounter::class,
			PrivateFavouriteEntity::class, FavouriteCategoryEntity::class, MangaPrefsEntity::class,
		],
	)
	protected abstract fun observeHistoryTimestampsImpl(query: SupportSQLiteQuery): Flow<List<Long>>

	@Query(
		"""
		SELECT manga_id FROM history WHERE deleted_at = 0
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		""",
	)
	abstract suspend fun findAllIds(): LongArray

	@Query(
		"""
		SELECT manga_id FROM history WHERE deleted_at = 0 AND percent > 0
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		""",
	)
	abstract suspend fun findStartedIds(): LongArray

	@Query(
		"""SELECT tags.* FROM tags
		LEFT JOIN manga_tags ON tags.tag_id = manga_tags.tag_id
		INNER JOIN history ON history.manga_id = manga_tags.manga_id
		WHERE history.deleted_at = 0
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		GROUP BY manga_tags.tag_id
		ORDER BY COUNT(manga_tags.manga_id) DESC
		LIMIT :limit""",
	)
	abstract suspend fun findPopularTags(limit: Int): List<TagEntity>

	@Query(
		"""
		SELECT manga.source AS count FROM history LEFT JOIN manga ON manga.manga_id = history.manga_id
		WHERE history.deleted_at = 0
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR (
					history.space != 1
					AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				)
			)
		GROUP BY manga.source ORDER BY COUNT(manga.source) DESC LIMIT :limit
		""",
	)
	abstract suspend fun findPopularSources(limit: Int): List<String>

	@Query("SELECT * FROM history WHERE manga_id = :id AND deleted_at = 0")
	abstract suspend fun find(id: Long): HistoryEntity?

	@Query("SELECT chapter_id FROM history WHERE manga_id = :id AND deleted_at = 0 AND space = :space")
	abstract suspend fun feedChapter(id: Long, space: Int): Long?

	@Query("SELECT * FROM history WHERE manga_id IN (:ids) AND deleted_at = 0")
	abstract suspend fun findByIds(ids: Collection<Long>): List<HistoryEntity>

	@Query("SELECT * FROM history WHERE manga_id IN (:ids) AND space = 0 AND deleted_at = 0")
	abstract suspend fun findNormalForMihonExport(ids: Collection<Long>): List<HistoryEntity>

	@Query("SELECT * FROM history WHERE manga_id = :id")
	abstract suspend fun findIncludingDeleted(id: Long): HistoryEntity?

	@Query("SELECT * FROM history WHERE manga_id IN (:ids)")
	abstract suspend fun findIncludingDeletedByIds(ids: Collection<Long>): List<HistoryEntity>

	@Query("SELECT * FROM history WHERE manga_id = :id AND deleted_at = 0")
	abstract fun observe(id: Long): Flow<HistoryEntity?>

	fun dump(): Flow<HistoryWithManga> = flow {
		val window = 256
		var afterMangaId: Long? = null
		while (currentCoroutineContext().isActive) {
			val list = afterMangaId?.let { findAllForBackup(it, window) } ?: findFirstForBackup(window)
			if (list.isEmpty()) break
			list.forEach { emit(it) }
			afterMangaId = list.last().history.mangaId
		}
	}

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	abstract suspend fun insert(entity: HistoryEntity): Long

	@Query(
		"""
		SELECT * FROM history
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR (
				history.space != 1
				AND NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
			)
		""",
	)
	abstract suspend fun findAllForSync(): List<HistoryEntity>

	/** Check the actual row before preparing the parent or changing any cursor fields. */
	@Transaction
	open suspend fun upsertForSync(entity: HistoryEntity, prepareParent: suspend () -> Unit = {}): Boolean {
		if (!entity.canImportOver(findIncludingDeleted(entity.mangaId))) return false
		prepareParent()
		upsert(entity)
		return true
	}

	@Query(
		"UPDATE history SET page = :page, chapter_id = :chapterId, scroll = :scroll, percent = :percent, updated_at = :updatedAt, chapters = :chapters, deleted_at = 0 WHERE manga_id = :mangaId",
	)
	abstract suspend fun update(
		mangaId: Long,
		page: Int,
		chapterId: Long,
		scroll: Float,
		percent: Float,
		chapters: Int,
		updatedAt: Long,
	): Int

	// Direct ownership changes must retire Search visibility before the durable write.
	suspend fun updateSpace(mangaId: Long, space: Int) =
		PrivateFavouritesIsolation.withSearchVisibilityMutation {
			updateSpaceRaw(mangaId, space)
		}

	@Query("UPDATE history SET space = :space WHERE manga_id = :mangaId")
	protected abstract suspend fun updateSpaceRaw(mangaId: Long, space: Int)

	// An older Undo must not match a later deletion in the same millisecond.
	private var lastDeletion = 0L

	@Synchronized
	fun nextDeletionTime(): Long {
		lastDeletion = maxOf(System.currentTimeMillis(), lastDeletion + 1)
		return lastDeletion
	}

	suspend fun delete(mangaId: Long) = setDeletedAt(mangaId, nextDeletionTime())

	suspend fun recover(mangaId: Long) = setDeletedAt(mangaId, 0L)

	@Transaction
	open suspend fun gc(maxDeletionTime: Long) {
		rememberPrivateCaches(maxDeletionTime)
		deleteExpired(maxDeletionTime)
	}

	@Query(
		"""INSERT OR IGNORE INTO private_chapter_cache(manga_id)
			SELECT h.manga_id FROM history h WHERE h.space = 1
			AND h.deleted_at != 0 AND h.deleted_at < :maxDeletionTime
			AND EXISTS(SELECT 1 FROM chapters c WHERE c.manga_id = h.manga_id)""",
	)
	protected abstract suspend fun rememberPrivateCaches(maxDeletionTime: Long)

	@Query(
        "DELETE FROM history WHERE deleted_at != 0 AND deleted_at < :maxDeletionTime " +
            "AND manga_id NOT IN (SELECT manga_id FROM manga WHERE preserved_to_manga_id IS NOT NULL)"
    )
	protected abstract suspend fun deleteExpired(maxDeletionTime: Long)

	suspend fun update(entity: HistoryEntity) = update(
		mangaId = entity.mangaId,
		page = entity.page,
		chapterId = entity.chapterId,
		scroll = entity.scroll,
		percent = entity.percent,
		chapters = entity.chaptersCount,
		updatedAt = entity.updatedAt,
	)

	@Transaction
	open suspend fun upsert(entity: HistoryEntity): Boolean {
		return if (update(entity) == 0) {
			insert(entity)
			true
		} else false
	}

	@Transaction
	open suspend fun upsert(entities: Iterable<HistoryEntity>) {
		for (e in entities) {
			if (update(e) == 0) insert(e)
		}
	}

	@Query("UPDATE history SET deleted_at = :deletedAt WHERE manga_id = :mangaId")
	protected abstract suspend fun setDeletedAt(mangaId: Long, deletedAt: Long)

	// Visibility and cursor ownership can differ for dual membership and KEEP_PRIVATE.
	@Query(
		"""
		SELECT manga_id FROM history
		WHERE deleted_at = 0 AND space = :space AND space IN (0, 1)
			AND (:minDate IS NULL OR created_at >= :minDate)
			AND (:notFavorite = 0 OR CASE space
				WHEN 0 THEN NOT EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = history.manga_id AND f.deleted_at = 0)
				WHEN 1 THEN NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = history.manga_id AND pf.deleted_at = 0)
				ELSE 0 END)
		""",
	)
	abstract suspend fun removalIds(space: Int, minDate: Long?, notFavorite: Boolean): List<Long>

	@Query("SELECT manga_id FROM history WHERE manga_id IN (:ids) AND deleted_at = 0 AND space = :space AND space IN (0, 1)")
	abstract suspend fun selectedRemovalIds(space: Int, ids: Collection<Long>): List<Long>

	@Query(
		"""UPDATE history SET deleted_at = :replacement
			WHERE manga_id IN (:ids) AND space = :space AND space IN (0, 1) AND deleted_at = :expected""",
	)
	abstract suspend fun changeDeletion(ids: Collection<Long>, space: Int, expected: Long, replacement: Long): Int

	/** Re-query the known source namespace whenever the manga metadata table changes. */
	@Query("SELECT DISTINCT source FROM manga")
	abstract fun observeSourceNames(): Flow<List<String>>

	@Transaction
	@RawQuery(
		observedEntities = [
			HistoryEntity::class,
			MangaEntity::class,
			MangaPrefsEntity::class,
			FavouriteEntity::class,
			PrivateFavouriteEntity::class,
			FavouriteCategoryEntity::class,
			FeedCounter::class,
		],
	)
	protected abstract fun observeAllImpl(query: SupportSQLiteQuery): Flow<List<HistoryWithManga>>

	private fun conditionsFor(space: FavouriteSpace) = MangaQueryBuilder.ConditionCallback { condition(it, space) }

	override fun getCondition(option: ListFilterOption): String? = condition(option, FavouriteSpace.NORMAL)

	private fun favouriteCondition(space: FavouriteSpace, categoryId: Long? = null): String {
		val table = when (space) {
			FavouriteSpace.NORMAL -> TABLE_FAVOURITES
			FavouriteSpace.PRIVATE -> TABLE_PRIVATE_FAVOURITES
		}
		val category = categoryId?.let { " AND f.category_id = $it" }.orEmpty()
		return "EXISTS(SELECT 1 FROM $table f WHERE f.manga_id = history.manga_id AND f.deleted_at = 0$category)"
	}

	private fun condition(option: ListFilterOption, space: FavouriteSpace): String? = when (option) {
		is ListFilterOption.Favorite -> favouriteCondition(space, option.category.id)
		ListFilterOption.Macro.COMPLETED -> "percent >= $PROGRESS_COMPLETED"
		ListFilterOption.Macro.NEW_CHAPTERS -> "(SELECT count FROM feed_counters WHERE space = ${space.dbValue} AND manga_id = history.manga_id) > 0"
		ListFilterOption.Macro.FAVORITE -> favouriteCondition(space)
		ListFilterOption.Macro.NSFW -> "manga.nsfw = 1"
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE history.manga_id = manga_tags.manga_id AND tag_id = ${option.tagId})"
		ListFilterOption.Downloaded -> "EXISTS(SELECT * FROM local_index WHERE local_index.manga_id = history.manga_id)"
		is ListFilterOption.Source -> "manga.source = ${sqlEscapeString(option.mangaSource.name)}"
		is ListFilterOption.State -> option.state?.let { "manga.state = ${sqlEscapeString(it.name)}" }
		else -> null
	}
}
