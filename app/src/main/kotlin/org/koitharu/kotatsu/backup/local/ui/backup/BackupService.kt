package org.koitharu.kotatsu.backup.local.ui.backup

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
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
			val skipped = try {
				ZipOutputStream(BufferedOutputStream(contentResolver.openOutputStream(destination) ?: throw FileNotFoundException(), 64 * 1024)).use { output ->
					val consent = intent.getBooleanExtra(EXTRA_LEGACY_JOURNEY, false)
					repository.createBackup(output, progress, exportLegacyJourney = if (consent) {
						session::canExportLegacyJourney
					} else null)
				}
			} catch (e: Throwable) {
				deletePartialBackup(destination, e)
				throw e
			} finally {
				progressUpdateJob.cancelAndJoin()
			}
			contentResolver.notifyChange(destination, null)
			val warning = if (skipped) getString(R.string.personal_data_skipped) else null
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

	private fun deletePartialBackup(destination: Uri, error: Throwable) {
		try {
			DocumentFile.fromSingleUri(applicationContext, destination)?.delete()
		} catch (deleteError: Throwable) {
			error.addSuppressed(deleteError)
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
		private const val FOREGROUND_NOTIFICATION_ID = 33

		@CheckResult
		fun start(context: Context, uri: Uri, legacyJourney: Boolean = false): Boolean {
			val intent = Intent(context, BackupService::class.java)
			intent.putExtra(EXTRA_LEGACY_JOURNEY, legacyJourney)
			intent.putExtra(AppRouter.KEY_DATA, uri.toString())
			return BaseBackupRestoreService.startOperation(context, intent, BackupOperationTracker.Kind.LOCAL_BACKUP)
		}
	}
}
