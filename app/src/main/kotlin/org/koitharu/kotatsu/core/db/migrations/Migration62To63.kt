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
		db.execSQL("""CREATE INDEX IF NOT EXISTS index_reading_notes_space_updated_at_manga_id
			ON reading_notes(space, updated_at, manga_id)""")
	}
}
