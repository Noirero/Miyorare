package org.koitharu.kotatsu.core.db.migrations

import android.content.Context
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class Migration61To62(private val context: Context) : Migration(61, 62) {
	override fun migrate(db: SupportSQLiteDatabase) {
		// Restored databases may already have the current schema with an older user_version.
		if (db.query("PRAGMA table_info(bookmarks)").use { columns ->
				while (columns.moveToNext()) {
					if (columns.getString(1) == "space" && columns.getInt(5) == 3) return@use true
				}
				false
			}) return

		val live = context.getDatabasePath("kotatsu-db")
		if (db.path == live.absolutePath && db.version == 61) {
			check(db.inTransaction())
			preserveDatabase(live, context.noBackupFilesDir, "pre-bookmarks-", 61)
		}
		db.execSQL("""CREATE TABLE bookmarks_new (
			manga_id INTEGER NOT NULL, page_id INTEGER NOT NULL, chapter_id INTEGER NOT NULL,
			page INTEGER NOT NULL, scroll INTEGER NOT NULL, image TEXT NOT NULL,
			created_at INTEGER NOT NULL, percent REAL NOT NULL, note TEXT,
			origin TEXT NOT NULL DEFAULT 'READER', space INTEGER NOT NULL DEFAULT 0,
			updated_at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(manga_id, page_id, space),
			FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
		// No v61 field recorded the workspace. Membership can change after bookmarking.
		// Keep rowid as the tie-breaker for bookmarks at the same percentage.
		db.execSQL("""INSERT INTO bookmarks_new(rowid, manga_id, page_id, chapter_id, page, scroll,
			image, created_at, percent, note, origin, space, updated_at)
			SELECT rowid, manga_id, page_id, chapter_id, page, scroll,
			image, created_at, percent, note, origin, 0, 0 FROM bookmarks""")
		db.query("SELECT (SELECT COUNT(*) FROM bookmarks) = (SELECT COUNT(*) FROM bookmarks_new)").use {
			check(it.moveToFirst() && it.getInt(0) == 1)
		}
		db.execSQL("DROP TABLE bookmarks")
		db.execSQL("ALTER TABLE bookmarks_new RENAME TO bookmarks")
		db.execSQL("CREATE INDEX index_bookmarks_space_percent ON bookmarks(space, percent)")
		db.execSQL("CREATE INDEX index_bookmarks_manga_id_space_chapter_id ON bookmarks(manga_id, space, chapter_id)")
		db.execSQL("""CREATE TABLE bookmark_deletions (
			manga_id INTEGER NOT NULL, page_id INTEGER NOT NULL, space INTEGER NOT NULL,
			deleted_at INTEGER NOT NULL, PRIMARY KEY(manga_id, page_id, space))""")
		db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
	}
}
