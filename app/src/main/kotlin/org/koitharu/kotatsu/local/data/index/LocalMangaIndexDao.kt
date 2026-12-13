package org.koitharu.kotatsu.local.data.index

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import org.koitharu.kotatsu.core.db.entity.MangaWithTags

@Dao
interface LocalMangaIndexDao {

	@Query("SELECT path FROM local_index WHERE manga_id = :mangaId")
	suspend fun findPath(mangaId: Long): String?

	@Query("SELECT * FROM local_index")
	suspend fun findAllEntries(): List<LocalMangaIndexEntity>

	@Query("SELECT * FROM local_index WHERE manga_id IN (:mangaIds)")
	suspend fun findEntries(mangaIds: Collection<Long>): List<LocalMangaIndexEntity>

	@Query("SELECT * FROM local_index WHERE path IN (:paths)")
	suspend fun findEntriesByPaths(paths: Collection<String>): List<LocalMangaIndexEntity>

	@Query("SELECT * FROM local_index WHERE path = :rootPath OR instr(path, :childPrefix) = 1")
	suspend fun findEntriesUnderRoot(rootPath: String, childPrefix: String): List<LocalMangaIndexEntity>

	@Transaction
	@Query("SELECT manga.* FROM manga INNER JOIN local_index ON local_index.manga_id = manga.manga_id")
	suspend fun findAll(): List<MangaWithTags>

	@Transaction
	@Query(
		"SELECT manga.* FROM manga INNER JOIN local_index ON local_index.manga_id = manga.manga_id " +
			"WHERE manga.source = 'LOCAL'",
	)
	suspend fun findAllLocal(): List<MangaWithTags>

	@Transaction
	@Query(
		"SELECT manga.* FROM manga INNER JOIN local_index ON local_index.manga_id = manga.manga_id " +
			"WHERE manga.title = :title COLLATE NOCASE OR (" +
			"substr(manga.title, 1, 1) = '[' AND instr(manga.title, '] ') > 1 AND " +
			"substr(manga.title, instr(manga.title, '] ') + 2) = :title COLLATE NOCASE)",
	)
	suspend fun findAllByTitle(title: String): List<MangaWithTags>

	@Query("SELECT title FROM local_index LEFT JOIN manga_tags ON manga_tags.manga_id = local_index.manga_id LEFT JOIN tags ON tags.tag_id = manga_tags.tag_id WHERE title IS NOT NULL GROUP BY title")
	suspend fun findTags(): List<String>

	@Query("SELECT title FROM local_index LEFT JOIN manga_tags ON manga_tags.manga_id = local_index.manga_id LEFT JOIN tags ON tags.tag_id = manga_tags.tag_id WHERE (SELECT nsfw FROM manga WHERE manga.manga_id = local_index.manga_id) = :isNsfw AND title IS NOT NULL GROUP BY title")
	suspend fun findTags(isNsfw: Boolean): List<String>

	@Upsert
	suspend fun upsert(entity: LocalMangaIndexEntity)

	@Query("DELETE FROM local_index WHERE manga_id = :mangaId AND path = :path")
	suspend fun deleteIfPath(mangaId: Long, path: String)

	@Query("DELETE FROM local_index WHERE manga_id = :mangaId")
	suspend fun delete(mangaId: Long)

	@Query("DELETE FROM local_index")
	suspend fun clear()
}
