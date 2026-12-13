package org.koitharu.kotatsu.suggestions.data

import android.database.DatabaseUtils.sqlEscapeString
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.MangaTagsEntity
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.core.db.entity.TagEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.domain.ListFilterOption

@Dao
abstract class SuggestionDao : MangaQueryBuilder.ConditionCallback {

	@Transaction
	@Query(
		"""
		SELECT * FROM suggestions
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = suggestions.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = suggestions.manga_id AND f.deleted_at = 0)
		ORDER BY relevance DESC
		""",
	)
	abstract fun observeAll(): Flow<List<SuggestionWithManga>>

	fun observeAll(
		limit: Int,
		filterOptions: Collection<ListFilterOption>
	): Flow<List<SuggestionWithManga>> = observeAllImpl(
		MangaQueryBuilder("suggestions", this)
			.where(PRIVATE_SAFE_CONDITION)
			.filters(filterOptions)
			.orderBy("relevance DESC")
			.limit(limit)
			.build(),
	)

	@Transaction
	@Query(
		"""
		SELECT manga.* FROM suggestions LEFT JOIN manga ON manga.manga_id = suggestions.manga_id
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = suggestions.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = suggestions.manga_id AND f.deleted_at = 0)
		ORDER BY relevance DESC LIMIT :limit
		""",
	)
	abstract suspend fun getTopManga(limit: Int): List<MangaWithTags>

	@Query(
		"""
		SELECT manga.title FROM suggestions LEFT JOIN manga ON suggestions.manga_id = manga.manga_id
		WHERE manga.title LIKE :query
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = suggestions.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = suggestions.manga_id AND f.deleted_at = 0)
			)
		""",
	)
	abstract suspend fun getTitles(query: String): List<String>

	@Query(
		"""
		SELECT tags.* FROM suggestions
		LEFT JOIN tags ON (tag_id IN (SELECT tag_id FROM manga_tags WHERE manga_tags.manga_id = suggestions.manga_id))
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = suggestions.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = suggestions.manga_id AND f.deleted_at = 0)
		GROUP BY tag_id ORDER BY COUNT(tags.tag_id) DESC LIMIT :limit
		""",
	)
	abstract suspend fun getTopTags(limit: Int): List<TagEntity>

	@Query(
		"""
		SELECT manga.source AS count FROM suggestions LEFT JOIN manga ON manga.manga_id = suggestions.manga_id
		WHERE EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
			OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = suggestions.manga_id AND pf.deleted_at = 0)
			OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = suggestions.manga_id AND f.deleted_at = 0)
		GROUP BY manga.source ORDER BY COUNT(manga.source) DESC LIMIT :limit
		""",
	)
	abstract suspend fun getTopSources(limit: Int): List<String>

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	abstract suspend fun insert(entity: SuggestionEntity): Long

	@Update
	abstract suspend fun update(entity: SuggestionEntity): Int

	@Query("DELETE FROM suggestions WHERE manga_id IN (:ids)")
	abstract suspend fun deleteExcluded(ids: List<Long>)

	@Query("DELETE FROM suggestions")
	abstract suspend fun deleteAll()

	@Transaction
	open suspend fun upsert(entity: SuggestionEntity) {
		if (update(entity) == 0) {
			insert(entity)
		}
	}

	@Transaction
	@RawQuery(
		observedEntities = [
			SuggestionEntity::class,
			FavouriteEntity::class,
			PrivateFavouriteEntity::class,
			FavouriteCategoryEntity::class,
		],
	)
	protected abstract fun observeAllImpl(query: SupportSQLiteQuery): Flow<List<SuggestionWithManga>>

	/** Keep the existing eligibility predicate; count membership once even for multiple categories. */
	fun observeDiscovery(filterOptions: Collection<ListFilterOption>): Flow<List<SuggestionDiscoveryRow>> {
		val query = MangaQueryBuilder("suggestions", this)
			.where(PRIVATE_SAFE_CONDITION)
			.filters(filterOptions)
			.orderBy("relevance DESC")
			.build()
		return observeDiscoveryImpl(SimpleSQLiteQuery(query.sql.replaceFirst(
			"SELECT * FROM ",
			"SELECT suggestions.*, EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = suggestions.manga_id AND f.deleted_at = 0) AS in_normal_library FROM ",
		)))
	}

	@Transaction
	@RawQuery(observedEntities = [
		SuggestionEntity::class, MangaEntity::class, MangaTagsEntity::class,
		FavouriteEntity::class, PrivateFavouriteEntity::class, FavouriteCategoryEntity::class,
	])
	protected abstract fun observeDiscoveryImpl(query: SupportSQLiteQuery): Flow<List<SuggestionDiscoveryRow>>

	override fun getCondition(option: ListFilterOption): String? = when (option) {
		ListFilterOption.Macro.NSFW -> "(SELECT nsfw FROM manga WHERE manga.manga_id = suggestions.manga_id) = 1"
		is ListFilterOption.Tag -> "EXISTS(SELECT * FROM manga_tags WHERE manga_tags.manga_id = suggestions.manga_id AND tag_id = ${option.tagId})"
		is ListFilterOption.Source -> "(SELECT source FROM manga WHERE manga.manga_id = suggestions.manga_id) = ${
			sqlEscapeString(
				option.mangaSource.name,
			)
		}"

		is ListFilterOption.State -> option.state?.let {
			"(SELECT state FROM manga WHERE manga.manga_id = suggestions.manga_id) = ${sqlEscapeString(it.name)}"
		}

		else -> null
	}

	private companion object {
		val PRIVATE_SAFE_CONDITION =
			"(" + PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL +
				" OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = suggestions.manga_id AND pf.deleted_at = 0) " +
				"OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = suggestions.manga_id AND f.deleted_at = 0))"
	}
}
