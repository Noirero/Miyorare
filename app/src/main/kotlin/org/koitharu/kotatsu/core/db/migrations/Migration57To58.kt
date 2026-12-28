package org.koitharu.kotatsu.core.db.migrations

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class Migration57To58 : Migration(57, 58) {
	override fun migrate(db: SupportSQLiteDatabase) {
		// Older-schema tests also exercise the migration chain on partially reconstructed fixtures.
		db.query("PRAGMA table_info(reader_journey_chapters)").use {
			while (it.moveToNext()) if (it.getString(1) == "prior_keys") return
		}
		db.execSQL("ALTER TABLE reader_journey_chapters ADD COLUMN prior_keys TEXT NOT NULL DEFAULT ''")
	}
}
