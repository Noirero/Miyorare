package org.koitharu.kotatsu.details.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * Empty chapter source and URL identify a title note. Chapter notes use the existing source-owned
 * locator. Notes can outlive the chapter cache and title rows, including legacy title preferences.
 */
@Entity(
	tableName = "reading_notes",
	primaryKeys = ["manga_id", "source", "url", "space"],
	indices = [
		Index(
			value = ["space", "updated_at", "manga_id", "source", "url"],
			orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.ASC, Index.Order.ASC, Index.Order.ASC],
			name = "index_reading_notes_space_order",
		),
		Index("space", "source", "url"),
	],
)
data class ReadingNoteEntity(
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	val source: String,
	val url: String,
	val space: Int,
	val text: String?,
	@ColumnInfo(name = "created_at") val createdAt: Long,
	@ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
	override fun toString() = "ReadingNote(space=$space)"
}
