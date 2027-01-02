package org.koitharu.kotatsu.core.db.migrations

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.io.IOException
import java.nio.file.Files

class Migration59To60(private val context: Context) : Migration(59, 60) {
	override fun migrate(db: SupportSQLiteDatabase) {
		val live = context.getDatabasePath("kotatsu-db")
		if (db.path == live.absolutePath) {
			check(db.inTransaction())
			preserveDatabase(live, context.noBackupFilesDir, "pre-feed-", 59)
		}
		// A restored schema can already contain the new columns. Never reassign a scoped row.
		if (db.query("SELECT 1 FROM sqlite_master WHERE name='feed_counters'").use { it.moveToFirst() }) {
			check(db.query("SELECT 1 FROM track_logs WHERE event_id = '' OR space NOT IN (-1,0,1) LIMIT 1")
				.use { !it.moveToFirst() })
			return
		}
		val before = db.query("SELECT COUNT(*) FROM track_logs").use { check(it.moveToFirst()); it.getLong(0) }
		db.execSQL("ALTER TABLE track_logs ADD COLUMN space INTEGER NOT NULL DEFAULT -1")
		db.execSQL("ALTER TABLE track_logs ADD COLUMN event_id TEXT NOT NULL DEFAULT ''")
		db.execSQL("UPDATE track_logs SET event_id = 'legacy:' || id")
		db.execSQL("CREATE UNIQUE INDEX index_track_logs_event_id ON track_logs(event_id)")
		db.execSQL("ALTER TABLE tracks ADD COLUMN feed_space INTEGER NOT NULL DEFAULT -1")
		db.execSQL("""CREATE TABLE feed_counters (
			manga_id INTEGER NOT NULL, space INTEGER NOT NULL, count INTEGER NOT NULL,
			PRIMARY KEY(manga_id, space), FOREIGN KEY(manga_id) REFERENCES manga(manga_id) ON DELETE CASCADE)""")
		db.execSQL("CREATE TABLE feed_quarantine (`key` TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)")
		db.execSQL("CREATE TABLE feed_deletions (identity TEXT NOT NULL PRIMARY KEY)")
		db.execSQL("INSERT INTO feed_counters SELECT manga_id, -1, chapters_new FROM tracks")
		db.query("""SELECT 1 FROM tracks t LEFT JOIN feed_counters c ON c.manga_id=t.manga_id AND c.space=-1
			WHERE c.count IS NOT t.chapters_new UNION ALL SELECT 1 FROM track_logs
			WHERE space != -1 OR event_id != 'legacy:' || id LIMIT 1""").use { check(!it.moveToFirst()) }
		db.execSQL("UPDATE tracks SET chapters_new = 0")
		db.query("SELECT COUNT(*) FROM track_logs WHERE space = -1").use {
			check(it.moveToFirst() && it.getLong(0) == before)
		}
		db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
	}
}

/** SQLiteOpenHelper holds the upgrade writer lock. Recover journals only on the private copy. */
internal fun preserveDatabase(source: File, root: File, prefix: String, lastVersion: Int) {
	val dir = Files.createTempDirectory(root.toPath(), prefix).toFile()
	try {
		Os.chmod(dir.path, 448) // 0700, credential-protected noBackupFilesDir
		val copy = dir.resolve("database")
		for (suffix in listOf("", "-wal", "-journal")) {
			val part = File(source.path + suffix)
			if (suffix.isNotEmpty() && !part.exists()) continue
			val target = File(copy.path + suffix)
			target.outputStream().use { out ->
				Os.chmod(target.path, 384)
				part.inputStream().use { it.copyTo(out) }
				out.fd.sync()
			}
		}
		SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READWRITE) {
			throw IOException("Invalid recovery database")
		}.use { checked ->
			check(checked.version in 1..lastVersion)
			checked.rawQuery("PRAGMA integrity_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok") }
			checked.rawQuery("PRAGMA foreign_key_check", null).use { check(!it.moveToFirst()) }
		}
		check(dir.resolve("verified").createNewFile())
	} catch (failure: Exception) {
		dir.deleteRecursively()
		throw failure
	}
}
