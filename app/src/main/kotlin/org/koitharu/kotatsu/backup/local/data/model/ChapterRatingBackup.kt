package org.koitharu.kotatsu.backup.local.data.model

import androidx.room.ColumnInfo
import androidx.room.Embedded
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.koitharu.kotatsu.details.data.ChapterRatingEntity

@Serializable
internal data class ChapterRatingBackup(
	@SerialName("manga_id") val mangaId: Long,
	@SerialName("manga_source") val mangaSource: String,
	@SerialName("manga_url") val mangaUrl: String,
	val space: Int,
	val source: String,
	val url: String,
	val rating: Int?,
	@SerialName("updated_at") val updatedAt: Long,
) {
	constructor(item: ChapterRatingBackupRow) : this(
		item.row.mangaId, item.mangaSource, item.mangaUrl, item.row.space,
		item.row.source, item.row.url, item.row.rating, item.row.updatedAt,
	)

	fun toEntity(expectedSpace: Int): ChapterRatingEntity? {
		if (space != expectedSpace || source.isBlank() || url.isBlank() ||
			(rating != null && rating !in 1..5) || updatedAt !in 0L until Long.MAX_VALUE
		) return null
		return ChapterRatingEntity(mangaId, space, source, url, rating, updatedAt)
	}
}

internal data class ChapterRatingBackupRow(
	@Embedded val row: ChapterRatingEntity,
	@ColumnInfo(name = "manga_source") val mangaSource: String,
	@ColumnInfo(name = "manga_url") val mangaUrl: String,
	val exportable: Boolean,
)
