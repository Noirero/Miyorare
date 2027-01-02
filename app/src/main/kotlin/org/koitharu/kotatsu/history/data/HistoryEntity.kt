package org.koitharu.kotatsu.history.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import org.koitharu.kotatsu.core.db.TABLE_HISTORY
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

@Entity(
	tableName = TABLE_HISTORY,
	primaryKeys = ["manga_id", "space"],
	indices = [Index(value = ["space", "deleted_at", "updated_at", "manga_id"])],
	foreignKeys = [
		ForeignKey(
			entity = MangaEntity::class,
			parentColumns = ["manga_id"],
			childColumns = ["manga_id"],
			onDelete = ForeignKey.CASCADE,
		),
	],
)
data class HistoryEntity(
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "created_at") val createdAt: Long,
	@ColumnInfo(name = "updated_at") val updatedAt: Long,
	@ColumnInfo(name = "chapter_id") val chapterId: Long,
	@ColumnInfo(name = "page") val page: Int,
	@ColumnInfo(name = "scroll") val scroll: Float,
	@ColumnInfo(name = "percent") val percent: Float,
	@ColumnInfo(name = "deleted_at") val deletedAt: Long,
	@ColumnInfo(name = "chapters") val chaptersCount: Int,
	@ColumnInfo(name = "space", defaultValue = "0") val space: Int,
)

// ZIP and Drive carry Normal history only. Membership cannot grant access to another cursor,
// even when the title is on both shelves or the local row is a tombstone.
internal fun HistoryEntity.canImportOver(local: HistoryEntity?): Boolean =
	space == FavouriteSpace.NORMAL.dbValue && (local == null || local.space == space)

internal const val HISTORY_OWNER_CONFLICT = "Skipped history: incompatible reading space"
