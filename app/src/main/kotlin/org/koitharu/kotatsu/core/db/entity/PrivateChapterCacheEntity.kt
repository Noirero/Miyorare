package org.koitharu.kotatsu.core.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/** Evidence for the shared cache, independent of the lifetime of a reading history row. */
@Entity(
	tableName = "private_chapter_cache",
	foreignKeys = [ForeignKey(
		entity = MangaEntity::class,
		parentColumns = ["manga_id"],
		childColumns = ["manga_id"],
		onDelete = ForeignKey.CASCADE,
	)],
)
data class PrivateChapterCacheEntity(@PrimaryKey @ColumnInfo(name = "manga_id") val mangaId: Long)
