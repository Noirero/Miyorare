package org.koitharu.kotatsu.tracker.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import org.koitharu.kotatsu.core.db.entity.MangaEntity

@Entity(
	tableName = "track_logs",
	indices = [Index(value = ["event_id"], unique = true)],
	foreignKeys = [
		ForeignKey(
			entity = MangaEntity::class,
			parentColumns = ["manga_id"],
			childColumns = ["manga_id"],
			onDelete = ForeignKey.CASCADE,
		),
	],
)
class TrackLogEntity(
	@PrimaryKey(autoGenerate = true)
	@ColumnInfo(name = "id") val id: Long = 0L,
	@ColumnInfo(name = "manga_id", index = true) val mangaId: Long,
	@ColumnInfo(name = "chapters") val chapters: String,
	@ColumnInfo(name = "chapter_ids", defaultValue = "") val chapterIds: String = "",
	@ColumnInfo(name = "created_at") val createdAt: Long,
	@ColumnInfo(name = "unread") val isUnread: Boolean,
	@ColumnInfo(name = "space", defaultValue = "-1") val space: Int = -1,
	@ColumnInfo(name = "event_id", defaultValue = "''") val eventId: String = java.util.UUID.randomUUID().toString(),
)

/** -1 is the original, unassigned counter. It is never consumed by a space. */
@Entity(tableName = "feed_counters", primaryKeys = ["manga_id", "space"],
	foreignKeys = [ForeignKey(entity = MangaEntity::class, parentColumns = ["manga_id"],
		childColumns = ["manga_id"], onDelete = ForeignKey.CASCADE)])
data class FeedCounter(
	@ColumnInfo(name = "manga_id") val mangaId: Long,
	val space: Int,
	val count: Int,
)

/** Untrusted archive rows stay detached from live manga, search and export. */
@Entity(tableName = "feed_quarantine")
class HeldFeedRow(@PrimaryKey val key: String, val payload: String) {
	companion object {
		fun archive(kind: String, index: Int, payload: String): HeldFeedRow {
			val id = java.util.UUID.nameUUIDFromBytes(payload.toByteArray())
			return HeldFeedRow("$kind:$index:$id", payload)
		}
	}
}

@Entity(tableName = "feed_deletions")
class FeedDeletion(@PrimaryKey val identity: String)
