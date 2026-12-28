package org.koitharu.kotatsu.backup.local.data

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.content.Context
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

	private var incoming: RestoreQuarantine? = null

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
		val copies = DatabaseCopies(this)
		copies.copyAndValidate(source, scratch)
		copies.projectNormal(scratch, staged)
	}

	override fun onRestoreFile(data: ParcelFileDescriptor, size: Long, destination: File, type: Int, mode: Long, mtime: Long) {
		// The framework's default implementation would discard the pre-upgrade name under today's XML.
		val name = destination.name
		if (type != TYPE_FILE || !isRestorePart(name) ||
			destination.canonicalFile != getDatabasePath(name).canonicalFile
		) {
			super.onRestoreFile(data, size, destination, type, mode, mtime)
			return
		}
		val batch = incoming ?: RestoreQuarantine.start(this).also { incoming = it }
		batch.receive(name, data, size)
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
		val batch = incoming ?: return
		incoming = null
		batch.finish(this, getDatabasePath(LIVE))
	}
}

internal const val LIVE = "kotatsu-db"
internal const val NORMAL_COPY = "miyorare-normal-copy"
internal val PARTS = listOf("", "-wal", "-journal")

/** Only disposable files may be opened by SQLite, including during recovery. */
internal class DatabaseCopies(private val context: Context) {
	fun projectNormal(scratch: File, staged: File, verify: (SupportSQLiteDatabase) -> Unit = {}) {
		SQLiteDatabase.deleteDatabase(staged)
		check(!staged.exists())
		withDatabase(staged) { db ->
			db.execSQL("ATTACH DATABASE ? AS original", arrayOf(scratch.path))
			copyNormalRows(db)
			verify(db)
			db.execSQL("DETACH DATABASE original")
			db.execSQL("VACUUM")
			validate(db)
		}
	}

	private fun withDatabase(file: File, block: (SupportSQLiteDatabase) -> Unit) {
		val room = openCopy(file)
		try {
			block(room.openHelper.writableDatabase)
		} finally {
			room.close()
		}
	}

	fun openCopy(file: File) = Room.databaseBuilder(context, MangaDatabase::class.java, file.absolutePath)
		.addMigrations(*getDatabaseMigrations(context))
		.setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
		.build()

	fun copyAndValidate(source: File, scratch: File): Int {
		SQLiteDatabase.deleteDatabase(scratch)
		for (suffix in PARTS) {
			val part = File(source.path + suffix)
			if (suffix.isEmpty() || part.isFile) part.copyTo(File(scratch.path + suffix))
		}
		// Reject an empty or corrupt file before SQLiteOpenHelper can recreate it as an empty database.
		val version = SQLiteDatabase.openDatabase(scratch.path, null, SQLiteDatabase.OPEN_READWRITE) {
			throw IOException("Corrupt database backup")
		}.use { db ->
			check(db.version > 0)
			db.rawQuery("PRAGMA quick_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok") }
			db.version
		}
		// Only open the disposable copy. Room migrates and checks schema identity.
		withDatabase(scratch, ::validate)
		return version
	}

	private fun validate(db: SupportSQLiteDatabase) {
		db.query("PRAGMA quick_check").use { check(it.moveToFirst() && it.getString(0) == "ok") }
		db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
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
