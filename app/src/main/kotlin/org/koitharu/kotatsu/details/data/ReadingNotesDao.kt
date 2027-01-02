package org.koitharu.kotatsu.details.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class ReadingNotesDao {

	@Query("SELECT * FROM reading_notes WHERE manga_id = :id AND source = :source AND url = :url AND space = :space")
	abstract suspend fun find(id: Long, source: String, url: String, space: Int): ReadingNoteEntity?

	@Query("SELECT * FROM reading_notes WHERE manga_id = :id AND source = '' AND url = '' AND space = :space")
	abstract fun observeTitle(id: Long, space: Int): Flow<ReadingNoteEntity?>

	@Query("SELECT * FROM reading_notes WHERE space = :space AND source = '' AND url = ''")
	abstract suspend fun titleNotes(space: Int): List<ReadingNoteEntity>

	@Query("SELECT * FROM reading_notes WHERE manga_id = :id AND space = :space AND text IS NOT NULL")
	abstract suspend fun activeForTitle(id: Long, space: Int): List<ReadingNoteEntity>

	@Query("SELECT * FROM reading_notes WHERE manga_id = :id AND space = :space AND source != ''")
	abstract fun observeChapters(id: Long, space: Int): Flow<List<ReadingNoteEntity>>

	@Query("""
		SELECT * FROM reading_notes WHERE space = :space AND text IS NOT NULL
		ORDER BY updated_at DESC, manga_id, source, url LIMIT :limit OFFSET :offset
	""")
	abstract suspend fun list(space: Int, limit: Int, offset: Int): List<ReadingNoteEntity>

	@Query("SELECT count(*) FROM reading_notes WHERE space = :space AND text IS NOT NULL")
	abstract suspend fun count(space: Int): Int

	@Query("SELECT * FROM reading_notes WHERE space = :space ORDER BY manga_id, source, url")
	abstract suspend fun snapshotForBackup(space: Int): List<ReadingNoteEntity>

	// A compatibility writer may leave an old Normal chapter note without a scoped row.
	@Query("""SELECT item.* FROM reading_notes item WHERE item.space = 0
		AND ${org.koitharu.kotatsu.core.db.dao.NORMAL_PERSONAL_OWNER}
		UNION ALL
		SELECT item.manga_id, item.source, item.url, 0, item.note, 0, 0 FROM chapter_personal item
		WHERE item.note IS NOT NULL AND ${org.koitharu.kotatsu.core.db.dao.NORMAL_PERSONAL_OWNER}
		AND NOT EXISTS(SELECT 1 FROM reading_notes n WHERE n.space = 0
			AND n.manga_id = item.manga_id AND n.source = item.source AND n.url = item.url)
		ORDER BY manga_id, source, url""")
	abstract suspend fun normalSnapshot(): List<ReadingNoteEntity>

	@Upsert
	protected abstract suspend fun upsert(note: ReadingNoteEntity)

	/** A null text is a deletion marker; keep it even after a title or chapter disappears. */
	@Transaction
	open suspend fun edit(id: Long, source: String, url: String, space: Int, text: String?) {
		val previous = find(id, source, url, space)
		if (previous?.text == text) return
		val normalized = text?.trim()?.takeIf(String::isNotEmpty)
		if (previous?.text == normalized) return
		val time = maxOf(System.currentTimeMillis(), (previous?.updatedAt ?: 0) + 1)
		upsert(ReadingNoteEntity(id, source, url, space, normalized, previous?.createdAt ?: time, time))
	}

	/** Deletion wins ties. Conflicting edits at the same time converge in either arrival order. */
	@Transaction
	open suspend fun restore(note: ReadingNoteEntity) {
		require(note.space in 0..1 && note.updatedAt in 0 until Long.MAX_VALUE)
		require(note.createdAt in 0..note.updatedAt && (note.source.isEmpty() == note.url.isEmpty()))
		val previous = find(note.mangaId, note.source, note.url, note.space)
		if (previous != null && note.updatedAt == 0L) return
		if (previous == null || note.updatedAt > previous.updatedAt ||
			(note.updatedAt == previous.updatedAt && previous.text != null &&
				(note.text == null || note.text > previous.text))
		) upsert(note)
	}
}
