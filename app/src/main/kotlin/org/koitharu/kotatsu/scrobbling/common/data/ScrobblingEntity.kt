package org.koitharu.kotatsu.scrobbling.common.data

import androidx.room.ColumnInfo
import androidx.room.Entity

@Entity(
	tableName = "scrobblings",
	primaryKeys = ["scrobbler", "id", "manga_id"],
)
data class ScrobblingEntity(
	@ColumnInfo(name = "scrobbler") val scrobbler: Int,
	@ColumnInfo(name = "id") val id: Int,
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	@ColumnInfo(name = "target_id") val targetId: Long,
	@ColumnInfo(name = "status") val status: String?,
	@ColumnInfo(name = "chapter") val chapter: Int,
	@ColumnInfo(name = "comment") val comment: String?,
	@ColumnInfo(name = "rating") val rating: Float,
	@ColumnInfo(name = "score_account_id") val scoreAccountId: Long? = null,
	@ColumnInfo(name = "score_updated_at", defaultValue = "0") val scoreUpdatedAt: Long = 0L,
) {
	internal fun hasVerifiedScore() =
		scoreAccountId?.let { it > 0 } == true && scoreUpdatedAt > 0 && rating in 0f..1f

	internal fun matchesLink(other: ScrobblingEntity) =
		scrobbler == other.scrobbler && id == other.id && mangaId == other.mangaId && targetId == other.targetId
}
