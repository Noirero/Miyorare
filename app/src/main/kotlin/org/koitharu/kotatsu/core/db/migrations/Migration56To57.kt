package org.koitharu.kotatsu.core.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Earlier awards have no trustworthy space. Retain them for totals and local deduplication only. */
class Migration56To57 : Migration(56, 57) {
	override fun migrate(db: SupportSQLiteDatabase) {
		db.execSQL("ALTER TABLE reader_journey_chapters ADD COLUMN verified_normal INTEGER NOT NULL DEFAULT 0")
		db.execSQL(
			"""
			CREATE TABLE private_journey_chapters (
				manga_id INTEGER NOT NULL, chapter_id INTEGER NOT NULL, is_novel INTEGER NOT NULL,
				reading_units INTEGER NOT NULL, completion_count INTEGER NOT NULL, awarded_xp INTEGER NOT NULL,
				first_completed_at INTEGER NOT NULL, last_completed_at INTEGER NOT NULL,
				verified_normal INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(manga_id, chapter_id)
			)
			""".trimIndent(),
		)
	}
}
