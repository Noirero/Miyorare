package org.koitharu.kotatsu.core.db.migrations

import android.content.Context
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.koitharu.kotatsu.stats.data.preparePendingStats

class Migration60To61(private val context: Context) : Migration(60, 61) {
	override fun migrate(db: SupportSQLiteDatabase) {
		if (db.query("PRAGMA table_info(history)").use { c ->
				while (c.moveToNext()) {
					if (c.getString(1) == "space" && c.getInt(5) == 2) return@use true
				}
				false
			}) {
			// A restored current schema may also have received the old v51 index.
			db.execSQL("DROP INDEX IF EXISTS index_history_space")
			return
		}

		// Earlier upgrades in this transaction already saved the original in Migration59To60.
		val live = context.getDatabasePath("kotatsu-db")
		if (db.path == live.absolutePath && db.version == 60) {
			check(db.inTransaction())
			preserveDatabase(live, context.noBackupFilesDir, "pre-history-", 60)
		}
		db.execSQL("""CREATE TABLE history_new (
			manga_id INTEGER NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
			chapter_id INTEGER NOT NULL, page INTEGER NOT NULL, scroll REAL NOT NULL,
			percent REAL NOT NULL, deleted_at INTEGER NOT NULL, chapters INTEGER NOT NULL,
			space INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(manga_id, space),
			FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
		// Keep each cursor exactly once, including tombstones and the Normal default from v51.
		db.execSQL("""INSERT INTO history_new SELECT manga_id, created_at, updated_at, chapter_id,
			page, scroll, percent, deleted_at, chapters, space FROM history""")

		// Sessions may predate both spaces. Move them before dropping their old CASCADE parent.
		db.execSQL("""CREATE TABLE stats_new (
			manga_id INTEGER NOT NULL, started_at INTEGER NOT NULL, duration INTEGER NOT NULL,
			pages INTEGER NOT NULL, chapters INTEGER NOT NULL, verified_normal INTEGER NOT NULL DEFAULT 0,
			PRIMARY KEY(manga_id, started_at),
			FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
		db.execSQL("""INSERT INTO stats_new SELECT manga_id, started_at, duration, pages, chapters,
			verified_normal FROM stats""")
		// SQLite validates triggers on ALTER TABLE. A prior restore may still refer to the old stats.
		db.execSQL("DROP TRIGGER IF EXISTS restore_normal_stats")
		for (table in listOf("stats", "history")) {
			db.query("SELECT (SELECT COUNT(*) FROM $table) = (SELECT COUNT(*) FROM ${table}_new)").use {
				check(it.moveToFirst() && it.getInt(0) == 1)
			}
			db.execSQL("DROP TABLE $table")
			db.execSQL("ALTER TABLE ${table}_new RENAME TO $table")
		}
		db.execSQL("""CREATE INDEX index_history_space_deleted_at_updated_at_manga_id
			ON history(space, deleted_at, updated_at, manga_id)""")
		if (db.query("SELECT 1 FROM sqlite_master WHERE name='pending_normal_stats'").use { it.moveToFirst() }) {
			db.preparePendingStats()
		}
		db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
	}
}
