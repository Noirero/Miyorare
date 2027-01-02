package org.koitharu.kotatsu.core.db.migrations

import android.content.Context
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class Migration62To63(private val context: Context) : Migration(62, 63) {
	override fun migrate(db: SupportSQLiteDatabase) {
		val live = context.getDatabasePath("kotatsu-db")
		if (db.path == live.absolutePath && db.version == 62 && db.query(
				"SELECT 1 FROM sqlite_master WHERE name = 'reading_notes'",
			).use { !it.moveToFirst() }
		) {
			check(db.inTransaction())
			preserveDatabase(live, context.noBackupFilesDir, "pre-notes-", 62)
		}
		db.execSQL("""CREATE TABLE IF NOT EXISTS reading_notes (
			manga_id INTEGER NOT NULL, source TEXT NOT NULL, url TEXT NOT NULL,
			space INTEGER NOT NULL, text TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
			PRIMARY KEY(manga_id, source, url, space))""")
		db.execSQL("""CREATE INDEX IF NOT EXISTS index_reading_notes_space_order
			ON reading_notes(space, updated_at DESC, manga_id, source, url)""")
		db.execSQL("""CREATE INDEX IF NOT EXISTS index_reading_notes_space_source_url
			ON reading_notes(space, source, url)""")
		db.execSQL("""INSERT OR IGNORE INTO reading_notes(manga_id, source, url, space, text, created_at, updated_at)
			SELECT manga_id, source, url, 0, note, 0, 0 FROM chapter_personal WHERE note IS NOT NULL""")
		if (db.path == live.absolutePath) {
			// Preferences predate the Room parent and can contain notes for titles without a cache row.
			val notes = context.getSharedPreferences("manga_notes", Context.MODE_PRIVATE).all
			for ((key, value) in notes) {
				val id = key.toLongOrNull() ?: continue
				val text = (value as? String)?.trim()?.takeIf(String::isNotEmpty) ?: continue
				db.execSQL("INSERT OR IGNORE INTO reading_notes VALUES (?, '', '', 0, ?, 0, 0)", arrayOf<Any>(id, text))
			}
		}
	}
}
