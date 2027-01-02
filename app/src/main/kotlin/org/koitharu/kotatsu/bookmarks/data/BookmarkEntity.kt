package org.koitharu.kotatsu.bookmarks.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.bookmarks.domain.BOOKMARK_ORIGIN_READER

@Entity(
	tableName = "bookmarks",
	primaryKeys = ["manga_id", "page_id", "space"],
	indices = [Index("space", "percent"), Index("manga_id", "space", "chapter_id")],
	foreignKeys = [
		ForeignKey(
			entity = MangaEntity::class,
			parentColumns = ["manga_id"],
			childColumns = ["manga_id"],
			onDelete = ForeignKey.CASCADE
		),
	]
)
data class BookmarkEntity(
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "page_id") val pageId: Long,
	@ColumnInfo(name = "chapter_id") val chapterId: Long,
	@ColumnInfo(name = "page") val page: Int,
	@ColumnInfo(name = "scroll") val scroll: Int,
	@ColumnInfo(name = "image") val imageUrl: String,
	@ColumnInfo(name = "created_at") val createdAt: Long,
	@ColumnInfo(name = "percent") val percent: Float,
	@ColumnInfo(name = "note") val note: String? = null,
	@ColumnInfo(name = "origin", defaultValue = "'READER'") val origin: String = BOOKMARK_ORIGIN_READER,
	@ColumnInfo(name = "space", defaultValue = "0") val space: Int,
	@ColumnInfo(name = "updated_at", defaultValue = "0") val updatedAt: Long = 0,
)

// Deletion evidence must outlive cleanup of the last reference to a title.
@Entity(tableName = "bookmark_deletions", primaryKeys = ["manga_id", "page_id", "space"])
data class BookmarkDeletion(
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "page_id") val pageId: Long,
	val space: Int,
	@ColumnInfo(name = "deleted_at") val deletedAt: Long,
)

/** Identical ordering on both devices and in the final Room transaction, including clock ties. */
internal fun BookmarkEntity.preferredTo(other: BookmarkEntity): Boolean {
	require(space == other.space && mangaId == other.mangaId && pageId == other.pageId)
	return compareValuesBy(this, other,
		{ it.origin == BOOKMARK_ORIGIN_READER },
		{ maxOf(it.updatedAt, it.createdAt) },
		{ it.note }, { it.imageUrl }, { it.chapterId }, { it.page }, { it.scroll },
		{ it.createdAt }, { it.updatedAt }, { it.percent }, { it.origin },
	) > 0
}
