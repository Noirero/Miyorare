package org.koitharu.kotatsu.backup.local.data

import androidx.sqlite.db.SupportSQLiteDatabase
import org.koitharu.kotatsu.core.db.dao.NORMAL_CACHE_EXPORT_OWNER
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
	copy("manga", "manga_id IN ($normal UNION SELECT manga_id FROM original.history WHERE $history)")
	db.execSQL("UPDATE main.manga SET preserved_to_manga_id = NULL, simple_migration_preserved = 0")
	val known = "manga_id IN (SELECT manga_id FROM main.manga)"
	copy("favourites", "$known AND category_id IN (SELECT category_id FROM main.favourite_categories)")
	copy("history", history)
	// Qualify every lookup in the shared Room predicate: main has already lost Private rows.
	val sourceOwner = NORMAL_CACHE_EXPORT_OWNER.replace("FROM ", "FROM original.")
	copy("chapters", "$known AND $sourceOwner")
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
	copy("reader_journey_chapters", "space = 0 AND $sourceOwner")
	copy("reader_journey_achievements", "verified_normal = 1")
	normalBackupStatements(db.version).forEach { db.execSQL(it) }
}
