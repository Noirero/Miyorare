package org.koitharu.kotatsu.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.BackupOperationTracker
import org.koitharu.kotatsu.backup.MihonBackupExporter
import org.koitharu.kotatsu.backup.MihonBackupManager
import org.koitharu.kotatsu.backup.MihonBackupManager.Options
import org.koitharu.kotatsu.backup.MihonBackupManager.RestoreReport
import org.koitharu.kotatsu.backup.MihonRestoreTarget
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.backup.RestoreWriteState
import org.koitharu.kotatsu.backup.local.domain.BackupUtils
import org.koitharu.kotatsu.backup.local.ui.backup.BackupService
import org.koitharu.kotatsu.backup.local.ui.periodical.PeriodicalBackupSettingsFragment
import org.koitharu.kotatsu.backup.local.ui.restore.RestoreDialogFragment
import org.koitharu.kotatsu.core.ui.dialog.DialogAction
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.dialog.showActionChoiceDialog
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.core.util.progress.Progress
import org.koitharu.kotatsu.kotatsumigration.domain.KotatsuMigrationManager
import org.koitharu.kotatsu.kotatsumigration.domain.MigrationState
import org.koitharu.kotatsu.kotatsumigration.ui.KotatsuMigrationService
import org.koitharu.kotatsu.kotatsumigration.ui.showExtensionInstallPromptDialog
import org.koitharu.kotatsu.kotatsumigration.ui.showKotatsuMigrationCompleteDialog
import org.koitharu.kotatsu.settings.compose.ActionSettingsItem
import org.koitharu.kotatsu.settings.compose.BaseComposeSettingsFragment
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.NavigationSettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.SwitchSettingsItem
import java.text.NumberFormat
import javax.inject.Inject

@AndroidEntryPoint
class BackupSettingsFragment : BaseComposeSettingsFragment(R.string.backup_restore) {

	@Inject
	lateinit var backupManager: MihonBackupManager

	@Inject lateinit var bookmarkSession: PrivateFavouritesSession

	@Inject
	lateinit var migrationManager: KotatsuMigrationManager

	@Inject
	lateinit var mihonExporter: MihonBackupExporter

	private val restoreMihonBackupLauncher = registerForActivityResult(
		ActivityResultContracts.OpenDocument(),
	) { uri ->
		if (uri != null) {
			showMihonRestoreTargetDialog(requireContext()) { target ->
				runMihonRestoreJob(uri, options = Options(), target = target)
			}
		}
	}

	private val createLocalBackupLauncher = registerForActivityResult(
		ActivityResultContracts.CreateDocument(BackupUtils.MIME_TYPE),
	) { uri ->
		if (uri != null && BackupService.start(requireContext(), uri)) {
			Toast.makeText(requireContext(), R.string.creating_backup, Toast.LENGTH_SHORT).show()
		}
	}

	private var pendingPrivateNoteExport: BookmarkAccess? = null
	private val createPrivateNoteBackupLauncher = registerForActivityResult(
		ActivityResultContracts.CreateDocument(BackupUtils.MIME_TYPE),
	) { uri ->
		val access = pendingPrivateNoteExport
		pendingPrivateNoteExport = null
		if (uri != null && BackupService.start(requireContext(), uri, privateNotes = true, privateNotesAccess = access)) {
			Toast.makeText(requireContext(), R.string.creating_backup, Toast.LENGTH_SHORT).show()
		}
	}

	private val createLegacyBackupLauncher = registerForActivityResult(
		ActivityResultContracts.CreateDocument(BackupUtils.MIME_TYPE),
	) { uri ->
		if (uri != null && BackupService.start(requireContext(), uri, legacyJourney = true)) {
			Toast.makeText(requireContext(), R.string.creating_backup, Toast.LENGTH_SHORT).show()
		}
	}

	private val exportMihonBackupLauncher = registerForActivityResult(
		ActivityResultContracts.CreateDocument(MihonBackupExporter.MIME_TYPE),
	) { uri ->
		if (uri != null) {
			runMihonExportJob(uri)
		}
	}

	private val restoreLocalBackupLauncher = registerForActivityResult(
		ActivityResultContracts.OpenDocument(),
	) { uri ->
		if (uri != null) {
			RestoreDialogFragment.show(parentFragmentManager, uri)
		}
	}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View = ComposeView(requireContext()).apply {
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
			MiyorareSettingsTheme("backup") {
				val migrationState by migrationManager.state.collectAsState()
				val operationState by BackupOperationTracker.state.collectAsState()
				LaunchedEffect(operationState) {
					(operationState as? BackupOperationTracker.State.Finished)?.let(::showOperationResultDialog)
				}
				BackupScreen(
					operationState = operationState,
					onCreateBackup = { legacy ->
						if (legacy) createLegacyBackupLauncher.launch(BackupUtils.generateFileName(requireContext()))
						else chooseManualBackup()
					},
					onRestoreLocal = {
						restoreLocalBackupLauncher.launch(
							arrayOf(BackupUtils.MIME_TYPE, "application/*", "*/*"),
						)
					},
					onOpenPeriodic = {
						(activity as? SettingsActivity)?.openFragment(
							PeriodicalBackupSettingsFragment::class.java,
							null,
							isFromRoot = false,
						)
					},
					onRestoreFromTachiyomi = {
						restoreMihonBackupLauncher.launch(arrayOf("application/*", "*/*"))
					},
					migrationState = migrationState,
					onMigrateFromKotatsu = ::confirmAndStartKotatsuMigration,
					onExportToMihon = {
						exportMihonBackupLauncher.launch(MihonBackupExporter.generateFileName())
					},
				)
			}
		}
	}

	private fun chooseManualBackup() {
		buildAlertDialog(requireContext()) {
			setTitle(R.string.backup_restore)
			setMessage(R.string.backup_private_notes_choice)
			setNegativeButton(android.R.string.cancel, null)
			setNeutralButton(R.string.backup_without_private_notes) { _, _ ->
				createLocalBackupLauncher.launch(BackupUtils.generateFileName(requireContext()))
			}
			setPositiveButton(R.string.backup_include_private_notes) { _, _ ->
				val access = BookmarkAccess.open(org.koitharu.kotatsu.favourites.data.FavouriteSpace.PRIVATE, bookmarkSession)
				if (access.valid()) {
					pendingPrivateNoteExport = access
					createPrivateNoteBackupLauncher.launch(BackupUtils.generateFileName(requireContext()))
				} else {
					Toast.makeText(requireContext(), R.string.backup_private_notes_expired, Toast.LENGTH_LONG).show()
				}
			}
		}.show()
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		migrationManager.onStarted.observeEvent(viewLifecycleOwner) {
			Toast.makeText(requireContext(), R.string.kotatsu_migration_started, Toast.LENGTH_SHORT).show()
		}
		migrationManager.onCompleted.observeEvent(viewLifecycleOwner) { summary ->
			requireContext().showKotatsuMigrationCompleteDialog(summary)
		}
	}

	private fun confirmAndStartKotatsuMigration() {
		if (migrationManager.isRunning) {
			Toast.makeText(requireContext(), R.string.kotatsu_migration_running, Toast.LENGTH_SHORT).show()
			return
		}
		buildAlertDialog(requireContext()) {
			setTitle(R.string.migrate_from_kotatsu)
			setMessage(R.string.migrate_from_kotatsu_confirm)
			setNegativeButton(android.R.string.cancel, null)
			setPositiveButton(R.string.migrate_from_kotatsu) { _, _ ->
				if (KotatsuMigrationService.start(requireContext())) {
					Toast.makeText(requireContext(), R.string.kotatsu_migration_running, Toast.LENGTH_SHORT).show()
				}
			}
		}.show()
	}

	private fun runMihonExportJob(uri: Uri) {
		val appContext = requireContext().applicationContext
		val id = BackupOperationTracker.start(
			BackupOperationTracker.Kind.MIHON_EXPORT,
			R.string.backup_operation_exporting_mihon,
		) ?: return Toast.makeText(appContext, R.string.backup_operation_busy, Toast.LENGTH_SHORT).show()
		runCatching {
			appContext.contentResolver.takePersistableUriPermission(
				uri,
				Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
			)
		}
		processLifecycleScope.launch(Dispatchers.Main.immediate) {
			try {
				val report = mihonExporter.export(uri)
				BackupOperationTracker.success(
					id,
					appContext.getString(
						R.string.backup_operation_exported_count,
						report.exportedCount,
						report.skippedCount,
					),
				)
			} catch (e: CancellationException) {
				BackupOperationTracker.cancelled(
					id,
					appContext.getString(R.string.backup_operation_cancelled_by_user),
				)
			} catch (e: Throwable) {
				BackupOperationTracker.failed(id, e)
			}
		}
	}

	private fun runMihonRestoreJob(
		uri: Uri,
		options: Options,
		target: MihonRestoreTarget,
	) {
		val grant = if (target == MihonRestoreTarget.PRIVATE) {
			BookmarkAccess.open(org.koitharu.kotatsu.favourites.data.FavouriteSpace.PRIVATE, bookmarkSession)
		} else null
		val appContext = requireContext().applicationContext
		val id = BackupOperationTracker.start(
			BackupOperationTracker.Kind.MIHON_RESTORE,
			R.string.backup_operation_restoring,
		) ?: return Toast.makeText(appContext, R.string.backup_operation_busy, Toast.LENGTH_SHORT).show()
		runCatching {
			appContext.contentResolver.takePersistableUriPermission(
				uri,
				Intent.FLAG_GRANT_READ_URI_PERMISSION,
			)
		}

		processLifecycleScope.launch(Dispatchers.Main.immediate) {
			val writeState = RestoreWriteState()
			val report = try {
				BackupOperationTracker.updateStage(
					id,
					R.string.backup_operation_restoring,
					Progress(0, 0),
				)
				// Restore is batched. Private membership/category writes stay in the Private workspace.
				backupManager.restoreBackup(uri, options, target, writeState, grant) { BackupOperationTracker.update(id, it) }
			} catch (e: CancellationException) {
				BackupOperationTracker.cancelled(
					id,
					writeState.interruptionMessageRes?.let(appContext::getString),
				)
				return@launch
			} catch (e: Throwable) {
				val details = writeState.interruptionMessageRes?.let(appContext::getString)
				BackupOperationTracker.failed(id, e, details)
				if (details != null) {
					runCatching {
						showRestoreNotification(appContext, appContext.getString(R.string.backup_operation_failed_title), details)
					}.onFailure { it.printStackTraceDebug() }
				}
				return@launch
			}
			BackupOperationTracker.success(
				id,
				report.formatDetails(appContext),
			)
			// Result delivery must not turn a completed restore into a failed restore.
			runCatching {
				val activeActivity = activity?.takeIf {
					!it.isFinishing && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
				}
				activeActivity?.showExtensionInstallPromptDialog(report.missingSources)
			}.onFailure { it.printStackTraceDebug() }
			runCatching { showRestoreNotification(appContext, report) }.onFailure { it.printStackTraceDebug() }
		}
	}

	private fun showOperationResultDialog(state: BackupOperationTracker.State.Finished) {
		if (!isAdded || activity?.isFinishing != false) return
		val operationTitle = getString(state.kind.titleRes)
		val stage = getString(state.stageRes)
		val titleRes = when (state.outcome) {
			BackupOperationTracker.Outcome.SUCCESS -> R.string.backup_operation_finished_title
			BackupOperationTracker.Outcome.CANCELLED -> R.string.backup_operation_cancelled_title
			BackupOperationTracker.Outcome.FAILED -> R.string.backup_operation_failed_title
		}
		val message = buildString {
			append(
				getString(
					when (state.outcome) {
						BackupOperationTracker.Outcome.SUCCESS -> if (state.kind.isRestore) R.string.restore_report_operation_completed else R.string.backup_operation_success_message
						BackupOperationTracker.Outcome.CANCELLED -> R.string.backup_operation_cancelled_message
						BackupOperationTracker.Outcome.FAILED -> R.string.backup_operation_failed_message
					},
					operationTitle,
				),
			)
			state.details?.takeIf { it.isNotBlank() }?.let {
				append("\n\n")
				append(it)
			}
			if (state.outcome != BackupOperationTracker.Outcome.SUCCESS) {
				append("\n\n")
				append(getString(R.string.backup_operation_stage_label, stage))
			}
			val error = listOfNotNull(state.errorType, state.errorMessage)
				.distinct()
				.joinToString(": ")
			if (error.isNotBlank()) {
				append('\n')
				append(getString(R.string.backup_operation_error_label, error))
			}
			state.errorLocation?.let {
				append('\n')
				append(getString(R.string.backup_operation_error_location_label, it))
			}
		}
		buildAlertDialog(requireContext()) {
			setTitle(titleRes)
			setMessage(message)
			setPositiveButton(android.R.string.ok) { _, _ ->
				BackupOperationTracker.acknowledge(state.id)
			}
			setOnCancelListener {
				BackupOperationTracker.acknowledge(state.id)
			}
		}.show()
	}

	private fun showRestoreNotification(ctx: Context, report: RestoreReport) {
		val title = ctx.getString(if (report.hasCompatibilityWarnings) R.string.restore_report_completed_with_warnings else R.string.restore_report_completed)
		showRestoreNotification(ctx, title, report.formatDetails(ctx))
	}

	private fun showRestoreNotification(ctx: Context, title: String, details: String) {
		val manager = NotificationManagerCompat.from(ctx)
		val channel = NotificationChannelCompat.Builder(
			RESTORE_CHANNEL_ID,
			NotificationManagerCompat.IMPORTANCE_DEFAULT,
		)
			.setName(ctx.getString(R.string.backup_restore))
			.setShowBadge(false)
			.build()
		manager.createNotificationChannel(channel)
		if (!ctx.checkNotificationPermission(RESTORE_CHANNEL_ID)) return

		val notification = NotificationCompat.Builder(ctx, RESTORE_CHANNEL_ID)
			.setSmallIcon(R.drawable.general_notification)
			.setContentTitle(title)
			.setContentText(details)
			.setStyle(NotificationCompat.BigTextStyle().bigText(details))
			.setAutoCancel(true)
			.setPriority(NotificationCompat.PRIORITY_DEFAULT)
			.setSilent(true)
			.build()
		manager.notify(RESTORE_NOTIFICATION_ID, notification)
	}

	companion object {
		private const val RESTORE_CHANNEL_ID = "backup_restore"
		private const val RESTORE_NOTIFICATION_ID = 7002
	}
}

internal fun showMihonRestoreTargetDialog(context: Context, select: (MihonRestoreTarget) -> Unit) {
	showActionChoiceDialog(
		context = context,
		icon = R.drawable.ic_revert,
		title = context.getString(R.string.mihon_restore_target_title),
		message = context.getString(R.string.mihon_restore_target_settings),
		actions = listOf(
			DialogAction(context.getString(R.string.mihon_restore_target_normal)) { select(MihonRestoreTarget.NORMAL) },
			DialogAction(context.getString(R.string.mihon_restore_target_private)) { select(MihonRestoreTarget.PRIVATE) },
		),
		dismissLabel = context.getString(android.R.string.cancel),
	)
}

@Composable
internal fun LibraryMigrationItem(state: MigrationState, shape: Shape, onClick: () -> Unit) {
	val subtitle = when (state) {
		MigrationState.Idle -> stringResource(R.string.migrate_from_kotatsu_summary)
		MigrationState.Cancelled -> stringResource(R.string.canceled)
		is MigrationState.Running -> if (state.total == 0) {
			stringResource(R.string.kotatsu_migration_running)
		} else {
			stringResource(R.string.kotatsu_migration_progress, state.done, state.total)
		}
		is MigrationState.Finished -> stringResource(
			R.string.kotatsu_migration_result, state.summary.converted, state.summary.total,
		)
	}
	ActionSettingsItem(
		title = stringResource(R.string.migrate_from_kotatsu),
		subtitle = subtitle,
		icon = R.drawable.ic_backup_restore,
		shape = shape,
		onClick = onClick,
	)
}

@Composable
private fun BackupScreen(
	operationState: BackupOperationTracker.State,
	onCreateBackup: (Boolean) -> Unit,
	onRestoreLocal: () -> Unit,
	onOpenPeriodic: () -> Unit,
	onRestoreFromTachiyomi: () -> Unit,
	migrationState: MigrationState,
	onMigrateFromKotatsu: () -> Unit,
	onExportToMihon: () -> Unit,
) {
	var includeLegacy by remember { mutableStateOf(false) }
	val available = operationState !is BackupOperationTracker.State.Running
	SettingsScaffold {
		item {
			SettingsGroup(title = stringResource(R.string.backup_restore)) {
				item { pos ->
					ActionSettingsItem(
						title = stringResource(R.string.create_backup),
						enabled = available,
						subtitle = stringResource(R.string.create_backup_summary),
						icon = R.drawable.ic_save,
						shape = pos.shape,
						onClick = {
							onCreateBackup(includeLegacy)
							includeLegacy = false
						},
					)
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.journey_legacy_export),
						subtitle = stringResource(R.string.journey_legacy_export_warning),
						checked = includeLegacy,
						onCheckedChange = { includeLegacy = it },
						shape = pos.shape,
					)
				}
				item { pos ->
					ActionSettingsItem(
						title = stringResource(R.string.restore_backup),
						enabled = available,
						subtitle = stringResource(R.string.restore_summary),
						icon = R.drawable.ic_revert,
						shape = pos.shape,
						onClick = onRestoreLocal,
					)
				}
				item { pos ->
					NavigationSettingsItem(
						title = stringResource(R.string.periodic_backups),
						subtitle = stringResource(R.string.periodic_backups_summary),
						icon = R.drawable.ic_backup_restore,
						shape = pos.shape,
						onClick = onOpenPeriodic,
					)
				}
			}
		}

		(operationState as? BackupOperationTracker.State.Running)?.let { running ->
			item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
			item { BackupOperationProgress(running) }
		}

		item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
		item {
			SettingsGroup(title = stringResource(R.string.other_apps)) {
				item { pos ->
					ActionSettingsItem(
						title = stringResource(R.string.restore_from_tachiyomi),
						enabled = available,
						subtitle = stringResource(R.string.restore_tachiyomi_summary),
						icon = R.drawable.ic_revert,
						shape = pos.shape,
						onClick = onRestoreFromTachiyomi,
					)
				}
				item { pos ->
					LibraryMigrationItem(migrationState, pos.shape, onMigrateFromKotatsu)
				}
				item { pos ->
					ActionSettingsItem(
						title = stringResource(R.string.export_to_mihon),
						enabled = available,
						subtitle = stringResource(R.string.export_to_mihon_summary),
						icon = R.drawable.ic_upload_file,
						shape = pos.shape,
						onClick = onExportToMihon,
					)
				}
			}
		}
		item { Spacer(Modifier.height(24.dp).fillMaxWidth()) }
	}
}

@Composable
private fun BackupOperationProgress(state: BackupOperationTracker.State.Running) {
	val stage = stringResource(state.stageRes)
	val progress = state.progress
	val subtitle = buildString {
		append(stage)
		if (!progress.isIndeterminate && progress.total > 0) {
			append(" • ")
			append(stringResource(R.string.backup_operation_progress_fraction, progress.progress, progress.total))
			append(" • ")
			append(formatProgressPercent(progress))
		}
		state.details?.takeIf { it.isNotBlank() }?.let {
			append(" • ")
			append(it)
		}
	}
	SettingsGroup(title = stringResource(R.string.backup_operation_status)) {
		item { pos ->
			SettingsItem(
				title = stringResource(state.kind.titleRes),
				subtitle = subtitle,
				icon = if (state.kind.isRestore) R.drawable.ic_revert else R.drawable.ic_save,
				shape = pos.shape,
				trailing = {
					CircularProgressIndicator(
						modifier = Modifier.size(24.dp),
						strokeWidth = 2.dp,
					)
				},
			)
		}
	}
}

private fun formatProgressPercent(progress: Progress): String {
	if (progress.total <= 0) return "0%"
	val fractionDigits = when {
		progress.total <= 100 -> 0
		progress.total <= 1_000 -> 1
		progress.total <= 10_000 -> 2
		progress.total <= 100_000 -> 3
		else -> 4
	}
	val percent = (progress.progress.toDouble() / progress.total.toDouble() * 100.0).coerceIn(0.0, 100.0)
	val formatter = NumberFormat.getNumberInstance().apply {
		minimumFractionDigits = 0
		maximumFractionDigits = fractionDigits
	}
	return "${formatter.format(percent)}%"
}
