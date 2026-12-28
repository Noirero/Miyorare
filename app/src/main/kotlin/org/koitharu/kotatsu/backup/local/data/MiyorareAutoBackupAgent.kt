package org.koitharu.kotatsu.backup.local.data

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.database.sqlite.SQLiteDatabase
import android.os.ParcelFileDescriptor
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.core.prefs.AppSettings
import java.io.File
import java.io.IOException

/** Keeps Android's file-based backup rules and sanitizes the legacy settings restored by Android. */
open class MiyorareAutoBackupAgent : BackupAgent() {

	// The live DB and its sidecars are excluded by XML. Only publish a compacted, closed copy.
	override fun onFullBackup(data: FullBackupDataOutput) {
		val source = getDatabasePath("kotatsu-db")
		val staged = getDatabasePath(NORMAL_COPY)
		val scratch = File(noBackupFilesDir, NORMAL_COPY)
		try {
			if (staged.exists() && !staged.delete()) throw IOException("Cannot reset backup staging")
			if (source.isFile) {
				SQLiteDatabase.deleteDatabase(scratch)
				// Auto Backup runs with the application stopped. Replay any outstanding WAL on
				// the scratch copy, never open or modify the user's database in the backup agent.
				source.copyTo(scratch)
				for (suffix in listOf("-wal", "-journal")) {
					val sidecar = File(source.path + suffix)
					if (sidecar.isFile) sidecar.copyTo(File(scratch.path + suffix))
				}
				SQLiteDatabase.openDatabase(scratch.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
					db.rawQuery("PRAGMA journal_mode=DELETE", null).use {
						check(it.moveToFirst() && it.getString(0).equals("delete", ignoreCase = true))
					}
					normalBackupStatements(db.version).forEach { db.execSQL(it) }
					// Deleted rows can remain in free pages, even after a checkpoint.
					db.execSQL("VACUUM")
					db.rawQuery("PRAGMA quick_check", null).use {
						check(it.moveToFirst() && it.getString(0) == "ok")
					}
				}
				if (!scratch.renameTo(staged)) throw IOException("Cannot stage database backup")
			}
			super.onFullBackup(data)
		} finally {
			SQLiteDatabase.deleteDatabase(scratch)
			staged.delete()
		}
	}

	override fun onRestoreFile(data: ParcelFileDescriptor, size: Long, destination: File, type: Int, mode: Long, mtime: Long) {
		super.onRestoreFile(data, size, destination, type, mode, mtime)
		if (destination.canonicalFile == getDatabasePath(NORMAL_COPY).canonicalFile && destination.isFile) {
			val target = getDatabasePath("kotatsu-db")
			if (target.exists() || !destination.renameTo(target)) throw IOException("Cannot install database backup")
		}
	}

	override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit

	override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit

	override fun onRestoreFinished() {
		super.onRestoreFinished()
		val prefs = PreferenceManager.getDefaultSharedPreferences(this)
		val tokenKey = AppSettings.KEY_DISCORD_TOKEN
		// Old Android backups contain the token in this file. Clear the restored key before
		// normal startup can mistake it for a token from an in-place app upgrade.
		val oldName = AppSettings.KEY_DISCORD_ACTIVITY_NAME
		if (prefs.contains(tokenKey) || prefs.contains(oldName)) {
			check(prefs.edit().remove(tokenKey).remove(oldName).commit()) { "Could not sanitize restored Discord settings" }
		}
	}

	private companion object {
		const val NORMAL_COPY = "miyorare-normal-copy"
	}
}
