package org.koitharu.kotatsu.backup.local.domain

import android.content.Context
import android.net.Uri
import androidx.annotation.CheckResult
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okio.ByteString.Companion.toByteString
import okio.buffer
import okio.sink
import okio.source
import org.jetbrains.annotations.Blocking
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Date
import javax.inject.Inject

class ExternalBackupStorage @Inject constructor(
	@ApplicationContext private val context: Context,
	private val settings: AppSettings,
) {

	private val receipts by lazy { context.getSharedPreferences("scheduled_backup_receipts", Context.MODE_PRIVATE) }

	private fun key(uri: Uri, name: String) = backupReceiptKey(uri.toString(), name)

	@Blocking
	internal fun isAvailable(uri: Uri): Boolean {
		val persisted = context.contentResolver.persistedUriPermissions.any {
			it.uri == uri && it.isReadPermission && it.isWritePermission
		}
		if (!persisted) return false
		val dir = DocumentFile.fromTreeUri(context, uri) ?: return false
		return dir.isDirectory && dir.canRead() && dir.canWrite()
	}

	suspend fun list(): List<BackupFile> = runInterruptible(Dispatchers.IO) {
		getRootOrThrow().listFiles().mapNotNull { df ->
			val name = df.name ?: return@mapNotNull null
			if (!df.isFile || !df.canRead()) return@mapNotNull null
			if (!name.startsWith(BackupUtils.filePrefix(context))) return@mapNotNull null
			val date = BackupUtils.parseBackupDateTime(name) ?: return@mapNotNull null
			BackupFile(uri = df.uri, name = name, dateTime = date)
		}.sortedDescending()
	}

	suspend fun listOrNull(): List<BackupFile>? = runCatchingCancellable {
		list()
	}.onFailure { e ->
		e.printStackTraceDebug()
	}.getOrNull()

	suspend fun put(file: File): Uri = runInterruptible(Dispatchers.IO) {
		val tree = checkNotNull(settings.periodicalBackupDirectory)
		check(settings.isPeriodicalBackupEnabled && isAvailable(tree)) {
			context.getString(R.string.backup_folder_paused)
		}
		val out = checkNotNull(
			DocumentFile.fromTreeUri(context, tree)?.createFile(BackupUtils.MIME_TYPE, file.name),
		) { "Cannot create target backup file" }
		val fingerprint = try {
			val digest = MessageDigest.getInstance("SHA-256")
			checkNotNull(context.contentResolver.openOutputStream(out.uri, "wt")).sink().buffer().use { sink ->
				DigestInputStream(file.inputStream(), digest).source().buffer().use { src ->
					sink.writeAll(src)
				}
			}
			digest.digest().toByteString().hex()
		} catch (e: Throwable) {
			runCatching { out.delete() }.onFailure(e::addSuppressed)
			throw e
		}
		// Only the scheduled writer issues receipts. Never infer ownership from a file name.
		runCatchingCancellable {
			val name = out.name ?: return@runCatchingCancellable
			receipts.edit().putString(key(out.uri, name), "${System.currentTimeMillis()}:$fingerprint").commit()
		}.onFailure { it.printStackTraceDebug() }
		out.uri
	}

	@CheckResult
	private suspend fun delete(uri: Uri): Boolean = runInterruptible(Dispatchers.IO) {
		val df = DocumentFile.fromSingleUri(context, uri) ?: return@runInterruptible false
		val name = df.name ?: return@runInterruptible false
		val id = key(uri, name)
		val expected = receipts.getString(id, null)?.substringAfter(':') ?: return@runInterruptible false
		// A provider can reuse a path after the original document has been replaced.
		val input = context.contentResolver.openInputStream(uri) ?: return@runInterruptible false
		if (!input.use { matchesBackupReceipt(it, expected) } || df.name != name) return@runInterruptible false
		if (!df.delete()) return@runInterruptible false
		receipts.edit().remove(id).commit()
		true
	}

	suspend fun getLastBackupDate(): Date? = runInterruptible(Dispatchers.IO) {
		getRootOrThrow().listFiles().mapNotNull { file ->
			val name = file.name ?: return@mapNotNull null
			if (!file.isFile) return@mapNotNull null
			backupReceiptTime(receipts.getString(key(file.uri, name), null))
		}.maxOrNull()?.let(::Date)
	}

	suspend fun trim(maxCount: Int, saved: Uri): BackupRetention = trimBackups(
		maxCount, saved, {
			runCatchingCancellable {
				runInterruptible(Dispatchers.IO) {
					val owned = getRootOrThrow().listFiles().mapNotNull { file ->
						val name = file.name ?: return@mapNotNull null
						if (!file.isFile) return@mapNotNull null
						val receipt = receipts.getString(key(file.uri, name), null) ?: return@mapNotNull null
						val time = receipt.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
						file.uri to time
					}
					owned.sortedByDescending { it.second }.map { it.first }.distinct()
				}
			}.onFailure { it.printStackTraceDebug() }.getOrNull()
		}, ::delete,
	)

	@Blocking
	private fun getRootOrThrow(): DocumentFile {
		val uri = checkNotNull(settings.periodicalBackupDirectory) {
			"Backup directory is not specified"
		}
		val root = DocumentFile.fromTreeUri(context, uri)
		return checkNotNull(root) { "Cannot obtain DocumentFile from $uri" }
	}
}
