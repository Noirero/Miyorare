package org.koitharu.kotatsu.favourites.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

// Reuse the existence-only index without changing the database version. Positive matches from
// maintenance belong to a folder, not to either library or its separate ExHentai title scan.
internal const val VERIFIED_DOWNLOAD = -1

// Separate from both automatic CBZ discovery (0/1) and verified read grants (-1).
// Only Favourites may use these rows, never Reader, ownership or delete checks.
internal val FavouriteSpace.categoryPresence: Int
	get() = when (this) {
		FavouriteSpace.NORMAL -> -2
		FavouriteSpace.PRIVATE -> -3
	}

/** Existence only: no ownership, download completion, or physical delete authority. */
@Entity(
    tableName = "exhentai_presence",
    primaryKeys = ["space", "mangaId", "path"],
    indices = [Index(value = ["space", "root"]), Index(value = ["mangaId"])],
)
data class ExhentaiPresenceEntity(
    val space: Int,
    val mangaId: Long,
    val root: String,
    val path: String,
)

@Dao
interface ExhentaiPresenceDao {
	@Query("SELECT EXISTS(SELECT 1 FROM manga WHERE manga_id = :id AND source = :source AND title = :title)")
	suspend fun isCurrent(id: Long, source: String, title: String): Boolean

	@Query("DELETE FROM exhentai_presence WHERE space = :space AND mangaId = :id")
	suspend fun clearTitle(space: Int, id: Long)

	@Query("DELETE FROM exhentai_presence WHERE space IN (:spaces) AND instr(path, :prefix) = 1")
	suspend fun clearDeletedChildren(spaces: List<Int>, prefix: String)

    @Query("SELECT path FROM exhentai_presence WHERE space = :space AND root = :root AND mangaId = :mangaId")
    suspend fun findPaths(space: Int, root: String, mangaId: Long): List<String>

    @Query("SELECT * FROM exhentai_presence WHERE space = :space")
    suspend fun findForSpace(space: Int): List<ExhentaiPresenceEntity>

    @Query("DELETE FROM exhentai_presence WHERE space = :space")
    suspend fun deleteSpace(space: Int)

    @Query("DELETE FROM exhentai_presence WHERE path = :path")
    suspend fun deleteByPath(path: String)

    @Query("DELETE FROM exhentai_presence WHERE space = :space AND mangaId = :id AND path = :path")
    suspend fun deleteIfPath(space: Int, id: Long, path: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<ExhentaiPresenceEntity>)

    @Query("SELECT DISTINCT mangaId FROM exhentai_presence WHERE space = :space AND root = :root")
    suspend fun findIds(space: Int, root: String): List<Long>

    @Query("SELECT DISTINCT mangaId FROM exhentai_presence WHERE space = :space AND root = :root AND mangaId IN (:ids)")
    suspend fun findIds(space: Int, root: String, ids: Collection<Long>): List<Long>
}
