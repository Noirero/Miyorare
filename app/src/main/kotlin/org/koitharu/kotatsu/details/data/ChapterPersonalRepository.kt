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
	fun observe(mangaId: Long, access: BookmarkAccess) = if (access.id == 0) {
		database.getChapterPersonalDao().observe(mangaId).map { entries ->
			entries.associate { it.key() to it.toMetadata() }
		}
	} else {
		val metadata = combine(
			database.getChapterPersonalDao().observe(mangaId),
			database.getReadingNotesDao().observeChapters(mangaId, access.id),
		) { ratings, notes ->
			val result = LinkedHashMap<ChapterPersonalKey, ChapterPersonalMetadata>()
			for (row in ratings) {
				if (row.rating != null) result[row.key()] = ChapterPersonalMetadata(rating = row.rating)
			}
			for (row in notes) {
				val key = ChapterPersonalKey(row.source, row.url)
				result[key] = ChapterPersonalMetadata.normalized(result[key]?.rating, row.text)
			}
			result.toMap()
		}
		access.observe(metadata, emptyMap())
	}

	suspend fun get(mangaId: Long, key: ChapterPersonalKey, access: BookmarkAccess): ChapterPersonalMetadata =
		database.withTransaction {
			access.checkActive()
			val legacy = database.getChapterPersonalDao().find(mangaId, key.source, key.url)
			val note = if (access.id == 0) legacy?.note else {
				database.getReadingNotesDao().find(mangaId, key.source, key.url, access.id)?.text
			}
			access.checkActive()
			ChapterPersonalMetadata.normalized(legacy?.rating, note)
		}

	suspend fun set(manga: Manga, key: ChapterPersonalKey, rating: Int?, note: String?, access: BookmarkAccess) {
		require(key.source.isNotBlank() && key.url.isNotBlank())
		val metadata = ChapterPersonalMetadata.normalized(rating, note)
		database.withTransaction {
			access.checkActive()
			val dao = database.getChapterPersonalDao()
			val legacyNote = if (access.id == 0) metadata.note else {
				dao.find(manga.id, key.source, key.url)?.note
			}
			if (rating == null && legacyNote == null && metadata.note == null) {
				dao.delete(manga.id, key.source, key.url)
			} else {
				// As with bookmarks, a user annotation pins its manga even when it is not a favourite.
				val tags = manga.tags.toEntities()
				database.getTagsDao().upsert(tags)
				database.getMangaDao().upsert(manga.toEntity(), tags)
				if (rating == null && legacyNote == null) dao.delete(manga.id, key.source, key.url)
				else dao.upsert(ChapterPersonalEntity(manga.id, key.source, key.url, rating, legacyNote))
			}
			if (access.id != 0) {
				database.getReadingNotesDao().edit(manga.id, key.source, key.url, access.id, metadata.note)
			}
			access.checkActive()
		}
	}
}
