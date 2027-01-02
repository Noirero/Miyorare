package org.koitharu.kotatsu.backup.local.data

import androidx.sqlite.db.SupportSQLiteDatabase
import org.koitharu.kotatsu.core.db.dao.NORMAL_CHAPTER_EXPORT_OWNER
import org.koitharu.kotatsu.core.db.dao.NORMAL_JOURNEY_EXPORT_OWNER
import org.koitharu.kotatsu.core.db.dao.NORMAL_PERSONAL_OWNER
import org.koitharu.kotatsu.core.db.dao.NORMAL_RATING_EXPORT_OWNER
import org.koitharu.kotatsu.stats.data.preparePendingStats

/** Destination is an empty Room schema. Never transfer arbitrary tables, triggers or source pages. */
internal fun copyNormalRows(db: SupportSQLiteDatabase) {
	fun copy(table: String, predicate: String) {
		// Upgraded and newly-created databases need not have the same physical column order.
		val columns = db.query("PRAGMA main.table_info(`$table`)").use { cursor ->
			buildList {
				while (cursor.moveToNext()) add("`${cursor.getString(1)}`")
			}.joinToString()
		}
		db.execSQL("INSERT INTO main.$table ($columns) SELECT $columns FROM original.$table AS item WHERE $predicate")
	}
	copy("favourite_categories", "space = 0")
	copy("favourite_category_sets", "space = 0")
	copy("favourite_category_set_assignments", """category_id IN (SELECT category_id FROM main.favourite_categories)
		AND set_id IN (SELECT set_id FROM main.favourite_category_sets)""")
	val normal = """SELECT manga_id FROM original.favourites WHERE deleted_at = 0
		AND category_id IN (SELECT category_id FROM main.favourite_categories WHERE deleted_at = 0)"""
	val history = """space = 0 AND manga_id NOT IN (SELECT manga_id FROM original.private_favourites)"""
	// Evaluate ownership on the source before any Private rows are omitted from the staged copy.
	val chapterOwner = NORMAL_CHAPTER_EXPORT_OWNER.replace("FROM ", "FROM original.")
	val journeyOwner = NORMAL_JOURNEY_EXPORT_OWNER.replace("FROM ", "FROM original.")
	// A deleted Private membership can suppress the history copy without invalidating Normal chapters.
	val chapterParent = """EXISTS(SELECT 1 FROM original.chapters c WHERE c.manga_id = item.manga_id)
		AND $chapterOwner"""
	val bookmarkOwner = NORMAL_PERSONAL_OWNER.replace("FROM ", "FROM original.")
	val marks = "SELECT manga_id FROM original.bookmarks AS item WHERE space = 0 AND $bookmarkOwner"
	copy("manga", "manga_id IN ($normal UNION SELECT manga_id FROM original.history WHERE $history UNION $marks) OR ($chapterParent)")
	db.execSQL("UPDATE main.manga SET preserved_to_manga_id = NULL, simple_migration_preserved = 0")
	val known = "manga_id IN (SELECT manga_id FROM main.manga)"
	copy("favourites", "$known AND category_id IN (SELECT category_id FROM main.favourite_categories)")
	copy("history", history)
	copy("bookmarks", "$known AND space = 0 AND $bookmarkOwner")
	copy("bookmark_deletions", "space = 0 AND $bookmarkOwner")
	copy("reading_notes", "space = 0 AND $bookmarkOwner")
	copy("chapters", "$known AND $chapterOwner")
	db.execSQL("""
		INSERT INTO main.chapter_ratings
		SELECT r.* FROM original.chapter_ratings r JOIN original.manga item ON item.manga_id = r.manga_id
		WHERE r.space = 0 AND r.manga_id IN (SELECT manga_id FROM main.manga)
		AND ${NORMAL_RATING_EXPORT_OWNER.replace("FROM ", "FROM original.")}
	""".trimIndent())
	db.execSQL("""UPDATE main.manga SET chapters_initialized = 0
		WHERE chapters_initialized = 1
		AND NOT EXISTS(SELECT 1 FROM main.chapters c WHERE c.manga_id = manga.manga_id)
		AND EXISTS(SELECT 1 FROM original.chapters c WHERE c.manga_id = manga.manga_id)""")
	copy("chapter_progress", "$known AND space = 0")
	copy("tags", "tag_id IN (SELECT tag_id FROM original.manga_tags WHERE $known)")
	copy("manga_tags", known)
	copy("stats", "verified_normal = 1 AND manga_id IN (SELECT manga_id FROM main.history)")
	db.preparePendingStats()
	if (db.query("SELECT 1 FROM original.sqlite_master WHERE name='pending_normal_stats'").use { it.moveToFirst() }) {
		copy("pending_normal_stats", known)
	}
	db.execSQL(
		"""INSERT OR IGNORE INTO pending_normal_stats SELECT manga_id, started_at, duration, pages, chapters
			FROM original.stats WHERE verified_normal = 1 AND $known AND manga_id NOT IN (SELECT manga_id FROM main.history)""",
	)
	copy("reader_journey_chapters", "space = 0 AND $journeyOwner")
	copy("reader_journey_achievements", "verified_normal = 1")
	normalBackupStatements(db.version).forEach { db.execSQL(it) }
}
