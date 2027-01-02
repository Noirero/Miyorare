package org.koitharu.kotatsu.details.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import org.koitharu.kotatsu.core.db.entity.MangaEntity

@Entity(
	tableName = "chapter_ratings",
	primaryKeys = ["manga_id", "space", "source", "url"],
	foreignKeys = [ForeignKey(
		entity = MangaEntity::class,
		parentColumns = ["manga_id"],
		childColumns = ["manga_id"],
		onDelete = ForeignKey.CASCADE,
	)],
	indices = [Index(value = ["space", "manga_id"])],
)
data class ChapterRatingEntity(
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "space") val space: Int,
	@ColumnInfo(name = "source") val source: String,
	@ColumnInfo(name = "url") val url: String,
	@ColumnInfo(name = "rating") val rating: Int?,
	@ColumnInfo(name = "updated_at") val updatedAt: Long,
)
