package org.koitharu.kotatsu.backup.local.data

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.database.sqlite.SQLiteDatabase
import android.os.ParcelFileDescriptor
import androidx.preference.PreferenceManager
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.getDatabaseMigrations
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.scrobbling.discord.DiscordRestore
import java.io.File
import java.io.IOException

/** Publish one allowlisted database. A directory walk would also send unscoped preferences and files. */
open class MiyorareAutoBackupAgent : BackupAgent() {

	private var incoming: File? = null

	override fun onFullBackup(data: FullBackupDataOutput) {
		val source = getDatabasePath(LIVE)
		if (!source.isFile) return
		val staged = getDatabasePath(NORMAL_COPY)
		val scratch = File(noBackupFilesDir, NORMAL_COPY)
		try {
			prepareNormalCopy(source, scratch, staged)
			fullBackupFile(staged, data)
		} finally {
			SQLiteDatabase.deleteDatabase(scratch)
			SQLiteDatabase.deleteDatabase(staged)
		}
	}

	internal fun prepareNormalCopy(source: File, scratch: File, staged: File) {
		copyAndValidate(source, scratch)
		SQLiteDatabase.deleteDatabase(staged)
		check(!staged.exists())
		withDatabase(staged) { db ->
			db.execSQL("ATTACH DATABASE ? AS original", arrayOf(scratch.path))
			copyNormalRows(db)
			db.execSQL("DETACH DATABASE original")
			db.execSQL("VACUUM")
			validate(db)
		}
	}

	private fun withDatabase(file: File, block: (SupportSQLiteDatabase) -> Unit) {
		val room = Room.databaseBuilder(this, MangaDatabase::class.java, file.absolutePath)
			.addMigrations(*getDatabaseMigrations(this))
			.setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
			.build()
		try {
			block(room.openHelper.writableDatabase)
		} finally {
			room.close()
		}
	}

	private fun copyAndValidate(source: File, scratch: File) {
		SQLiteDatabase.deleteDatabase(scratch)
		for (suffix in PARTS) {
			val part = File(source.path + suffix)
			if (suffix.isEmpty() || part.isFile) part.copyTo(File(scratch.path + suffix))
		}
		// Reject an empty or corrupt file before SQLiteOpenHelper can recreate it as an empty database.
		SQLiteDatabase.openDatabase(scratch.path, null, SQLiteDatabase.OPEN_READWRITE) {
			throw IOException("Corrupt database backup")
		}.use { db ->
			check(db.version > 0)
			db.rawQuery("PRAGMA quick_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok") }
		}
		// Only open the disposable copy. Room migrates and checks schema identity.
		withDatabase(scratch, ::validate)
	}

	private fun validate(db: SupportSQLiteDatabase) {
		db.query("PRAGMA quick_check").use { check(it.moveToFirst() && it.getString(0) == "ok") }
		db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
	}

	override fun onRestoreFile(data: ParcelFileDescriptor, size: Long, destination: File, type: Int, mode: Long, mtime: Long) {
		// The framework's default implementation would discard the pre-upgrade name under today's XML.
		val name = destination.name
		if (type != TYPE_FILE || (name != NORMAL_COPY && PARTS.none { name == LIVE + it }) ||
			destination.canonicalFile != getDatabasePath(name).canonicalFile
		) {
			super.onRestoreFile(data, size, destination, type, mode, mtime)
			return
		}
		val dir = incoming ?: java.nio.file.Files.createTempDirectory(noBackupFilesDir.toPath(), "restore-")
			.toFile().also { incoming = it }
		val part = File(dir, name)
		check(size >= 0 && part.createNewFile())
		ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(data.fileDescriptor)).use { input ->
			part.outputStream().use { output ->
				var remaining = size
				val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
				while (remaining > 0) {
					val count = input.read(bytes, 0, minOf(remaining, bytes.size.toLong()).toInt())
					if (count <= 0) throw IOException("Incomplete database backup")
					output.write(bytes, 0, count)
					remaining -= count
				}
			}
		}
	}

	override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit

	override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit

	override fun onRestoreFinished() {
		DiscordRestore.sanitize(this)
		finishRestore()
	}

	internal open fun finishRestore() {
		super.onRestoreFinished()
		finishDatabaseRestore()
		val prefs = PreferenceManager.getDefaultSharedPreferences(this)
		check(!prefs.contains(AppSettings.KEY_DISCORD_RPC) && !prefs.contains(AppSettings.KEY_DISCORD_PROVIDER)) {
			"Discord consent reappeared during restore"
		}
	}

	internal fun finishDatabaseRestore() {
		val dir = incoming ?: return
		val target = getDatabasePath(LIVE)
		val legacy = File(dir, LIVE)
		val normal = File(dir, NORMAL_COPY)
		check(legacy.isFile xor normal.isFile)
		val scratch = File(dir, "checked")
		copyAndValidate(if (legacy.isFile) legacy else normal, scratch)
		target.parentFile?.mkdirs()
		if ((PARTS + "-shm").any { File(target.path + it).exists() } || !scratch.renameTo(target)) {
			throw IOException("Cannot install database backup")
		}
		incoming = null
		dir.deleteRecursively()
	}

	private companion object {
		const val LIVE = "kotatsu-db"
		val PARTS = listOf("", "-wal", "-journal")
		const val NORMAL_COPY = "miyorare-normal-copy"
	}
}

/** Mark legacy preferences before Android writes them, even if the restore never reaches its final callback. */
open class GuardedAutoBackupAgent : MiyorareAutoBackupAgent() {
	override fun onRestoreFile(data: ParcelFileDescriptor, size: Long, destination: File, type: Int, mode: Long, mtime: Long) {
		if (destination.parentFile?.name == "shared_prefs") {
			DiscordRestore.begin(DiscordRestore.pending(this))
		}
		super.onRestoreFile(data, size, destination, type, mode, mtime)
	}
}
