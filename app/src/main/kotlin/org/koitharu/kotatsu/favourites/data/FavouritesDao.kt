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
import org.koitharu.kotatsu.core.db.TABLE_FAVOURITES
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.MangaTagsEntity
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.favourites.domain.model.Cover
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.ReadingProgress.Companion.PROGRESS_COMPLETED
import org.koitharu.kotatsu.local.data.index.LocalMangaIndexEntity
import org.koitharu.kotatsu.list.domain.toOrderBy
import org.koitharu.kotatsu.tracker.data.TrackEntity

@Dao
abstract class FavouritesDao : MangaQueryBuilder.ConditionCallback {

	/** SELECT **/

	@Transaction
	@Query("SELECT * FROM favourites WHERE deleted_at = 0 GROUP BY manga_id ORDER BY created_at DESC")
	abstract suspend fun findAll(): List<FavouriteManga>

	/** Canonical active Normal membership, without loading category or manga metadata. */
	@Query("SELECT DISTINCT manga_id FROM favourites WHERE deleted_at = 0")
	abstract fun observeNormalLibraryIds(): Flow<List<Long>>

	@Query(
		"SELECT EXISTS(SELECT 1 FROM favourites f JOIN private_favourites p ON p.manga_id = f.manga_id " +
			"WHERE f.category_id = :categoryId AND f.deleted_at = 0 AND p.deleted_at = 0)",
	)
	abstract suspend fun hasPrivateMembers(categoryId: Long): Boolean

	@Query(
		"SELECT favourites.manga_id AS manga_id, favourites.category_id AS category_id, manga.source AS source " +
			"FROM favourites INNER JOIN manga ON manga.manga_id = favourites.manga_id " +
			"WHERE favourites.deleted_at = 0",
	)
	abstract suspend fun findMemberships(): List<FavouriteMembership>

	suspend fun findVisibleMemberships(filters: Set<ListFilterOption>): List<FavouriteMembership> =
		findFilteredMemberships(FavouriteSpace.NORMAL.membershipQuery(this, filters))

	@RawQuery
	protected abstract suspend fun findFilteredMemberships(query: SupportSQLiteQuery): List<FavouriteMembership>

	@Query(
		"SELECT DISTINCT f.manga_id FROM favourites f INNER JOIN manga m ON m.manga_id = f.manga_id " +
			"WHERE f.deleted_at = 0 AND f.manga_id IN (:ids)",
	)
	abstract suspend fun findMembershipIds(ids: List<Long>): List<Long>

	@Query(
		"SELECT category_id, COUNT(DISTINCT manga_id) AS item_count FROM favourites " +
			"WHERE deleted_at = 0 AND category_id IN (:categoryIds) GROUP BY category_id",
	)
	abstract suspend fun findCategoryCounts(categoryIds: Collection<Long>): List<FavouriteCategoryCount>

	@Query(
		"SELECT category_id, COUNT(DISTINCT manga_id) AS item_count FROM favourites " +
			"WHERE deleted_at = 0 AND manga_id IN (:mangaIds) GROUP BY category_id",
	)
	abstract suspend fun findCategoryCountsForMangaIds(mangaIds: Collection<Long>): List<FavouriteCategoryCount>

	@Query(
		"SELECT COUNT(DISTINCT manga_id) FROM favourites " +
			"WHERE deleted_at = 0 AND category_id IN (:categoryIds)",
	)
	abstract suspend fun findDistinctMangaCount(categoryIds: Collection<Long>): Int

	@Query(
		"SELECT DISTINCT manga.manga_id AS manga_id, manga.title AS title, manga.author AS author, manga.description AS description, manga.source AS source " +
			"FROM favourites INNER JOIN manga ON manga.manga_id = favourites.manga_id " +
			"WHERE favourites.deleted_at = 0",
	)
	abstract suspend fun findSearchEntries(): List<FavouriteSearchEntry>

	suspend fun findDownloadedSearchEntries(
		ownershipCondition: String,
		filterOptions: Set<ListFilterOption>,
	): List<FavouriteSearchEntry> {
		val query = downloadedQuery(ownershipCondition, filterOptions).build()
		return findDownloadedSearchEntriesImpl(
			SimpleSQLiteQuery("SELECT manga_id, title, author, description, source FROM (${query.sql})"),
		)
	}

	@Transaction
	@Query("SELECT * FROM favourites WHERE deleted_at = 0 GROUP BY manga_id ORDER BY created_at DESC LIMIT :limit")
	abstract suspend fun findLast(limit: Int): List<FavouriteManga>

	@Transaction
	@Query("SELECT manga.* FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND (manga.title LIKE :query OR manga.alt_title LIKE :query) LIMIT :limit")
	abstract suspend fun searchByTitle(query: String, limit: Int): List<MangaWithTags>

	/**
	 * Coarse net for duplicate detection: favourites whose title contains [query] or is contained by it,
	 * in either direction (mihon only matches one way), plus a forward match against the joined alt titles.
	 * Deliberately loose — [org.koitharu.kotatsu.favourites.domain.DuplicatesUseCase] re-checks every hit
	 * against normalized titles, so the SQL only has to avoid missing anything.
	 * The length guards keep `instr` from matching a one-or-two-character title against half the library.
	 */
	@Transaction
	@Query(
		"SELECT * FROM favourites WHERE deleted_at = 0 AND manga_id != :mangaId AND manga_id IN (" +
			"SELECT manga_id FROM manga WHERE " +
			"(length(title) >= 3 AND (instr(lower(title), :query) > 0 OR instr(:query, lower(title)) > 0)) " +
			"OR (alt_title IS NOT NULL AND length(alt_title) >= 3 AND instr(lower(alt_title), :query) > 0)" +
			")",
	)
	abstract suspend fun findSimilar(mangaId: Long, query: String): List<FavouriteManga>

	@Transaction
	@Query("SELECT * FROM favourites WHERE deleted_at = 0 AND manga_id IN (:ids)")
	abstract suspend fun findByIds(ids: Collection<Long>): List<FavouriteManga>

	@Transaction
	@Query("SELECT manga.* FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND (manga.author LIKE :query) LIMIT :limit")
	abstract suspend fun searchByAuthor(query: String, limit: Int): List<MangaWithTags>

	@Transaction
	@Query("SELECT manga.* FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id WHERE favourites.deleted_at = 0 AND EXISTS(SELECT 1 FROM tags LEFT JOIN manga_tags ON manga_tags.tag_id = tags.tag_id WHERE manga_tags.manga_id = manga.manga_id AND tags.title LIKE :query) LIMIT :limit")
	abstract suspend fun searchByTag(query: String, limit: Int): List<MangaWithTags>

	fun observeInCategories(
		categoryIds: Collection<Long>, order: ListSortOrder, filterOptions: Set<ListFilterOption>,
		limit: Int, pinned: List<Long> = emptyList(),
	): Flow<List<FavouriteManga>> = observeAllImpl(
		MangaQueryBuilder("favourites", this)
			.join("LEFT JOIN manga ON favourites.manga_id = manga.manga_id")
			.where("favourites.deleted_at = 0")
			.where(if (categoryIds.isEmpty()) "0" else "favourites.category_id IN (${categoryIds.joinToString(",")})")
			.filters(filterOptions).groupBy("favourites.manga_id")
			.orderBy(getOrderBy(order, pinned)).limit(limit).build(),
	)

	fun observeAll(
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		pinned: List<Long> = emptyList(),
	): Flow<List<FavouriteManga>> = observeAll(0L, order, filterOptions, limit, pinned)

	/** Page canonical titles using the same eligibility as the Downloaded counter. */
	fun observeDownloaded(
		space: FavouriteSpace,
		ownershipCondition: String,
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		pinned: List<Long> = emptyList(),
	): Flow<List<MangaWithTags>> = observeDownloadedImpl(
		downloadedQuery(ownershipCondition, filterOptions)
			.orderBy("${getDownloadedOrderBy(order, pinned, space)}, manga.manga_id")
			.limit(limit)
			.build(),
	)

	private fun downloadedQuery(ownershipCondition: String, filterOptions: Set<ListFilterOption>) =
		MangaQueryBuilder("manga", ::getDownloadedCondition)
			.where("manga.source != 'LOCAL'")
			.where(ownershipCondition)
			.filters(filterOptions - ListFilterOption.Downloaded - ListFilterOption.NOT_DOWNLOADED)

	@Transaction
	@Query("SELECT * FROM favourites WHERE deleted_at = 0 ORDER BY created_at DESC LIMIT :limit OFFSET :offset")
	abstract suspend fun findAllRaw(offset: Int, limit: Int): List<FavouriteManga>

	@Transaction
	@Query(
		"""
		SELECT * FROM favourites
		WHERE deleted_at = 0
		ORDER BY manga_id, category_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstForBackup(limit: Int): List<FavouriteManga>

	@Transaction
	@Query(
		"""
		SELECT * FROM favourites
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
	): List<FavouriteManga>

	@Query("SELECT DISTINCT manga_id FROM favourites WHERE deleted_at = 0 AND category_id IN (SELECT category_id FROM favourite_categories WHERE (`track` = 1 OR download_new_chapters = 1) AND deleted_at = 0)")
	abstract suspend fun findIdsWithTrackOrNewChaptersDownload(): LongArray

	@Query("SELECT EXISTS(SELECT 1 FROM favourites LEFT JOIN favourite_categories ON favourite_categories.category_id = favourites.category_id WHERE favourites.manga_id = :mangaId AND favourites.deleted_at = 0 AND favourite_categories.deleted_at = 0 AND favourite_categories.download_new_chapters = 1)")
	abstract suspend fun isNewChaptersDownloadEnabled(mangaId: Long): Boolean

	@Transaction
	@Query(
		"SELECT * FROM favourites WHERE category_id = :categoryId AND deleted_at = 0 " +
			"GROUP BY manga_id ORDER BY created_at DESC",
	)
	abstract suspend fun findAll(categoryId: Long): List<FavouriteManga>

	fun observeAll(
		categoryId: Long,
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		pinned: List<Long> = emptyList(),
	): Flow<List<FavouriteManga>> = observeAllImpl(
		MangaQueryBuilder(TABLE_FAVOURITES, this)
			.join("LEFT JOIN manga ON favourites.manga_id = manga.manga_id")
			.where("deleted_at = 0")
			.where(
				if (categoryId != 0L) {
					"category_id = $categoryId"
				} else {
					"(SELECT show_in_lib FROM favourite_categories WHERE favourite_categories.category_id = favourites.category_id) = 1"
				},
			)
			.filters(filterOptions)
			.apply {
				if (categoryId == 0L) {
					groupBy("favourites.manga_id")
				}
			}
			.orderBy(getOrderBy(order, pinned))
			.limit(limit)
			.build(),
	)

	suspend fun findCovers(categoryId: Long, order: ListSortOrder): List<Cover> {
		val orderBy = getOrderBy(order)

		@Language("RoomSql")
		val query = SimpleSQLiteQuery(
			"SELECT manga.cover_url AS url, manga.source AS source FROM favourites " +
				"LEFT JOIN manga ON favourites.manga_id = manga.manga_id " +
				"WHERE favourites.category_id = ? AND deleted_at = 0 ORDER BY $orderBy LIMIT 3",
			arrayOf<Any>(categoryId),
		)
		return findCoversImpl(query)
	}

	suspend fun findCovers(order: ListSortOrder, limit: Int): List<Cover> {
		val orderBy = getOrderBy(order)

		@Language("RoomSql")
		val query = SimpleSQLiteQuery(
			"SELECT manga.cover_url AS url, manga.source AS source FROM favourites " +
				"LEFT JOIN manga ON favourites.manga_id = manga.manga_id " +
				"WHERE deleted_at = 0 AND " +
				"(SELECT show_in_lib FROM favourite_categories WHERE favourite_categories.category_id = favourites.category_id) = 1 " +
				"GROUP BY manga.manga_id ORDER BY $orderBy LIMIT ?",
			arrayOf<Any>(limit),
		)
		return findCoversImpl(query)
	}

	@Query("SELECT COUNT(DISTINCT manga_id) FROM favourites WHERE deleted_at = 0")
	abstract fun observeMangaCount(): Flow<Int>

	@Query("SELECT * FROM favourites WHERE manga_id = :mangaId AND deleted_at = 0")
	abstract suspend fun findAllRaw(mangaId: Long): List<FavouriteEntity>

	/** All rows INCLUDING soft-deleted tombstones — used by cloud sync to propagate deletions. */
	@Query("SELECT * FROM favourites")
	abstract suspend fun findAllForSync(): List<FavouriteEntity>

	@Query("SELECT favourite_categories.* FROM favourites LEFT JOIN favourite_categories ON favourite_categories.category_id = favourites.category_id WHERE favourites.manga_id = :mangaId AND favourites.deleted_at = 0")
	abstract fun observeCategories(mangaId: Long): Flow<List<FavouriteCategoryEntity>>

	@Query("SELECT DISTINCT category_id FROM favourites WHERE manga_id = :mangaId AND deleted_at = 0 ORDER BY favourites.created_at ASC")
	abstract suspend fun findCategoriesIds(mangaId: Long): List<Long>

	@Query("UPDATE favourites SET deleted_at = :removedAt WHERE manga_id = :mangaId AND deleted_at = 0")
	abstract suspend fun markActiveRemoved(mangaId: Long, removedAt: Long)

	@Query(
		// Normal sync compares max(created_at, deleted_at); the restored row must win over its own tombstone.
		"UPDATE favourites SET deleted_at = 0, created_at = MAX(created_at, :restoredAt, :removedAt + 1) " +
			"WHERE manga_id = :mangaId AND deleted_at = :removedAt " +
			"AND category_id IN (:categoryIds) AND category_id IN " +
			"(SELECT category_id FROM favourite_categories WHERE deleted_at = 0 AND space = 0)",
	)
	abstract suspend fun undoRemoval(mangaId: Long, categoryIds: List<Long>, removedAt: Long, restoredAt: Long)

	@Query("SELECT COUNT(category_id) FROM favourites WHERE manga_id = :mangaId AND deleted_at = 0")
	abstract suspend fun findCategoriesCount(mangaId: Long): Int

	@Query(
		"SELECT manga.source AS count FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id " +
			"WHERE favourites.deleted_at = 0 AND " +
			"(SELECT show_in_lib FROM favourite_categories WHERE favourite_categories.category_id = favourites.category_id) = 1 " +
			"GROUP BY manga.source ORDER BY COUNT(manga.source) DESC LIMIT :limit",
	)
	abstract suspend fun findPopularSources(limit: Int): List<String>

	@Query(
		"SELECT manga.source AS count FROM favourites LEFT JOIN manga ON manga.manga_id = favourites.manga_id " +
			"WHERE favourites.category_id = :categoryId AND favourites.deleted_at = 0 " +
			"GROUP BY manga.source ORDER BY COUNT(manga.source) DESC LIMIT :limit",
	)
	abstract suspend fun findPopularSources(categoryId: Long, limit: Int): List<String>

	fun dump(): Flow<FavouriteManga> = flow {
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

	/** INSERT **/

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun insert(favourite: FavouriteEntity)

	@Insert(onConflict = OnConflictStrategy.REPLACE)
	abstract suspend fun insert(favourites: Collection<FavouriteEntity>)

	/** DELETE **/

	suspend fun delete(mangaId: Long) = setDeletedAt(
		mangaId = mangaId,
		deletedAt = FavouriteMembershipTime.next(),
	)

	suspend fun delete(mangaId: Long, categoryId: Long) = setDeletedAt(
		categoryId = categoryId,
		mangaId = mangaId,
		deletedAt = FavouriteMembershipTime.next(),
	)

	suspend fun deleteAll(categoryId: Long) = setDeletedAtAll(
		categoryId = categoryId,
		deletedAt = FavouriteMembershipTime.next(),
	)

	suspend fun delete(mangaIds: Collection<Long>, categoryIds: Collection<Long>) {
		if (mangaIds.isEmpty() || categoryIds.isEmpty()) return
		setDeletedAt(
			mangaIds = mangaIds,
			categoryIds = categoryIds,
			deletedAt = FavouriteMembershipTime.next(),
		)
	}

	suspend fun recover(mangaId: Long) = setDeletedAt(
		mangaId = mangaId,
		deletedAt = 0L,
	)

	suspend fun recover(categoryId: Long, mangaId: Long) = setDeletedAt(
		categoryId = categoryId,
		mangaId = mangaId,
		deletedAt = 0L,
	)

	@Query("DELETE FROM favourites WHERE deleted_at != 0 AND deleted_at < :maxDeletionTime")
	abstract suspend fun gc(maxDeletionTime: Long)

	/** TOOLS **/

	@Upsert
	abstract suspend fun upsert(entity: FavouriteEntity)

	@Transaction
	@RawQuery(observedEntities = [FavouriteEntity::class])
	protected abstract fun observeAllImpl(query: SupportSQLiteQuery): Flow<List<FavouriteManga>>

	@Transaction
	@RawQuery(observedEntities = [
		LocalMangaIndexEntity::class, FavouriteDownloadIndexEntity::class, ExhentaiPresenceEntity::class, MangaEntity::class,
		FavouriteEntity::class, PrivateFavouriteEntity::class, FavouriteCategoryEntity::class,
		HistoryEntity::class, TrackEntity::class, MangaTagsEntity::class,
	])
	protected abstract fun observeDownloadedImpl(query: SupportSQLiteQuery): Flow<List<MangaWithTags>>

	@RawQuery
	protected abstract suspend fun findDownloadedSearchEntriesImpl(query: SupportSQLiteQuery): List<FavouriteSearchEntry>

	@RawQuery
	protected abstract suspend fun findCoversImpl(query: SupportSQLiteQuery): List<Cover>

	@Query("UPDATE favourites SET deleted_at = :deletedAt WHERE manga_id = :mangaId")
	protected abstract suspend fun setDeletedAt(mangaId: Long, deletedAt: Long)

	@Query("UPDATE favourites SET deleted_at = :deletedAt WHERE manga_id = :mangaId AND category_id = :categoryId")
	protected abstract suspend fun setDeletedAt(categoryId: Long, mangaId: Long, deletedAt: Long)

	@Query(
		"UPDATE favourites SET deleted_at = :deletedAt " +
			"WHERE manga_id IN (:mangaIds) AND category_id IN (:categoryIds)",
	)
	protected abstract suspend fun setDeletedAt(
		mangaIds: Collection<Long>,
		categoryIds: Collection<Long>,
		deletedAt: Long,
	)

	@Query("UPDATE favourites SET deleted_at = :deletedAt WHERE category_id = :categoryId AND deleted_at = 0")
	protected abstract suspend fun setDeletedAtAll(categoryId: Long, deletedAt: Long)

	private fun getOrderBy(sortOrder: ListSortOrder, pinned: List<Long>): String {
		val orderBy = getOrderBy(sortOrder)
		if (pinned.isEmpty()) {
			return orderBy
		}
		val case = buildString {
			append("CASE favourites.manga_id")
			pinned.forEachIndexed { i, id -> append(" WHEN $id THEN $i") }
			append(" ELSE ${pinned.size} END")
		}
		return "$case, $orderBy"
	}

	private fun getOrderBy(sortOrder: ListSortOrder) = sortOrder.toOrderBy(
		dateAdded = "favourites.created_at",
		lastRead = "IFNULL((SELECT updated_at FROM history WHERE history.manga_id = manga.manga_id), 0)",
		progress = "IFNULL((SELECT percent FROM history WHERE history.manga_id = manga.manga_id), 0)",
	)

	private fun getDownloadedOrderBy(sortOrder: ListSortOrder, pinned: List<Long>, space: FavouriteSpace): String {
		val useFavouriteDate = space == FavouriteSpace.NORMAL && sortOrder.type == ListSortOrder.Type.DATE_ADDED
		// Use the earliest active Normal membership when a title belongs to multiple categories.
		val dateAdded = if (useFavouriteDate) {
			"(SELECT MIN(created_at) FROM favourites WHERE favourites.manga_id = manga.manga_id AND deleted_at = 0)"
		} else {
			"manga.details_updated_at"
		}
		val mangaOrderBy = sortOrder.toOrderBy(
			dateAdded = dateAdded,
			lastRead = "IFNULL((SELECT updated_at FROM history WHERE history.manga_id = manga.manga_id), 0)",
			progress = "IFNULL((SELECT percent FROM history WHERE history.manga_id = manga.manga_id), 0)",
		)
		// Titles without a date come last in both directions, ordered by title and ID.
		val orderBy = if (useFavouriteDate) "$dateAdded IS NULL, $mangaOrderBy" else mangaOrderBy
		if (pinned.isEmpty()) return orderBy
		val case = buildString {
			append("CASE manga.manga_id")
			pinned.forEachIndexed { index, id -> append(" WHEN $id THEN $index") }
			append(" ELSE ${pinned.size} END")
		}
		return "$case, $orderBy"
	}

	private fun getDownloadedCondition(option: ListFilterOption): String? = when (option) {
		ListFilterOption.Macro.COMPLETED -> "EXISTS(SELECT * FROM history WHERE history.manga_id = manga.manga_id AND history.percent >= $PROGRESS_COMPLETED)"
		ListFilterOption.Macro.NEW_CHAPTERS -> "(SELECT chapters_new FROM tracks WHERE tracks.manga_id = manga.manga_id) > 0"
		ListFilterOption.Macro.FAVORITE -> "EXISTS(SELECT * FROM favourites WHERE favourites.manga_id = manga.manga_id AND favourites.deleted_at = 0)"
		ListFilterOption.Macro.NSFW -> "manga.nsfw = 1"
		is ListFilterOption.ReadingProgress -> getReadingProgressCondition(option, "manga.manga_id")
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE manga.manga_id = manga_tags.manga_id AND tag_id = ${option.tagId})"
		ListFilterOption.Downloaded -> "1"
		is ListFilterOption.Source -> "manga.source = ${sqlEscapeString(option.mangaSource.name)}"
		is ListFilterOption.State -> option.state?.let { "manga.state = ${sqlEscapeString(it.name)}" }
		else -> null
	}

	override fun getCondition(option: ListFilterOption): String? = when (option) {
		ListFilterOption.Macro.COMPLETED -> "EXISTS(SELECT * FROM history WHERE history.manga_id = favourites.manga_id AND history.percent >= $PROGRESS_COMPLETED)"
		ListFilterOption.Macro.NEW_CHAPTERS -> "(SELECT chapters_new FROM tracks WHERE tracks.manga_id = favourites.manga_id) > 0"
		ListFilterOption.Macro.NSFW -> "manga.nsfw = 1"
		is ListFilterOption.ReadingProgress -> getReadingProgressCondition(option, "favourites.manga_id")
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE favourites.manga_id = manga_tags.manga_id AND tag_id = ${option.tagId})"
		ListFilterOption.Downloaded -> "EXISTS(SELECT * FROM local_index WHERE local_index.manga_id = favourites.manga_id)"
		is ListFilterOption.Source -> "manga.source = ${sqlEscapeString(option.mangaSource.name)}"
		is ListFilterOption.State -> option.state?.let { "manga.state = ${sqlEscapeString(it.name)}" }
		else -> null
	}

	private fun getReadingProgressCondition(
		option: ListFilterOption.ReadingProgress,
		mangaId: String,
	): String = when (option) {
		ListFilterOption.ReadingProgress.UNREAD ->
			"NOT EXISTS(SELECT 1 FROM history WHERE history.manga_id = $mangaId AND history.percent > 0)"
		ListFilterOption.ReadingProgress.IN_PROGRESS ->
			"EXISTS(SELECT 1 FROM history WHERE history.manga_id = $mangaId AND history.percent > 0 AND history.percent < $PROGRESS_COMPLETED)"
		ListFilterOption.ReadingProgress.COMPLETED ->
			"EXISTS(SELECT 1 FROM history WHERE history.manga_id = $mangaId AND history.percent >= $PROGRESS_COMPLETED)"
	}
}
