package org.koitharu.kotatsu.details.data

import androidx.room.withTransaction
import dagger.Reusable
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.parsers.model.Manga

@Reusable
class ChapterPersonalRepository @Inject constructor(private val database: MangaDatabase) {
	fun observe(
		mangaId: Long, access: BookmarkAccess, notesAllowed: Boolean = true, ratingsAllowed: Boolean = false,
	): Flow<Map<ChapterPersonalKey, ChapterPersonalMetadata>> {
		val ratings = if (ratingsAllowed) {
			access.observeRatings(database.getChapterRatingsDao().observe(mangaId, access.id), emptyList())
		} else flowOf(emptyList())
		val legacy = if (notesAllowed && access.id == 0) database.getChapterPersonalDao().observe(mangaId) else flowOf(emptyList())
		val notes = if (notesAllowed) database.getReadingNotesDao().observeChapters(mangaId, access.id) else flowOf(emptyList())
		val metadata = combine(ratings, legacy, notes) { ratingRows, legacyRows, noteRows ->
			val result = LinkedHashMap<ChapterPersonalKey, ChapterPersonalMetadata>()
			for (row in ratingRows) {
				val rating = row.rating?.takeIf { it in 1..5 } ?: continue
				result[ChapterPersonalKey(row.source, row.url)] = ChapterPersonalMetadata(rating = rating)
			}
			for (row in legacyRows) {
				val key = row.key()
				val metadata = ChapterPersonalMetadata.normalized(result[key]?.rating, row.note)
				if (!metadata.isEmpty) result[key] = metadata
			}
			for (row in noteRows) {
				val key = ChapterPersonalKey(row.source, row.url)
				val metadata = ChapterPersonalMetadata.normalized(result[key]?.rating, row.text)
				if (metadata.isEmpty) result.remove(key) else result[key] = metadata
			}
			result.toMap()
		}
		return access.observe(metadata, emptyMap())
	}

	suspend fun get(
		mangaId: Long, key: ChapterPersonalKey, access: BookmarkAccess, notesAllowed: Boolean = true, ratingsAllowed: Boolean = false,
	): ChapterPersonalMetadata =
		database.withTransaction {
			access.checkActive()
			val rating = if (ratingsAllowed) {
				access.checkRatingActive()
				database.getChapterRatingsDao().find(mangaId, access.id, key.source, key.url)?.rating?.takeIf { it in 1..5 }
			} else null
			val scoped = if (notesAllowed) database.getReadingNotesDao().find(mangaId, key.source, key.url, access.id) else null
			val note = if (scoped != null) scoped.text else if (notesAllowed && access.id == 0) {
				database.getChapterPersonalDao().find(mangaId, key.source, key.url)?.note
			} else null
			access.checkActive()
			if (ratingsAllowed) access.checkRatingActive()
			ChapterPersonalMetadata.normalized(rating, note)
		}

	suspend fun set(
		manga: Manga, key: ChapterPersonalKey, rating: Int?, note: String?, access: BookmarkAccess,
		ratingChanged: Boolean = true, notesAllowed: Boolean = true, ratingsAllowed: Boolean = false,
		noteChanged: Boolean = true,
	) {
		require(key.source.isNotBlank() && key.url.isNotBlank())
		val writeRating = ratingsAllowed && ratingChanged
		val writeNote = notesAllowed && noteChanged
		if (!writeRating && !writeNote) return
		val metadata = ChapterPersonalMetadata.normalized(rating.takeIf { writeRating }, note.takeIf { writeNote })
		database.withTransaction {
			access.checkActive()
			if (writeRating) access.checkRatingActive()
			if (!metadata.isEmpty) {
				// As with bookmarks, a user annotation pins its manga even when it is not a favourite.
				val tags = manga.tags.toEntities()
				database.getTagsDao().upsert(tags)
				database.getMangaDao().upsert(manga.toEntity(), tags)
			}
			if (writeRating) database.getChapterRatingsDao().edit(manga.id, access.id, key, metadata.rating)
			if (writeNote) {
				val scoped = database.getReadingNotesDao()
				if (access.id == 0) {
					val legacy = database.getChapterPersonalDao()
					val previous = legacy.find(manga.id, key.source, key.url)
					if (previous?.note != null && scoped.find(manga.id, key.source, key.url, access.id) == null) {
						scoped.restore(ReadingNoteEntity(manga.id, key.source, key.url, access.id, previous.note, 0, 0))
					}
					if (metadata.note == null) legacy.delete(manga.id, key.source, key.url)
					else legacy.upsert(ChapterPersonalEntity(manga.id, key.source, key.url, null, metadata.note))
				}
				scoped.edit(manga.id, key.source, key.url, access.id, metadata.note)
			}
			access.checkActive()
			if (writeRating) access.checkRatingActive()
		}
	}
}
