package org.koitharu.kotatsu.core.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class Migration58To59 : Migration(58, 59) {
	override fun migrate(db: SupportSQLiteDatabase) {
		db.execSQL(
			"""CREATE TABLE IF NOT EXISTS private_chapter_cache (
				manga_id INTEGER NOT NULL PRIMARY KEY,
				FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE
			)""",
		)
		// Preserve known Private history (including tombstones). An unowned v58 cache has
		// no recoverable origin. Neither an extension name nor a deleted favourite proves one.
		db.execSQL(
			"""INSERT OR IGNORE INTO private_chapter_cache(manga_id)
				SELECT h.manga_id FROM history h WHERE h.space = 1
				AND EXISTS(SELECT 1 FROM chapters c WHERE c.manga_id = h.manga_id)""",
		)
	}
}
