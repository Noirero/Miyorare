package org.koitharu.kotatsu.core.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class Migration63To64 : Migration(63, 64) {
	override fun migrate(db: SupportSQLiteDatabase) {
		db.execSQL("""
			CREATE TABLE IF NOT EXISTS chapter_ratings (
				manga_id INTEGER NOT NULL,
				space INTEGER NOT NULL,
				source TEXT NOT NULL,
				url TEXT NOT NULL,
				rating INTEGER,
				updated_at INTEGER NOT NULL,
				PRIMARY KEY(manga_id, space, source, url),
				FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON UPDATE NO ACTION ON DELETE CASCADE
			)
		""".trimIndent())
		db.execSQL("CREATE INDEX IF NOT EXISTS index_chapter_ratings_space_manga_id ON chapter_ratings(space, manga_id)")
		db.execSQL("""
			INSERT OR IGNORE INTO chapter_ratings(manga_id, space, source, url, rating, updated_at)
			SELECT manga_id, 0, source, url, rating, 0 FROM chapter_personal WHERE rating IS NOT NULL
		""".trimIndent())
		db.execSQL("DELETE FROM chapter_personal WHERE note IS NULL")
		db.execSQL("UPDATE chapter_personal SET rating = NULL WHERE rating IS NOT NULL")
		addColumnIfAbsent(db, "scrobblings", "score_account_id", "INTEGER")
		addColumnIfAbsent(db, "scrobblings", "score_updated_at", "INTEGER NOT NULL DEFAULT 0")
		addColumnIfAbsent(db, "library_group_tracking", "score_account_id", "INTEGER")
		addColumnIfAbsent(db, "library_group_tracking", "score_updated_at", "INTEGER NOT NULL DEFAULT 0")
	}

	private fun addColumnIfAbsent(db: SupportSQLiteDatabase, table: String, name: String, declaration: String) {
		val exists = db.query("PRAGMA table_info($table)").use { cursor ->
			val column = cursor.getColumnIndexOrThrow("name")
			var found = false
			while (cursor.moveToNext()) if (cursor.getString(column) == name) found = true
			found
		}
		if (!exists) db.execSQL("ALTER TABLE $table ADD COLUMN $name $declaration")
	}
}
