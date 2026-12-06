package org.koitharu.kotatsu.core.db.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.core.db.entity.MangaTagsEntity
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.core.db.entity.TagEntity
import org.koitharu.kotatsu.details.data.ReleasePredictionManga
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation

data class LibrarySourceUsage(
	val source: String,
	val sourceTitle: String?,
	val mangaCount: Int,
)

/** Source-only projection for index-backed, space-aware downloaded classification. */
data class MangaIdSource(
	val mangaId: Long,
	val source: String,
)

data class ExhentaiPresenceCandidate(
	val mangaId: Long,
	val source: String,
	val title: String,
)

data class MangaMigrationRef(
	val id: Long,
	val sourceName: String,
)

// Global Search suggestions are a separate visibility boundary from source-specific
// search, exports and recommendations. Keep the owner attached until policy filtering.
data class GlobalSuggestionText(val ownerId: Long, val ownerSource: String, val value: String)
data class GlobalSuggestionTag(val ownerId: Long, val ownerSource: String, @Embedded val tag: TagEntity)

private const val GLOBAL_SUGGESTION_NORMAL_FAVOURITE =
	"EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)"
private const val GLOBAL_SUGGESTION_PRIVATE_FAVOURITE =
	"EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)"
// A soft-deleted Private record is still recoverable and is not a grant of Normal visibility.
private const val GLOBAL_SUGGESTION_PRIVATE_PROVENANCE =
	"EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id)"
private const val GLOBAL_SUGGESTION_PRIVATE_HISTORY =
	"EXISTS(SELECT 1 FROM history h WHERE h.manga_id = manga.manga_id AND h.space = 1)"
private const val GLOBAL_SUGGESTION_NORMAL_HISTORY =
	"EXISTS(SELECT 1 FROM history h WHERE h.manga_id = manga.manga_id AND h.space = 0 AND h.deleted_at = 0)"
private const val GLOBAL_SUGGESTION_LOCAL_CANDIDATE = "manga.source = 'LOCAL'"
// Cached remote metadata with no positive ownership is not a public grant.
// LOCAL remains only a candidate until the repository checks the actual physical file.
// The explicit isolation-disabled exception admits recorded Private ownership, not unowned cache.
private const val GLOBAL_SUGGESTION_VISIBLE =
	"(" + GLOBAL_SUGGESTION_NORMAL_FAVOURITE +
		" OR (" + PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL +
		" AND (" + GLOBAL_SUGGESTION_PRIVATE_PROVENANCE + " OR " + GLOBAL_SUGGESTION_PRIVATE_HISTORY +
		" OR " + GLOBAL_SUGGESTION_NORMAL_HISTORY + " OR " + GLOBAL_SUGGESTION_LOCAL_CANDIDATE + "))" +
		" OR (NOT " + GLOBAL_SUGGESTION_PRIVATE_PROVENANCE +
		" AND NOT " + GLOBAL_SUGGESTION_PRIVATE_HISTORY +
		" AND (" + GLOBAL_SUGGESTION_NORMAL_HISTORY + " OR " + GLOBAL_SUGGESTION_LOCAL_CANDIDATE + ")))"
private const val GLOBAL_SUGGESTION_LIBRARY =
	"(" + GLOBAL_SUGGESTION_NORMAL_FAVOURITE +
		" OR EXISTS(SELECT 1 FROM history h WHERE h.manga_id = manga.manga_id AND h.deleted_at = 0)" +
		" OR (" + PrivateFavouritesIsolation.DISABLED_MARKER_EXISTS_SQL +
		" AND " + GLOBAL_SUGGESTION_PRIVATE_FAVOURITE + "))"
private const val GLOBAL_SUGGESTION_RATING =
	"(:hideNsfw = 0 OR (manga.nsfw = 0 AND (manga.content_rating IS NULL OR manga.content_rating != 'ADULT')))"

@Dao
abstract class MangaDao {

	@Transaction
	@Query("SELECT manga.* FROM manga WHERE (manga.title LIKE :query OR manga.alt_title LIKE :query) AND " +
		GLOBAL_SUGGESTION_LIBRARY + " AND " + GLOBAL_SUGGESTION_VISIBLE + " AND " + GLOBAL_SUGGESTION_RATING +
		" ORDER BY CASE WHEN manga.title = :exact COLLATE NOCASE THEN 0 " +
		"WHEN manga.title LIKE :prefix THEN 1 ELSE 2 END, " +
		"ABS(LENGTH(manga.title) - LENGTH(:exact)), manga.manga_id LIMIT :limit")
	abstract suspend fun findGlobalSuggestionTitles(
		query: String, exact: String, prefix: String, hideNsfw: Boolean, limit: Int,
	): List<MangaWithTags>

	@Transaction
	@Query("SELECT manga.* FROM suggestions JOIN manga ON manga.manga_id = suggestions.manga_id WHERE " +
		GLOBAL_SUGGESTION_VISIBLE + " AND " + GLOBAL_SUGGESTION_RATING + " ORDER BY relevance DESC LIMIT :limit")
	abstract suspend fun findGlobalSuggestionTop(hideNsfw: Boolean, limit: Int): List<MangaWithTags>

	@Query("SELECT manga.manga_id AS ownerId, manga.source AS ownerSource, manga.title AS value " +
		"FROM suggestions JOIN manga ON manga.manga_id = suggestions.manga_id WHERE manga.title LIKE :query AND " +
		GLOBAL_SUGGESTION_VISIBLE + " AND " + GLOBAL_SUGGESTION_RATING)
	abstract suspend fun findGlobalSuggestionHints(query: String, hideNsfw: Boolean): List<GlobalSuggestionText>

	@Query("SELECT manga.manga_id AS ownerId, manga.source AS ownerSource, manga.author AS value " +
		"FROM manga WHERE manga.author LIKE :query AND " +
		GLOBAL_SUGGESTION_VISIBLE + " AND " + GLOBAL_SUGGESTION_RATING)
	abstract suspend fun findGlobalSuggestionAuthors(query: String, hideNsfw: Boolean): List<GlobalSuggestionText>

	@Query("SELECT manga.manga_id AS ownerId, manga.source AS ownerSource, tags.* " +
		"FROM manga JOIN manga_tags ON manga_tags.manga_id = manga.manga_id " +
		"JOIN tags ON tags.tag_id = manga_tags.tag_id WHERE tags.title LIKE :query AND " +
		GLOBAL_SUGGESTION_LIBRARY + " AND " + GLOBAL_SUGGESTION_VISIBLE + " AND " + GLOBAL_SUGGESTION_RATING)
	abstract suspend fun findGlobalSuggestionTags(query: String, hideNsfw: Boolean): List<GlobalSuggestionTag>


	@Transaction
	@Query("SELECT * FROM manga WHERE manga_id = :id")
	abstract suspend fun find(id: Long): MangaWithTags?

	@Transaction
	@Query("SELECT * FROM manga WHERE manga_id IN (:ids)")
	abstract suspend fun findByIds(ids: Collection<Long>): List<MangaWithTags>

	/** No tag materialization or filesystem work for downloaded-card batches. */
	@Query("SELECT manga_id AS mangaId, source FROM manga WHERE manga_id IN (:ids)")
	abstract suspend fun findSourceNamesByIds(ids: Collection<Long>): List<MangaIdSource>

	/** Lightweight title projection, for manual ExHentai file presence only. */
	@Query("SELECT manga_id AS mangaId, source, title FROM manga WHERE source IN (:sources)")
	abstract suspend fun findExhentaiPresenceCandidates(sources: Collection<String>): List<ExhentaiPresenceCandidate>

	/** Keyset batches for the prediction sheet; no tags, descriptions or full library snapshot. */
	@Query(
		"""
		SELECT manga_id AS id, title, url, public_url AS publicUrl,
			cover_url AS coverUrl, large_cover_url AS largeCoverUrl, source, source_title AS sourceTitle, state
		FROM manga
		WHERE manga_id >= COALESCE(:afterId, -9223372036854775808)
			AND (:afterId IS NULL OR manga_id > :afterId)
			AND source != 'LOCAL'
			AND (state IS NULL OR state = 'ONGOING')
			AND EXISTS(SELECT 1 FROM chapters WHERE chapters.manga_id = manga.manga_id)
			AND ((:privateSpace = 0 AND EXISTS(
				SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0
			)) OR (:privateSpace = 1 AND EXISTS(
				SELECT 1 FROM private_favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0
			)))
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findReleasePredictionCandidates(
		privateSpace: Boolean,
		afterId: Long?,
		limit: Int,
	): List<ReleasePredictionManga>

	@Query("SELECT EXISTS(SELECT * FROM manga WHERE manga_id = :id)")
	abstract suspend operator fun contains(id: Long): Boolean

	@Transaction
	@Query("SELECT * FROM manga WHERE public_url = :publicUrl")
	abstract suspend fun findByPublicUrl(publicUrl: String): MangaWithTags?

	@Query("SELECT source_title FROM manga WHERE manga_id = :id")
	abstract suspend fun findSourceTitle(id: Long): String?

	@Query("SELECT details_updated_at FROM manga WHERE manga_id = :id")
	abstract suspend fun getDetailsUpdatedAt(id: Long): Long?

	@Query("SELECT chapters_initialized FROM manga WHERE manga_id = :id")
	abstract suspend fun isChaptersInitialized(id: Long): Boolean?

	/** Global/export view: Private-only rows join it when Private isolation is explicitly disabled. */
	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE source = :source
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		""",
	)
	abstract suspend fun findAllBySource(source: String): List<MangaWithTags>

	/**
	 * Global keyset scan used by backup. Unlike the legacy source-by-source OFFSET walk, this visits
	 * each persisted manga at most once and follows the primary key, so 20k-50k libraries do not pay
	 * an ever-growing OFFSET cost for every source.
	 */
	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE (EXISTS(SELECT 1 FROM chapters WHERE chapters.manga_id = manga.manga_id)
				OR EXISTS(SELECT 1 FROM chapter_personal WHERE chapter_personal.manga_id = manga.manga_id))
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstForBackup(limit: Int): List<MangaWithTags>

	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE manga_id > :afterMangaId
			AND (EXISTS(SELECT 1 FROM chapters WHERE chapters.manga_id = manga.manga_id)
				OR EXISTS(SELECT 1 FROM chapter_personal WHERE chapter_personal.manga_id = manga.manga_id))
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findAllForBackup(afterMangaId: Long, limit: Int): List<MangaWithTags>

	/**
	 * Keyset export view for Mihon-compatible backups. Only normal-library/history rows are candidates,
	 * matching the legacy exporter while avoiding a whole-library in-memory union.
	 */
	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE manga_id IN (
			SELECT manga_id FROM favourites WHERE deleted_at = 0
			UNION SELECT manga_id FROM history WHERE deleted_at = 0
		)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findFirstForMihonExport(limit: Int): List<MangaWithTags>

	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE manga_id > :afterMangaId
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
			)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		ORDER BY manga_id
		LIMIT :limit
		""",
	)
	abstract suspend fun findAllForMihonExport(afterMangaId: Long, limit: Int): List<MangaWithTags>


	/** Internal maintenance view. Private local entries still need broken-file cleanup. */
	@Transaction
	@Query("SELECT * FROM manga WHERE source = :source")
	abstract suspend fun findAllBySourceIncludingPrivate(source: String): List<MangaWithTags>

	@Query(
		"""
		SELECT manga_id AS id, source AS sourceName FROM manga
		WHERE source NOT LIKE 'MIHON\_%' ESCAPE '\'
			AND source NOT LIKE 'LN\_%' ESCAPE '\'
			AND source NOT IN ('LOCAL', 'UNKNOWN')
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM private_favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
				UNION SELECT manga_id FROM bookmarks
				UNION SELECT manga_id FROM tracks
				UNION SELECT manga_id FROM track_logs
				UNION SELECT manga_id FROM local_index
				UNION SELECT manga_id FROM favourite_download_index
				UNION SELECT manga_id FROM scrobblings
			)
		ORDER BY manga_id
		""",
	)
	abstract suspend fun findLegacyMangaWithUserData(): List<MangaMigrationRef>

	@Query(
		"""
		SELECT manga_id AS id, source AS sourceName FROM manga
		WHERE source LIKE 'MIHON\_%' ESCAPE '\'
			AND (url LIKE 'http://%' OR url LIKE 'https://%')
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM private_favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
				UNION SELECT manga_id FROM bookmarks
				UNION SELECT manga_id FROM tracks
				UNION SELECT manga_id FROM track_logs
				UNION SELECT manga_id FROM local_index
				UNION SELECT manga_id FROM favourite_download_index
				UNION SELECT manga_id FROM scrobblings
			)
		ORDER BY manga_id
		""",
	)
	abstract suspend fun findMigratedMangaWithAbsoluteUrl(): List<MangaMigrationRef>

	@Query(
		"""
		SELECT DISTINCT source FROM manga
		WHERE (source LIKE 'MIHON\_%' ESCAPE '\' OR source LIKE 'LN\_%' ESCAPE '\')
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
			)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		""",
	)
	abstract suspend fun findExternalSourcesInLibrary(): List<String>

	@Query(
		"""
		SELECT source, MAX(source_title) AS sourceTitle, COUNT(*) AS mangaCount
		FROM manga
		WHERE source NOT IN ('LOCAL', 'UNKNOWN')
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
			)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		GROUP BY source
		ORDER BY sourceTitle COLLATE NOCASE, source COLLATE NOCASE
		""",
	)
	abstract fun observeLibrarySourceUsage(): Flow<List<LibrarySourceUsage>>

	@Query(
		"""
		SELECT manga_id FROM manga
		WHERE source IN (:sources)
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
			)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		""",
	)
	abstract suspend fun findLibraryMangaIdsBySources(sources: Collection<String>): List<Long>

	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE source IN (:sources)
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
			)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		ORDER BY title COLLATE NOCASE
		""",
	)
	abstract suspend fun findLibraryMangaBySources(sources: Collection<String>): List<MangaWithTags>
	@Query(
		"""
		SELECT EXISTS(SELECT 1 FROM manga
		WHERE manga_id = :mangaId AND source NOT IN ('LOCAL', 'UNKNOWN')
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
			)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		)
		""",
	)
	abstract suspend fun isMigrationEntryVisible(mangaId: Long): Boolean

    /**
     * Normal migration eligibility is active Normal Disukai ownership, not reading history.
     * Source parser installation is irrelevant; Private-only stays out of the Normal flow.
     */
    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM manga m
            JOIN favourites f ON f.manga_id = m.manga_id AND f.deleted_at = 0
            WHERE m.manga_id = :mangaId AND m.source NOT IN ('LOCAL', 'UNKNOWN')
        )
    """)
    abstract suspend fun isNormalMigrationFavourite(mangaId: Long): Boolean

    @Transaction
    @Query("""
        SELECT * FROM manga
        WHERE source IN (:sources) AND source NOT IN ('LOCAL', 'UNKNOWN')
            AND EXISTS(SELECT 1 FROM favourites f
                WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
        ORDER BY title COLLATE NOCASE
    """)
    abstract fun observeNormalMigrationFavouritesBySources(sources: Collection<String>): Flow<List<MangaWithTags>>

    @Query("""
        SELECT source, MAX(source_title) AS sourceTitle, COUNT(*) AS mangaCount
        FROM manga
        WHERE source NOT IN ('LOCAL', 'UNKNOWN')
            AND EXISTS(SELECT 1 FROM favourites f
                WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
        GROUP BY source
        ORDER BY sourceTitle COLLATE NOCASE, source COLLATE NOCASE
    """)
    abstract fun observeNormalMigrationSourceUsage(): Flow<List<LibrarySourceUsage>>


	/** Internal ownership evidence for prepared/obsolete lossless download aliases, including Private. */
	@Query("""
		SELECT manga_id FROM (
			SELECT manga_id FROM favourites WHERE deleted_at = 0
			UNION SELECT manga_id FROM private_favourites WHERE deleted_at = 0
			UNION SELECT manga_id FROM history WHERE deleted_at = 0
			UNION SELECT manga_id FROM favourite_download_index
		) WHERE manga_id IN (:ids)
	""")
	abstract suspend fun findMigrationOwnedIds(ids: Collection<Long>): List<Long>

	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE source IN (:sources)
			AND manga_id IN (
				SELECT manga_id FROM favourites WHERE deleted_at = 0
				UNION SELECT manga_id FROM history WHERE deleted_at = 0
			)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		ORDER BY title COLLATE NOCASE
		""",
	)
	abstract fun observeLibraryMangaBySources(sources: Collection<String>): Flow<List<MangaWithTags>>

	/** Private-only rows contribute to global author suggestions only when isolation is disabled. */
	@Query(
		"""
		SELECT author FROM manga
		WHERE author LIKE :query
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		GROUP BY author ORDER BY COUNT(author) DESC LIMIT :limit
		""",
	)
	abstract suspend fun findAuthors(query: String, limit: Int): List<String>

	@Query(
		"""
		SELECT author FROM manga
		WHERE manga.source = :source AND author IS NOT NULL AND author != ''
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		GROUP BY author ORDER BY COUNT(author) DESC LIMIT :limit
		""",
	)
	abstract suspend fun findAuthorsBySource(source: String, limit: Int): List<String>

	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE (title LIKE :query OR alt_title LIKE :query)
			AND manga_id IN (SELECT manga_id FROM favourites UNION SELECT manga_id FROM history)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		LIMIT :limit
		""",
	)
	abstract suspend fun searchByTitle(query: String, limit: Int): List<MangaWithTags>

	@Transaction
	@Query(
		"""
		SELECT * FROM manga
		WHERE (title LIKE :query OR alt_title LIKE :query) AND source = :source
			AND manga_id IN (SELECT manga_id FROM favourites UNION SELECT manga_id FROM history)
			AND (
				EXISTS(SELECT 1 FROM favourite_categories private_isolation_mode WHERE private_isolation_mode.category_id = -2147483000 AND private_isolation_mode.space = -1 AND private_isolation_mode.deleted_at = 0)
				OR NOT EXISTS(SELECT 1 FROM private_favourites pf WHERE pf.manga_id = manga.manga_id AND pf.deleted_at = 0)
				OR EXISTS(SELECT 1 FROM favourites f WHERE f.manga_id = manga.manga_id AND f.deleted_at = 0)
			)
		LIMIT :limit
		""",
	)
	abstract suspend fun searchByTitle(query: String, source: String, limit: Int): List<MangaWithTags>

	/** Explicit download maintenance only; includes Private and cached offline identities. */
	@Transaction
	@Query("SELECT * FROM manga WHERE source NOT IN ('LOCAL', 'UNKNOWN')")
	abstract suspend fun findDownloadMaintenanceCandidates(): List<MangaWithTags>


	@Upsert
	protected abstract suspend fun upsertRaw(manga: MangaEntity)

	@Update(onConflict = OnConflictStrategy.IGNORE)
	protected abstract suspend fun updateRaw(manga: MangaEntity): Int

	@Transaction
	open suspend fun update(manga: MangaEntity): Int =
		updateRaw(manga.preserveCacheState())

	@Insert(onConflict = OnConflictStrategy.IGNORE)
	abstract suspend fun insertTagRelation(tag: MangaTagsEntity): Long

	@Query("DELETE FROM manga_tags WHERE manga_id = :mangaId")
	abstract suspend fun clearTagRelation(mangaId: Long)

	@Transaction
	@Delete
	abstract suspend fun delete(subjects: Collection<MangaEntity>)

	@Query(
		"""
		DELETE FROM manga WHERE NOT EXISTS(SELECT * FROM history WHERE history.manga_id == manga.manga_id)
			AND NOT EXISTS(SELECT * FROM favourites WHERE favourites.manga_id == manga.manga_id)
			AND NOT EXISTS(SELECT * FROM private_favourites WHERE private_favourites.manga_id == manga.manga_id AND private_favourites.deleted_at = 0)
			AND NOT EXISTS(SELECT * FROM bookmarks WHERE bookmarks.manga_id == manga.manga_id)
			AND NOT EXISTS(SELECT * FROM chapter_personal WHERE chapter_personal.manga_id == manga.manga_id)
            AND NOT EXISTS(SELECT * FROM chapter_progress WHERE chapter_progress.manga_id == manga.manga_id)
			AND NOT EXISTS(SELECT * FROM suggestions WHERE suggestions.manga_id == manga.manga_id)
			AND NOT EXISTS(SELECT * FROM scrobblings WHERE scrobblings.manga_id == manga.manga_id)
			AND NOT EXISTS(SELECT * FROM local_index WHERE local_index.manga_id == manga.manga_id)
            AND manga.preserved_to_manga_id IS NULL
			AND manga.manga_id NOT IN (:idsToKeep)
		""",
	)
	abstract suspend fun cleanup(idsToKeep: Set<Long>)

    @Query("SELECT preserved_to_manga_id FROM manga WHERE manga_id = :id")
    abstract suspend fun preservedDestination(id: Long): Long?

    @Query("SELECT simple_migration_preserved FROM manga WHERE manga_id = :id")
    abstract suspend fun isSimpleMigrationPreserved(id: Long): Boolean

    @Query("UPDATE manga SET preserved_to_manga_id = :destinationId, simple_migration_preserved = :preserved WHERE manga_id = :sourceId")
    abstract suspend fun markPreservedSource(sourceId: Long, destinationId: Long, preserved: Boolean)

    @Transaction
    @Query("SELECT * FROM manga WHERE preserved_to_manga_id IS NOT NULL AND simple_migration_preserved = 1")
    abstract suspend fun findAllPreservedSources(): List<MangaWithTags>

	@Transaction
	open suspend fun upsert(manga: MangaEntity, tags: Iterable<TagEntity>? = null) {
		upsertRaw(manga.preserveCacheState())
		upsertTags(manga.id, tags)
	}

	/**
	 * Cache-state writes are restricted to MangaDataRepository, which owns source-details persistence.
	 * Ordinary library/history/bookmark writes must use [upsert] so they cannot erase chapter metadata.
	 */
	@Transaction
	open suspend fun upsertWithCacheState(manga: MangaEntity, tags: Iterable<TagEntity>? = null) {
		upsertRaw(manga.copy(
            preservedToMangaId = preservedDestination(manga.id) ?: manga.preservedToMangaId,
            simpleMigrationPreserved = isSimpleMigrationPreserved(manga.id) || manga.simpleMigrationPreserved,
        ))
		upsertTags(manga.id, tags)
	}

	private suspend fun MangaEntity.preserveCacheState(): MangaEntity {
		val previousUpdatedAt = getDetailsUpdatedAt(id) ?: return this
		return copy(
            preservedToMangaId = preservedDestination(id) ?: preservedToMangaId,
            simpleMigrationPreserved = isSimpleMigrationPreserved(id) || simpleMigrationPreserved,
			detailsUpdatedAt = previousUpdatedAt,
			chaptersInitialized = isChaptersInitialized(id) == true,
		)
	}

	private suspend fun upsertTags(mangaId: Long, tags: Iterable<TagEntity>?) {
		if (tags == null) return
		clearTagRelation(mangaId)
		tags.map {
			MangaTagsEntity(mangaId, it.id)
		}.forEach {
			insertTagRelation(it)
		}
	}
}
