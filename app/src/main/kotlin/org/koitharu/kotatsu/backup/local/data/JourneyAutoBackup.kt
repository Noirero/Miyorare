package org.koitharu.kotatsu.backup.local.data

import org.koitharu.kotatsu.core.db.DATABASE_VERSION

/** For the disposable Auto Backup database only. A backup can run before first launch after upgrade. */
internal fun normalBackupStatements(version: Int): List<String> = buildList {
	require(version in 1..DATABASE_VERSION)
	if (version < 47) return@buildList
	add("DELETE FROM reader_journey_profile")
	if (version < 57) {
		add("DELETE FROM reader_journey_chapters")
		if (version >= 48) add("DELETE FROM reader_journey_achievements")
		add("DELETE FROM stats")
		return@buildList
	}
	val isolated = """manga_id IN (SELECT manga_id FROM private_favourites WHERE deleted_at = 0
		EXCEPT SELECT manga_id FROM favourites WHERE deleted_at = 0)"""
	add("DELETE FROM reader_journey_chapters WHERE space != 0 OR $isolated")
	add("DELETE FROM stats WHERE verified_normal != 1 OR $isolated")
	add("DELETE FROM reader_journey_achievements WHERE verified_normal != 1")
	add(
		"""INSERT INTO reader_journey_profile
			(id, total_xp, completed_chapters, manga_chapters, novel_chapters, updated_at, carried_xp)
			SELECT 0, SUM(awarded_xp), COUNT(*), SUM(is_novel = 0), SUM(is_novel = 1),
				MAX(last_completed_at), 0 FROM reader_journey_chapters GROUP BY space""",
	)
}
