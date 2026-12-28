package org.koitharu.kotatsu.favourites.data

import android.database.DatabaseUtils.sqlEscapeString
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.intellij.lang.annotations.Language
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.core.db.TABLE_PRIVATE_FAVOURITES
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.favourites.domain.model.Cover
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.ReadingProgress.Companion.PROGRESS_COMPLETED
import org.koitharu.kotatsu.list.domain.toOrderBy

internal const val PRIVATE_ISOLATION_DISABLED = "EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)"

@Dao
abstract class PrivateFavouritesDao : MangaQueryBuilder.ConditionCallback {

	@Query(
		"SELECT private_favourites.manga_id AS manga_id, private_favourites.category_id AS category_id, manga.source AS source " +
			"FROM private_favourites INNER JOIN manga ON manga.manga_id = private_favourites.manga_id " +
			"WHERE private_favourites.deleted_at = 0",
	)
	abstract suspend fun findMemberships(): List<FavouriteMembership>

	suspend fun findVisibleMemberships(filters: Set<ListFilterOption>): List<FavouriteMembership> =
		findFilteredMemberships(FavouriteSpace.PRIVATE.membershipQuery(this, filters))

	@RawQuery
	protected abstract suspend fun findFilteredMemberships(query: SupportSQLiteQuery): List<FavouriteMembership>

	@Query(
		"SELECT DISTINCT f.manga_id FROM private_favourites f INNER JOIN manga m ON m.manga_id = f.manga_id " +
			"WHERE f.deleted_at = 0 AND f.manga_id IN (:ids)",
	)
	abstract suspend fun findMembershipIds(ids: List<Long>): List<Long>

	@Query(
		"SELECT category_id, COUNT(DISTINCT manga_id) AS item_count FROM private_favourites " +
			"WHERE deleted_at = 0 AND category_id IN (:categoryIds) GROUP BY category_id",
	)
	abstract suspend fun findCategoryCounts(categoryIds: Collection<Long>): List<FavouriteCategoryCount>

	@Query(
		"SELECT category_id, COUNT(DISTINCT manga_id) AS item_count FROM private_favourites " +
			"WHERE deleted_at = 0 AND manga_id IN (:mangaIds) GROUP BY category_id",
	)
	abstract suspend fun findCategoryCountsForMangaIds(mangaIds: Collection<Long>): List<FavouriteCategoryCount>

	@Query(
		"SELECT COUNT(DISTINCT manga_id) FROM private_favourites " +
			"WHERE deleted_at = 0 AND category_id IN (:categoryIds)",
	)
	abstract suspend fun findDistinctMangaCount(categoryIds: Collection<Long>): Int

	@Query(
		"SELECT DISTINCT manga.manga_id AS manga_id, manga.title AS title, manga.author AS author, manga.description AS description, manga.source AS source " +
			"FROM private_favourites INNER JOIN manga ON manga.manga_id = private_favourites.manga_id " +
			"WHERE private_favourites.deleted_at = 0",
	)
	abstract suspend fun findSearchEntries(): List<FavouriteSearchEntry>

	@Transaction
	@Query("SELECT manga.* FROM private_favourites LEFT JOIN manga ON manga.manga_id = private_favourites.manga_id WHERE private_favourites.deleted_at = 0 AND (manga.title LIKE :query OR manga.alt_title LIKE :query) GROUP BY manga.manga_id LIMIT :limit")
	abstract suspend fun searchByTitle(query: String, limit: Int): List<MangaWithTags>

	@Transaction
	@Query("SELECT manga.* FROM private_favourites LEFT JOIN manga ON manga.manga_id = private_favourites.manga_id WHERE private_favourites.deleted_at = 0 AND manga.author LIKE :query GROUP BY manga.manga_id LIMIT :limit")
	abstract suspend fun searchByAuthor(query: String, limit: Int): List<MangaWithTags>

	@Transaction
	@Query("SELECT manga.* FROM private_favourites LEFT JOIN manga ON manga.manga_id = private_favourites.manga_id WHERE private_favourites.deleted_at = 0 AND EXISTS(SELECT 1 FROM tags LEFT JOIN manga_tags ON manga_tags.tag_id = tags.tag_id WHERE manga_tags.manga_id = manga.manga_id AND tags.title LIKE :query) GROUP BY manga.manga_id LIMIT :limit")
	abstract suspend fun searchByTag(query: String, limit: Int): List<MangaWithTags>

	/** Actual membership regardless of the app-wide isolation mode. */
	@Query("SELECT DISTINCT manga_id FROM private_favourites WHERE deleted_at = 0")
	abstract suspend fun findAllActiveMangaIds(): List<Long>

	data class SearchMembership(val mangaId: Long, val hasNormalMembership: Boolean)

	@Query(
		"SELECT DISTINCT pf.manga_id AS mangaId, " +
			"EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = pf.manga_id AND f.deleted_at = 0) AS hasNormalMembership " +
			"FROM private_favourites pf WHERE pf.deleted_at = 0 AND pf.manga_id IN (:ids)",
	)
	abstract suspend fun findSearchMemberships(ids: Collection<Long>): List<SearchMembership>

	/** Only ids that are still protected by the Private app-wide isolation boundary. */
	@Query(
		"SELECT DISTINCT manga_id FROM private_favourites WHERE deleted_at = 0 AND " +
			"NOT EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)",
	)
	abstract suspend fun findActiveMangaIds(): List<Long>

	@Query(
		"SELECT $PRIVATE_ISOLATION_DISABLED",
	)
	abstract suspend fun isIsolationDisabled(): Boolean

	@Query(
		"SELECT $PRIVATE_ISOLATION_DISABLED",
	)
	abstract fun observeIsolationDisabled(): Flow<Boolean>

	@Query(
		"SELECT DISTINCT manga_id FROM private_favourites WHERE deleted_at = 0 " +
			"AND EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0) " +
			"AND category_id IN (SELECT category_id FROM favourite_categories WHERE (`track` = 1 OR download_new_chapters = 1) AND deleted_at = 0 AND space = 1)",
	)
	abstract suspend fun findIdsWithTrackOrNewChaptersDownload(): LongArray

	@Query(
		"SELECT EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0) " +
			"AND EXISTS(SELECT 1 FROM private_favourites pf LEFT JOIN favourite_categories c ON c.category_id = pf.category_id WHERE pf.manga_id = :mangaId AND pf.deleted_at = 0 AND c.deleted_at = 0 AND c.space = 1 AND c.download_new_chapters = 1)",
	)
	abstract suspend fun isNewChaptersDownloadEnabled(mangaId: Long): Boolean

	@Transaction
	@Query(
		"SELECT * FROM private_favourites WHERE deleted_at = 0 AND manga_id != :mangaId AND manga_id IN (" +
			"SELECT manga_id FROM manga WHERE " +
			"(length(title) >= 3 AND (instr(lower(title), :query) > 0 OR instr(:query, lower(title)) > 0)) " +
			"OR (alt_title IS NOT NULL AND length(alt_title) >= 3 AND instr(lower(alt_title), :query) > 0)" +
			")",
	)
	abstract suspend fun findSimilar(mangaId: Long, query: String): List<PrivateFavouriteManga>

	@Transaction
	@Query("SELECT * FROM private_favourites WHERE deleted_at = 0 AND manga_id IN (:ids)")
	abstract suspend fun findByIds(ids: Collection<Long>): List<PrivateFavouriteManga>

	@Transaction
	@Query("SELECT * FROM private_favourites WHERE category_id = :categoryId AND deleted_at = 0 GROUP BY manga_id ORDER BY created_at DESC")
	abstract suspend fun findAll(categoryId: Long): List<PrivateFavouriteManga>

	fun observeInCategories(
		categoryIds: Collection<Long>, order: ListSortOrder, filterOptions: Set<ListFilterOption>,
		limit: Int, pinned: List<Long> = emptyList(),
	): Flow<List<PrivateFavouriteManga>> = observeAllImpl(
		MangaQueryBuilder("private_favourites", this)
			.join("LEFT JOIN manga ON private_favourites.manga_id = manga.manga_id")
			.where("private_favourites.deleted_at = 0")
			.where(if (categoryIds.isEmpty()) "0" else "private_favourites.category_id IN (${categoryIds.joinToString(",")})")
			.filters(filterOptions).groupBy("private_favourites.manga_id")
			.orderBy(getOrderBy(order, pinned)).limit(limit).build(),
	)

	fun observeAll(
		categoryId: Long,
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		pinned: List<Long> = emptyList(),
	): Flow<List<PrivateFavouriteManga>> = observeAllImpl(
		MangaQueryBuilder(TABLE_PRIVATE_FAVOURITES, this)
			.join("LEFT JOIN manga ON private_favourites.manga_id = manga.manga_id")
			.where("private_favourites.deleted_at = 0")
			.where(
				if (categoryId != 0L) {
					"private_favourites.category_id = $categoryId AND EXISTS(SELECT 1 FROM favourite_categories c WHERE c.category_id = private_favourites.category_id AND c.space = 1 AND c.deleted_at = 0)"
				} else {
					"EXISTS(SELECT 1 FROM favourite_categories c WHERE c.category_id = private_favourites.category_id AND c.space = 1 AND c.show_in_lib = 1 AND c.deleted_at = 0)"
				},
			)
			.filters(filterOptions)
			.apply { if (categoryId == 0L) groupBy("private_favourites.manga_id") }
			.orderBy(getOrderBy(order, pinned))
			.limit(limit)
			.build(),
	)

	fun observeAll(
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		pinned: List<Long> = emptyList(),
	): Flow<List<PrivateFavouriteManga>> = observeAll(0L, order, filterOptions, limit, pinned)

	suspend fun findCovers(categoryId: Long, order: ListSortOrder): List<Cover> {
		@Language("RoomSql")
		val query = SimpleSQLiteQuery(
			"SELECT manga.cover_url AS url, manga.source AS source FROM private_favourites " +
				"LEFT JOIN manga ON private_favourites.manga_id = manga.manga_id " +
				"WHERE private_favourites.category_id = ? AND private_favourites.deleted_at = 0 " +
				"ORDER BY ${getOrderBy(order)} LIMIT 3",
			arrayOf<Any>(categoryId),
		)
		return findCoversImpl(query)
	}

	suspend fun findCovers(order: ListSortOrder, limit: Int): List<Cover> {
		@Language("RoomSql")
		val query = SimpleSQLiteQuery(
			"SELECT manga.cover_url AS url, manga.source AS source FROM private_favourites " +
				"LEFT JOIN manga ON private_favourites.manga_id = manga.manga_id " +
				"WHERE private_favourites.deleted_at = 0 AND " +
				"EXISTS(SELECT 1 FROM favourite_categories c WHERE c.category_id = private_favourites.category_id AND c.space = 1 AND c.show_in_lib = 1 AND c.deleted_at = 0) " +
				"GROUP BY manga.manga_id ORDER BY ${getOrderBy(order)} LIMIT ?",
			arrayOf<Any>(limit),
		)
		return findCoversImpl(query)
	}

	@Query("SELECT COUNT(DISTINCT manga_id) FROM private_favourites WHERE deleted_at = 0")
	abstract fun observeMangaCount(): Flow<Int>

	@Query(
		"SELECT favourite_categories.* FROM private_favourites LEFT JOIN favourite_categories ON favourite_categories.category_id = private_favourites.category_id " +
			"WHERE private_favourites.manga_id = :mangaId AND private_favourites.deleted_at = 0 AND favourite_categories.deleted_at = 0 AND favourite_categories.space = 1",
	)
	abstract fun observeCategories(mangaId: Long): Flow<List<FavouriteCategoryEntity>>

	@Query("SELECT DISTINCT category_id FROM private_favourites WHERE manga_id = :mangaId AND deleted_at = 0 ORDER BY created_at ASC")
	abstract suspend fun findCategoriesIds(mangaId: Long): List<Long>

	@Query("UPDATE private_favourites SET deleted_at = :removedAt WHERE manga_id = :mangaId AND deleted_at = 0")
	abstract suspend fun markActiveRemoved(mangaId: Long, removedAt: Long)

	@Query(
		"UPDATE private_favourites SET deleted_at = 0 WHERE manga_id = :mangaId AND deleted_at = :removedAt " +
			"AND category_id IN (:categoryIds) AND category_id IN " +
			"(SELECT category_id FROM favourite_categories WHERE deleted_at = 0 AND space = 1)",
	)
	abstract suspend fun undoRemoval(mangaId: Long, categoryIds: List<Long>, removedAt: Long)

	@Query("SELECT COUNT(category_id) FROM private_favourites WHERE manga_id = :mangaId AND deleted_at = 0")
	abstract suspend fun findCategoriesCount(mangaId: Long): Int

	@Query("SELECT * FROM private_favourites WHERE manga_id = :mangaId AND deleted_at = 0 ORDER BY created_at ASC")
	abstract suspend fun findAllRaw(mangaId: Long): List<PrivateFavouriteEntity>

	@Query(
		"SELECT NOT EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0) " +
			"AND EXISTS(SELECT 1 FROM private_favourites WHERE manga_id = :mangaId AND deleted_at = 0) " +
			"AND NOT EXISTS(SELECT 1 FROM favourites WHERE manga_id = :mangaId AND deleted_at = 0)",
	)
	abstract suspend fun isPrivateOnly(mangaId: Long): Boolean

	@Query(
		"SELECT NOT EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0) " +
			"AND EXISTS(SELECT 1 FROM private_favourites WHERE manga_id = :mangaId AND deleted_at = 0) " +
			"AND NOT EXISTS(SELECT 1 FROM favourites WHERE manga_id = :mangaId AND deleted_at = 0)",
	)
	abstract fun observePrivateOnly(mangaId: Long): Flow<Boolean>

	/** Public migration projections must react to privacy changes, including destination privacy. */
	@Query(
		"SELECT DISTINCT pf.manga_id FROM private_favourites pf WHERE pf.deleted_at = 0 " +
			"AND NOT EXISTS(SELECT 1 FROM favourite_categories WHERE category_id = -2147483000 AND space = -1 AND deleted_at = 0) " +
			"AND NOT EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = pf.manga_id AND f.deleted_at = 0)",
	)
	abstract fun observePrivateOnlyIds(): Flow<List<Long>>

	@Query(
		"SELECT manga.source AS count FROM private_favourites LEFT JOIN manga ON manga.manga_id = private_favourites.manga_id " +
			"WHERE private_favourites.deleted_at = 0 AND EXISTS(SELECT 1 FROM favourite_categories c WHERE c.category_id = private_favourites.category_id AND c.space = 1 AND c.show_in_lib = 1 AND c.deleted_at = 0) " +
			"GROUP BY manga.source ORDER BY COUNT(manga.source) DESC LIMIT :limit",
	)
	abstract suspend fun findPopularSources(limit: Int): List<String>

	@Query(
		"SELECT manga.source AS count FROM private_favourites LEFT JOIN manga ON manga.manga_id = private_favourites.manga_id " +
			"WHERE private_favourites.category_id = :categoryId AND private_favourites.deleted_at = 0 GROUP BY manga.source ORDER BY COUNT(manga.source) DESC LIMIT :limit",
	)
	abstract suspend fun findPopularSources(categoryId: Long, limit: Int): List<String>

	@Transaction
	@Query("SELECT * FROM private_favourites WHERE deleted_at = 0 ORDER BY created_at DESC LIMIT :limit OFFSET :offset")
	abstract suspend fun findAllRaw(offset: Int, limit: Int): List<PrivateFavouriteManga>

	@Transaction
	@Query(
		"""
		SELECT * FROM private_favourites
		WHERE deleted_at = 0
		ORDER BY manga_id, category_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstForBackup(limit: Int): List<PrivateFavouriteManga>

	@Transaction
	@Query(
		"""
		SELECT * FROM private_favourites
		WHERE deleted_at = 0
			AND (manga_id > :afterMangaId OR (manga_id = :afterMangaId AND category_id > :afterCategoryId))
		ORDER BY manga_id, category_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findAllForBackup(
		afterMangaId: Long,
		afterCategoryId: Long,
		limit: Int,
	): List<PrivateFavouriteManga>

	fun dump(): Flow<PrivateFavouriteManga> = flow {
		val window = 256
		var cursor: Pair<Long, Long>? = null
		while (currentCoroutineContext().isActive) {
			val list = cursor?.let { (mangaId, categoryId) ->
				findAllForBackup(mangaId, categoryId, window)
			} ?: findFirstForBackup(window)
			if (list.isEmpty()) break
			list.forEach { emit(it) }
			val last = list.last().favourite
			cursor = last.mangaId to last.categoryId
		}
	}

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun insert(favourite: PrivateFavouriteEntity)

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun insert(favourites: Collection<PrivateFavouriteEntity>)

	@Upsert
	abstract suspend fun upsert(entity: PrivateFavouriteEntity)

	suspend fun delete(mangaId: Long) = setDeletedAt(mangaId, FavouriteMembershipTime.next())
	suspend fun delete(mangaId: Long, categoryId: Long) = setDeletedAt(categoryId, mangaId, FavouriteMembershipTime.next())
	suspend fun deleteAll(categoryId: Long) = setDeletedAtAll(categoryId, FavouriteMembershipTime.next())
	suspend fun delete(mangaIds: Collection<Long>, categoryIds: Collection<Long>) {
		if (mangaIds.isEmpty() || categoryIds.isEmpty()) return
		setDeletedAt(mangaIds, categoryIds, FavouriteMembershipTime.next())
	}
	suspend fun recover(mangaId: Long) = setDeletedAt(mangaId, 0L)
	suspend fun recover(categoryId: Long, mangaId: Long) = setDeletedAt(categoryId, mangaId, 0L)

	@Query("DELETE FROM private_favourites WHERE deleted_at != 0 AND deleted_at < :maxDeletionTime")
	abstract suspend fun gc(maxDeletionTime: Long)

	@Transaction
	@RawQuery(observedEntities = [PrivateFavouriteEntity::class])
	protected abstract fun observeAllImpl(query: SupportSQLiteQuery): Flow<List<PrivateFavouriteManga>>

	@RawQuery
	protected abstract suspend fun findCoversImpl(query: SupportSQLiteQuery): List<Cover>

	@Query("UPDATE private_favourites SET deleted_at = :deletedAt WHERE manga_id = :mangaId")
	protected abstract suspend fun setDeletedAt(mangaId: Long, deletedAt: Long)

	@Query("UPDATE private_favourites SET deleted_at = :deletedAt WHERE manga_id = :mangaId AND category_id = :categoryId")
	protected abstract suspend fun setDeletedAt(categoryId: Long, mangaId: Long, deletedAt: Long)

	@Query(
		"UPDATE private_favourites SET deleted_at = :deletedAt " +
			"WHERE manga_id IN (:mangaIds) AND category_id IN (:categoryIds)",
	)
	protected abstract suspend fun setDeletedAt(
		mangaIds: Collection<Long>,
		categoryIds: Collection<Long>,
		deletedAt: Long,
	)

	@Query("UPDATE private_favourites SET deleted_at = :deletedAt WHERE category_id = :categoryId AND deleted_at = 0")
	protected abstract suspend fun setDeletedAtAll(categoryId: Long, deletedAt: Long)

	private fun getOrderBy(sortOrder: ListSortOrder, pinned: List<Long>): String {
		val orderBy = getOrderBy(sortOrder)
		if (pinned.isEmpty()) return orderBy
		val case = buildString {
			append("CASE private_favourites.manga_id")
			pinned.forEachIndexed { index, id -> append(" WHEN $id THEN $index") }
			append(" ELSE ${pinned.size} END")
		}
		return "$case, $orderBy"
	}

	private fun getOrderBy(sortOrder: ListSortOrder) = sortOrder.toOrderBy(
		dateAdded = "private_favourites.created_at",
		lastRead = "IFNULL((SELECT updated_at FROM history WHERE history.manga_id = manga.manga_id), 0)",
		progress = "IFNULL((SELECT percent FROM history WHERE history.manga_id = manga.manga_id), 0)",
	)

	override fun getCondition(option: ListFilterOption): String? = when (option) {
		ListFilterOption.Macro.COMPLETED -> "EXISTS(SELECT * FROM history WHERE history.manga_id = private_favourites.manga_id AND history.percent >= $PROGRESS_COMPLETED)"
		ListFilterOption.Macro.NEW_CHAPTERS -> "(SELECT chapters_new FROM tracks WHERE tracks.manga_id = private_favourites.manga_id) > 0"
		ListFilterOption.Macro.NSFW -> "manga.nsfw = 1"
		is ListFilterOption.ReadingProgress -> getReadingProgressCondition(option, "private_favourites.manga_id")
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE private_favourites.manga_id = manga_tags.manga_id AND tag_id = ${option.tagId})"
		ListFilterOption.Downloaded -> "EXISTS(SELECT * FROM local_index WHERE local_index.manga_id = private_favourites.manga_id)"
		is ListFilterOption.Source -> "manga.source = ${sqlEscapeString(option.mangaSource.name)}"
		is ListFilterOption.State -> option.state?.let { "manga.state = ${sqlEscapeString(it.name)}" }
		else -> null
	}

	private fun getReadingProgressCondition(option: ListFilterOption.ReadingProgress, mangaId: String): String = when (option) {
		ListFilterOption.ReadingProgress.UNREAD -> "NOT EXISTS(SELECT 1 FROM history WHERE history.manga_id = $mangaId AND history.percent > 0)"
		ListFilterOption.ReadingProgress.IN_PROGRESS -> "EXISTS(SELECT 1 FROM history WHERE history.manga_id = $mangaId AND history.percent > 0 AND history.percent < $PROGRESS_COMPLETED)"
		ListFilterOption.ReadingProgress.COMPLETED -> "EXISTS(SELECT 1 FROM history WHERE history.manga_id = $mangaId AND history.percent >= $PROGRESS_COMPLETED)"
	}
}
