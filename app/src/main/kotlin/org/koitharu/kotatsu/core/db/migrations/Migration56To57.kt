package org.koitharu.kotatsu.core.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Room runs the entire upgrade in one transaction. Membership today cannot prove an old read's origin. */
class Migration56To57 : Migration(56, 57) {
	override fun migrate(db: SupportSQLiteDatabase) {
		// Some upgrade fixtures reconstruct an older schema from a fresh database.
		if (db.query("PRAGMA table_info(reader_journey_chapters)").use { cursor ->
				val column = cursor.getColumnIndexOrThrow("name")
				generateSequence { if (cursor.moveToNext()) cursor.getString(column) else null }.any { it == "space" }
			}) return

		db.execSQL("ALTER TABLE reader_journey_chapters RENAME TO journey_v56")
		db.execSQL(
			"""CREATE TABLE reader_journey_chapters (
				manga_id INTEGER NOT NULL, chapter_id INTEGER NOT NULL, is_novel INTEGER NOT NULL,
				reading_units INTEGER NOT NULL, completion_count INTEGER NOT NULL, awarded_xp INTEGER NOT NULL,
				first_completed_at INTEGER NOT NULL, last_completed_at INTEGER NOT NULL, space INTEGER NOT NULL,
				PRIMARY KEY(manga_id, chapter_id, space))""",
		)
		db.execSQL(
			"""INSERT INTO reader_journey_chapters
				SELECT manga_id, chapter_id, is_novel, reading_units, completion_count, awarded_xp,
					first_completed_at, last_completed_at, 2 FROM journey_v56""",
		)
		db.execSQL("ALTER TABLE reader_journey_profile ADD COLUMN carried_xp INTEGER NOT NULL DEFAULT 0")
		db.execSQL("ALTER TABLE reader_journey_achievements ADD COLUMN verified_normal INTEGER NOT NULL DEFAULT 0")
		db.execSQL("ALTER TABLE stats ADD COLUMN verified_normal INTEGER NOT NULL DEFAULT 0")
		db.execSQL(
			"""INSERT OR IGNORE INTO reader_journey_profile
				(id, total_xp, completed_chapters, manga_chapters, novel_chapters, updated_at)
				SELECT 0, (SELECT SUM(awarded_xp) FROM journey_v56), 0, 0, 0, 0 WHERE EXISTS(SELECT 1 FROM journey_v56)""",
		)
		db.execSQL(
			"""UPDATE reader_journey_profile SET
				carried_xp = MAX(0, total_xp - (SELECT IFNULL(SUM(awarded_xp), 0) FROM journey_v56)),
				completed_chapters = 0, manga_chapters = 0, novel_chapters = 0, updated_at = 0
				WHERE id = 0""",
		)
		db.execSQL("DROP TABLE journey_v56")
	}
}
