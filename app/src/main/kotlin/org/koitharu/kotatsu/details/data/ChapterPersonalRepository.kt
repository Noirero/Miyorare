package org.koitharu.kotatsu.details.data

import androidx.room.withTransaction
import dagger.Reusable
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.parsers.model.Manga

@Reusable
class ChapterPersonalRepository @Inject constructor(private val database: MangaDatabase) {
	fun observe(mangaId: Long, access: BookmarkAccess, notesAllowed: Boolean = true): kotlinx.coroutines.flow.Flow<Map<ChapterPersonalKey, ChapterPersonalMetadata>> {
		if (!notesAllowed) return access.observe(database.getChapterPersonalDao().observe(mangaId).map { rows ->
			rows.mapNotNull { row -> row.rating?.let { row.key() to ChapterPersonalMetadata(rating = it) } }.toMap()
		}, emptyMap())
		val metadata = combine(
			database.getChapterPersonalDao().observe(mangaId),
			database.getReadingNotesDao().observeChapters(mangaId, access.id),
		) { ratings, notes ->
			val result = LinkedHashMap<ChapterPersonalKey, ChapterPersonalMetadata>()
			for (row in ratings) {
				val legacy = ChapterPersonalMetadata.normalized(row.rating, row.note.takeIf { access.id == 0 })
				if (!legacy.isEmpty) result[row.key()] = legacy
			}
			for (row in notes) {
				val key = ChapterPersonalKey(row.source, row.url)
				val metadata = ChapterPersonalMetadata.normalized(result[key]?.rating, row.text)
				if (metadata.isEmpty) result.remove(key) else result[key] = metadata
			}
			result.toMap()
		}
		return access.observe(metadata, emptyMap())
	}

	suspend fun get(mangaId: Long, key: ChapterPersonalKey, access: BookmarkAccess, notesAllowed: Boolean = true): ChapterPersonalMetadata =
		database.withTransaction {
			access.checkActive()
			val legacy = database.getChapterPersonalDao().find(mangaId, key.source, key.url)
			if (!notesAllowed) {
				access.checkActive()
				return@withTransaction ChapterPersonalMetadata(rating = legacy?.rating)
			}
			val scoped = database.getReadingNotesDao().find(mangaId, key.source, key.url, access.id)
			val note = if (scoped != null) scoped.text else legacy?.note.takeIf { access.id == 0 }
			access.checkActive()
			ChapterPersonalMetadata.normalized(legacy?.rating, note)
		}

	suspend fun set(
		manga: Manga, key: ChapterPersonalKey, rating: Int?, note: String?, access: BookmarkAccess,
		ratingChanged: Boolean = true, notesAllowed: Boolean = true,
	) {
		require(key.source.isNotBlank() && key.url.isNotBlank())
		val metadata = ChapterPersonalMetadata.normalized(rating, note)
		database.withTransaction {
			access.checkActive()
			val dao = database.getChapterPersonalDao()
			val legacy = dao.find(manga.id, key.source, key.url)
			val savedRating = if (ratingChanged) metadata.rating else legacy?.rating
			val legacyNote = if (notesAllowed && access.id == 0) metadata.note else legacy?.note
			if (savedRating == null && legacyNote == null && metadata.note == null) {
				dao.delete(manga.id, key.source, key.url)
			} else {
				// As with bookmarks, a user annotation pins its manga even when it is not a favourite.
				val tags = manga.tags.toEntities()
				database.getTagsDao().upsert(tags)
				database.getMangaDao().upsert(manga.toEntity(), tags)
				if (savedRating == null && legacyNote == null) dao.delete(manga.id, key.source, key.url)
				else dao.upsert(ChapterPersonalEntity(manga.id, key.source, key.url, savedRating, legacyNote))
			}
			if (notesAllowed) {
				val scoped = database.getReadingNotesDao()
				if (access.id == 0 && legacy?.note != null && scoped.find(manga.id, key.source, key.url, 0) == null) {
					scoped.restore(ReadingNoteEntity(manga.id, key.source, key.url, 0, legacy.note, 0, 0))
				}
				scoped.edit(manga.id, key.source, key.url, access.id, metadata.note)
			}
			access.checkActive()
		}
	}
}
