package org.koitharu.kotatsu.backup.local.ui.backup

import org.koitharu.kotatsu.backup.local.data.PrivateNoteExportExpired
import org.koitharu.kotatsu.backup.local.data.requirePrivateNoteExport
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.ensureActive

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.annotation.CheckResult
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.BackupOperationTracker
import org.koitharu.kotatsu.backup.local.data.LocalBackupRepository
import org.koitharu.kotatsu.backup.local.ui.BaseBackupRestoreService
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.util.CompositeResult
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.powerManager
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.core.util.ext.withPartialWakeLock
import org.koitharu.kotatsu.core.util.progress.Progress
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import java.io.BufferedOutputStream
import java.io.FileNotFoundException
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import androidx.appcompat.R as appcompatR

@AndroidEntryPoint
@SuppressLint("InlinedApi")
class BackupService : BaseBackupRestoreService() {

	override val notificationTag = TAG
	override val isRestoreService = false

	@Inject
	lateinit var repository: LocalBackupRepository
	@Inject lateinit var session: PrivateFavouritesSession

	override suspend fun IntentJobContext.runOperation(intent: Intent, operationId: Long) {
		setForeground(
			FOREGROUND_NOTIFICATION_ID,
			buildNotification(Progress.INDETERMINATE),
			ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
		)
		val destination = intent.getStringExtra(AppRouter.KEY_DATA)?.toUriOrNull()
			?: throw FileNotFoundException()
		val request = intent.getStringExtra(EXTRA_NOTE_GRANT)
		val noteAccess = request?.let(noteGrants::remove)
		applicationContext.powerManager.withPartialWakeLock(TAG) {
			val progress = MutableStateFlow(Progress.INDETERMINATE)
			val canNotify = applicationContext.checkNotificationPermission(CHANNEL_ID)
			val progressUpdateJob = launch {
				progress.collect { value ->
					BackupOperationTracker.update(
						operationId,
						value,
						R.string.backup_operation_creating,
					)
					if (canNotify) {
						notificationManager.notify(FOREGROUND_NOTIFICATION_ID, buildNotification(value))
					}
				}
			}
			var skippedRatings = 0
			val skipped = try {
				if (request != null) {
					exportPrivateNotes(destination, progress, noteAccess ?: throw PrivateNoteExportExpired()) { skippedRatings = it }
				} else {
					ZipOutputStream(BufferedOutputStream(contentResolver.openOutputStream(destination) ?: throw FileNotFoundException(), 64 * 1024)).use { output ->
						val consent = intent.getBooleanExtra(EXTRA_LEGACY_JOURNEY, false)
						repository.createBackup(output, progress, exportLegacyJourney = if (consent) {
							session::canExportLegacyJourney
						} else null, onNormalRatingsSkipped = { skippedRatings = it })
					}
				}
			} catch (e: Throwable) {
				deletePartialBackup(destination, e)
				if (e is PrivateNoteExportExpired) {
					throw org.koitharu.kotatsu.backup.local.ui.RestoreFailureWithDetails(
						e, getString(R.string.backup_private_notes_expired),
					)
				}
				throw e
			} finally {
				progressUpdateJob.cancelAndJoin()
			}
			contentResolver.notifyChange(destination, null)
			val warning = listOfNotNull(
				if (skipped) getString(R.string.personal_data_skipped) else null,
				skippedRatings.takeIf { it > 0 }?.let { getString(R.string.backup_chapter_ratings_skipped, it) },
			).joinToString("\n").takeIf(String::isNotEmpty)
			showResultNotification(destination, CompositeResult.success(), warning)
			BackupOperationTracker.success(
				operationId,
				listOfNotNull(getFileDisplayName(destination), warning).joinToString("\n"),
			)
			withContext(Dispatchers.Main) {
				Toast.makeText(this@BackupService, warning ?: getString(R.string.backup_saved), Toast.LENGTH_LONG).show()
			}
		}
	}

	private suspend fun exportPrivateNotes(
		destination: Uri,
		progress: MutableStateFlow<Progress>,
		access: BookmarkAccess,
		onNormalRatingsSkipped: (Int) -> Unit,
	): Boolean {
		access.requirePrivateNoteExport()
		val staged = File.createTempFile("manual-notes-", ".zip", noBackupFilesDir)
		try {
			staged.inputStream().use { input ->
				val skipped = staged.outputStream().use { temporaryOutput ->
					// The staged plaintext must disappear even if the process dies.
					if (!staged.delete()) throw IOException("Could not unlink backup staging file")
					ZipOutputStream(BufferedOutputStream(temporaryOutput, 64 * 1024)).use { zip ->
						repository.createBackup(
							zip, progress, privateNotesAccess = access, onNormalRatingsSkipped = onNormalRatingsSkipped,
						).also { access.requirePrivateNoteExport() }
					}
				}
				access.requirePrivateNoteExport()
				val descriptor = contentResolver.openFileDescriptor(destination, "rwt") ?: throw FileNotFoundException()
				ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
					// Refuse destinations that cannot roll back a partially published ZIP.
					output.channel.truncate(0L)
					try {
						val buffer = ByteArray(64 * 1024)
						while (true) {
							kotlinx.coroutines.currentCoroutineContext().ensureActive()
							access.requirePrivateNoteExport()
							val size = input.read(buffer)
							if (size == -1) break
							output.write(buffer, 0, size)
						}
						access.requirePrivateNoteExport()
					} catch (e: Throwable) {
						runCatching { output.channel.truncate(0L) }.exceptionOrNull()?.let(e::addSuppressed)
						throw e
					}
				}
				access.requirePrivateNoteExport()
				return skipped
			}
		} finally {
			staged.delete()
		}
	}

	private fun deletePartialBackup(destination: Uri, error: Throwable) {
		val deleted = runCatching { DocumentFile.fromSingleUri(applicationContext, destination)?.delete() == true }
		if (deleted.getOrDefault(false)) return
		// Some document providers allow writes but do not support deletion.
		runCatching {
			checkNotNull(contentResolver.openOutputStream(destination, "wt")).close()
		}.onFailure {
			error.addSuppressed(IllegalStateException("Could not remove the incomplete backup"))
		}
	}

	private fun IntentJobContext.buildNotification(progress: Progress): Notification {
		return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
			.setContentTitle(getString(R.string.creating_backup))
			.setPriority(NotificationCompat.PRIORITY_DEFAULT)
			.setDefaults(0)
			.setSilent(true)
			.setOngoing(true)
			.setProgress(
				progress.total.coerceAtLeast(0),
				progress.progress.coerceAtLeast(0),
				progress.isIndeterminate,
			)
			.setContentText(
				if (progress.isIndeterminate) {
					getString(R.string.processing_)
				} else {
					getString(R.string.fraction_pattern, progress.progress, progress.total)
				},
			)
			.setSmallIcon(android.R.drawable.stat_sys_upload)
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.setCategory(NotificationCompat.CATEGORY_PROGRESS)
			.addAction(
				appcompatR.drawable.abc_ic_clear_material,
				applicationContext.getString(android.R.string.cancel),
				getCancelIntent(),
			).build()
	}

	companion object {

		private const val TAG = "BACKUP"
		private const val EXTRA_LEGACY_JOURNEY = "export_legacy_journey"
		private const val EXTRA_NOTE_GRANT = "export_private_note_grant"
		private val noteGrants = ConcurrentHashMap<String, BookmarkAccess>()
		private const val FOREGROUND_NOTIFICATION_ID = 33

		@CheckResult
		fun start(
			context: Context,
			uri: Uri,
			legacyJourney: Boolean = false,
			privateNotes: Boolean = false,
			privateNotesAccess: BookmarkAccess? = null,
		): Boolean {
			val intent = Intent(context, BackupService::class.java)
			intent.putExtra(EXTRA_LEGACY_JOURNEY, legacyJourney)
			intent.putExtra(AppRouter.KEY_DATA, uri.toString())
			val grantId = if (privateNotes) UUID.randomUUID().toString() else null
			if (grantId != null) {
				if (privateNotesAccess != null) noteGrants[grantId] = privateNotesAccess
				intent.putExtra(EXTRA_NOTE_GRANT, grantId)
			}
			val started = BaseBackupRestoreService.startOperation(context, intent, BackupOperationTracker.Kind.LOCAL_BACKUP)
			if (!started && grantId != null) {
				noteGrants.remove(grantId)
				runCatching { DocumentFile.fromSingleUri(context, uri)?.delete() }
			}
			return started
		}
	}
}
