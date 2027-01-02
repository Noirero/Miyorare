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

	@Query("SELECT * FROM reading_notes WHERE space = :space AND source = '' AND url = '' AND text IS NOT NULL")
	abstract suspend fun titleNotes(space: Int): List<ReadingNoteEntity>

	@Query("SELECT * FROM reading_notes WHERE manga_id = :id AND space = :space AND text IS NOT NULL")
	abstract suspend fun activeForTitle(id: Long, space: Int): List<ReadingNoteEntity>

	@Query("SELECT * FROM reading_notes WHERE manga_id = :id AND space = :space AND text IS NOT NULL AND source != ''")
	abstract fun observeChapters(id: Long, space: Int): Flow<List<ReadingNoteEntity>>

	@Query("""
		SELECT * FROM reading_notes WHERE space = :space AND text IS NOT NULL
		ORDER BY updated_at DESC, manga_id, source, url LIMIT :limit OFFSET :offset
	""")
	abstract suspend fun list(space: Int, limit: Int, offset: Int): List<ReadingNoteEntity>

	@Query("SELECT count(*) FROM reading_notes WHERE space = :space AND text IS NOT NULL")
	abstract suspend fun count(space: Int): Int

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
		if (previous == null || note.updatedAt > previous.updatedAt ||
			(note.updatedAt == previous.updatedAt && previous.text != null &&
				(note.text == null || note.text > previous.text))
		) upsert(note)
	}
}
