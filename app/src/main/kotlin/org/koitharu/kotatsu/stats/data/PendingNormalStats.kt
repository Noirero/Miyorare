package org.koitharu.kotatsu.stats.data

import androidx.sqlite.db.SupportSQLiteDatabase

/** Restore staging: only a real Normal visit may activate pending Normal sessions. */
internal fun SupportSQLiteDatabase.preparePendingStats() {
	execSQL(
		"""CREATE TABLE IF NOT EXISTS pending_normal_stats (
			manga_id INTEGER NOT NULL REFERENCES manga(manga_id) ON DELETE CASCADE,
			started_at INTEGER NOT NULL, duration INTEGER NOT NULL, pages INTEGER NOT NULL,
			chapters INTEGER NOT NULL, PRIMARY KEY(manga_id, started_at))""",
	)
	// Every writer (including sync) establishes the parent in the same transaction.
	execSQL(
		"""CREATE TRIGGER IF NOT EXISTS restore_normal_stats AFTER INSERT ON history WHEN NEW.space = 0 BEGIN
			INSERT OR IGNORE INTO stats(manga_id, started_at, duration, pages, chapters, verified_normal)
				SELECT manga_id, started_at, duration, pages, chapters, 1 FROM pending_normal_stats
				WHERE manga_id = NEW.manga_id;
			DELETE FROM pending_normal_stats WHERE manga_id = NEW.manga_id;
		END""",
	)
}

internal fun SupportSQLiteDatabase.clearPendingStats() {
	if (query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='pending_normal_stats'").use { it.moveToFirst() }) {
		execSQL("DELETE FROM pending_normal_stats")
	}
}
