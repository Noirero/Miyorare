package org.koitharu.kotatsu.backup.local.ui.restore

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.annotation.CheckResult
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.BackupOperationTracker
import org.koitharu.kotatsu.backup.local.data.LocalBackupRepository
import org.koitharu.kotatsu.backup.local.domain.BackupSection
import org.koitharu.kotatsu.backup.local.ui.BaseBackupRestoreService
import org.koitharu.kotatsu.backup.local.ui.RestoreFailureWithDetails
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.powerManager
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.core.util.ext.withPartialWakeLock
import org.koitharu.kotatsu.core.util.progress.Progress
import org.koitharu.kotatsu.kotatsumigration.domain.KotatsuMigrationUseCase
import org.koitharu.kotatsu.kotatsumigration.ui.KotatsuMigrationService
import java.io.BufferedInputStream
import java.io.FileNotFoundException
import java.text.NumberFormat
import java.util.EnumSet
import java.util.zip.ZipInputStream
import javax.inject.Inject
import androidx.appcompat.R as appcompatR

@AndroidEntryPoint
@SuppressLint("InlinedApi")
class RestoreService : BaseBackupRestoreService() {

	override val notificationTag = TAG
	override val isRestoreService = true

	@Inject
	lateinit var repository: LocalBackupRepository

	@Inject
	lateinit var migrationUseCase: KotatsuMigrationUseCase

	override suspend fun IntentJobContext.processIntent(intent: Intent) {
		BackupOperationTracker.start(
			BackupOperationTracker.Kind.LOCAL_RESTORE,
			R.string.backup_operation_preparing,
		)
		setForeground(
			FOREGROUND_NOTIFICATION_ID,
			buildNotification(Progress.INDETERMINATE),
			ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
		)
		val source = intent.getStringExtra(AppRouter.KEY_DATA)?.toUriOrNull()
			?: FileNotFoundException().also {
				BackupOperationTracker.failed(BackupOperationTracker.Kind.LOCAL_RESTORE, it)
			}.let { throw it }
		val sections = intent.getStringArrayExtra(AppRouter.KEY_ENTRIES)?.mapNotNullTo(
			EnumSet.noneOf(BackupSection::class.java),
		) { name ->
			runCatching { BackupSection.valueOf(name) }.getOrNull()
		}.orEmpty()
		val restorePrivateFavourites = intent.getBooleanExtra(EXTRA_RESTORE_PRIVATE_FAVOURITES, false)
		if (sections.isEmpty() && !restorePrivateFavourites) {
			val error = IllegalArgumentException("No backup sections selected")
			BackupOperationTracker.failed(BackupOperationTracker.Kind.LOCAL_RESTORE, error)
			throw error
		}
		applicationContext.powerManager.withPartialWakeLock(TAG) {
			val progress = MutableStateFlow(Progress.INDETERMINATE)
			val canNotify = applicationContext.checkNotificationPermission(CHANNEL_ID)
			val progressUpdateJob = launch {
				progress.collect { value ->
					BackupOperationTracker.update(BackupOperationTracker.Kind.LOCAL_RESTORE, value)
					if (canNotify) {
						val running = BackupOperationTracker.state.value as? BackupOperationTracker.State.Running
						notificationManager.notify(
							FOREGROUND_NOTIFICATION_ID,
							buildNotification(
								value,
								running?.stageRes ?: R.string.backup_operation_restoring,
								running?.details,
							),
						)
					}
				}
			}
			val diagnostics = LocalBackupRepository.RestoreDiagnostics()
			try {
				val result = ZipInputStream(
					BufferedInputStream(contentResolver.openInputStream(source) ?: throw FileNotFoundException(), 64 * 1024),
				).use { input ->
					repository.restoreBackup(
						input = input,
						sections = sections,
						progress = progress,
						restorePrivateFavourites = restorePrivateFavourites,
						diagnostics = diagnostics,
						restoreLegacyJourney = intent.getBooleanExtra(EXTRA_LEGACY_JOURNEY, false),
					) { section, processed ->
						val detail = applicationContext.getString(
							R.string.backup_operation_items_processed,
							NumberFormat.getIntegerInstance().format(processed),
						)
						BackupOperationTracker.updateDetails(
							BackupOperationTracker.Kind.LOCAL_RESTORE,
							section.titleResId,
							detail,
						)
						if (canNotify) {
							notificationManager.notify(
								FOREGROUND_NOTIFICATION_ID,
								buildNotification(progress.value, section.titleResId, detail),
							)
						}
					}
				}
				progressUpdateJob.cancelAndJoin()
				val warning = listOfNotNull(
					diagnostics.unsupportedSections.takeIf { it > 0 }?.let {
						getString(R.string.restore_report_unsupported_sections, it)
					},
					diagnostics.skippedStatsSessions.takeIf { it > 0 }?.let {
						getString(R.string.restore_report_skipped_sessions, it)
					},
					diagnostics.unverifiedStatsSessions.takeIf { it > 0 }?.let {
						getString(R.string.stats_unverified_restore, it)
					},
					diagnostics.pendingStatsSessions.takeIf { it > 0 }?.let {
						getString(R.string.stats_pending_restore, it)
					},
				).joinToString("\n").takeIf { it.isNotEmpty() }
				val failureDetails = if (!result.isAllSuccess) {
					if (!result.isAllFailed) getString(R.string.data_restored_with_errors)
					else diagnostics.writeState.interruptionMessageRes?.let { getString(it) }
				} else null
				if (result.isAllSuccess) {
					BackupOperationTracker.success(
						BackupOperationTracker.Kind.LOCAL_RESTORE,
						listOfNotNull(getFileDisplayName(source), warning?.let {
							getString(R.string.restore_report_completed_with_warnings) + "\n" + it
						}).joinToString("\n"),
					)
				} else {
					val firstError = result.failures.firstOrNull()
					if (firstError != null) {
						BackupOperationTracker.failed(
							BackupOperationTracker.Kind.LOCAL_RESTORE,
							firstError,
							listOfNotNull(
								result.failures.joinToString("\n") { it.message.orEmpty() }.takeIf { it.isNotBlank() },
								warning,
								failureDetails,
							).joinToString("\n"),
						)
					} else {
						BackupOperationTracker.success(BackupOperationTracker.Kind.LOCAL_RESTORE)
					}
				}
				runCatching { showResultNotification(source, result, warning, failureDetails) }
					.onFailure { it.printStackTraceDebug() }
			} catch (e: CancellationException) {
				progressUpdateJob.cancel()
				BackupOperationTracker.cancelled(
					BackupOperationTracker.Kind.LOCAL_RESTORE,
					listOfNotNull(
						getString(R.string.backup_operation_cancelled_by_user),
						diagnostics.writeState.interruptionMessageRes?.let { getString(it) },
					).joinToString("\n"),
				)
				throw e
			} catch (e: Throwable) {
				progressUpdateJob.cancelAndJoin()
				val details = diagnostics.writeState.interruptionMessageRes?.let { getString(it) }
				BackupOperationTracker.failed(BackupOperationTracker.Kind.LOCAL_RESTORE, e, details)
				if (details != null) throw RestoreFailureWithDetails(e, details)
				throw e
			}
			// Private-only restore is a native Miyorare operation and never needs source migration.
			// For public sections preserve the previous compatibility pass for other Kotatsu forks.
			if (sections.isNotEmpty()) {
				runCatching {
					if (migrationUseCase.scan().isNotEmpty()) {
						KotatsuMigrationService.start(applicationContext)
					}
				}.onFailure { it.printStackTraceDebug() }
			}
		}
	}

	private fun IntentJobContext.buildNotification(
		progress: Progress,
		@StringRes stageRes: Int = R.string.backup_operation_restoring,
		details: String? = null,
	): Notification {
		return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
			.setContentTitle(getString(R.string.restoring_backup))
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
				details?.let { "${getString(stageRes)} • $it" } ?: if (progress.isIndeterminate) {
					getString(R.string.processing_)
				} else {
					getString(R.string.fraction_pattern, progress.progress, progress.total)
				},
			)
			.setSmallIcon(android.R.drawable.stat_sys_download)
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.setCategory(NotificationCompat.CATEGORY_PROGRESS)
			.addAction(
				appcompatR.drawable.abc_ic_clear_material,
				applicationContext.getString(android.R.string.cancel),
				getCancelIntent(),
			).build()
	}

	companion object {

		private const val TAG = "RESTORE"
		private const val FOREGROUND_NOTIFICATION_ID = 39
		private const val EXTRA_RESTORE_PRIVATE_FAVOURITES = "restore_private_favourites"
		private const val EXTRA_LEGACY_JOURNEY = "restore_legacy_journey"

		@CheckResult
		fun start(
			context: Context,
			uri: Uri,
			sections: Set<BackupSection>,
			restorePrivateFavourites: Boolean = false,
			restoreLegacyJourney: Boolean = false,
		): Boolean = try {
			require(sections.isNotEmpty() || restorePrivateFavourites)
			val intent = Intent(context, RestoreService::class.java)
			intent.putExtra(AppRouter.KEY_DATA, uri.toString())
			intent.putExtra(AppRouter.KEY_ENTRIES, sections.map { it.name }.toTypedArray())
			intent.putExtra(EXTRA_RESTORE_PRIVATE_FAVOURITES, restorePrivateFavourites)
			intent.putExtra(EXTRA_LEGACY_JOURNEY, restoreLegacyJourney)
			ContextCompat.startForegroundService(context, intent)
			true
		} catch (e: Exception) {
			e.printStackTraceDebug()
			BackupOperationTracker.start(
				BackupOperationTracker.Kind.LOCAL_RESTORE,
				R.string.backup_operation_preparing,
			)
			BackupOperationTracker.failed(BackupOperationTracker.Kind.LOCAL_RESTORE, e)
			false
		}
	}
}
