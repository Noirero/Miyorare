package org.koitharu.kotatsu.favourites.data

import androidx.room.ColumnInfo
import androidx.sqlite.db.SimpleSQLiteQuery
import org.koitharu.kotatsu.core.db.MangaQueryBuilder
import org.koitharu.kotatsu.list.domain.ListFilterOption

/**
 * Lightweight projection used for library category counts.
 *
 * Counting badges only needs the favourite/category relationship and the stored source name. Keeping
 * this separate from [FavouriteManga] avoids materialising Manga details and tags for every category.
 */
data class FavouriteMembership(
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "category_id") val categoryId: Long,
	@ColumnInfo(name = "source") val source: String,
)

/** Reuse the list DAO predicates without loading tags, covers or chapter details for badges. */
internal fun FavouriteSpace.membershipQuery(
	callback: MangaQueryBuilder.ConditionCallback,
	filters: Set<ListFilterOption>,
): SimpleSQLiteQuery {
	val table = if (this == FavouriteSpace.PRIVATE) "private_favourites" else "favourites"
	val rows = MangaQueryBuilder(table, callback)
		.join("INNER JOIN manga ON manga.manga_id = $table.manga_id")
		.where("$table.deleted_at = 0")
		.where("EXISTS (SELECT 1 FROM favourite_categories c WHERE c.category_id = $table.category_id " +
			"AND c.space = $dbValue AND c.deleted_at = 0 AND c.show_in_lib = 1)")
		.filters(filters)
		.build()
	return SimpleSQLiteQuery("SELECT manga_id, category_id, source FROM (" + rows.sql + ")")
}
