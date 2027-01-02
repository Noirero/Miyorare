package org.koitharu.kotatsu.settings

import android.app.Dialog
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backup.BackupOperationTracker
import org.koitharu.kotatsu.backup.local.data.LocalBackupRepository
import org.koitharu.kotatsu.backup.local.data.PrivateRestoreProgress
import org.koitharu.kotatsu.backup.local.data.PrivateRestoreStage
import org.koitharu.kotatsu.backup.local.data.RestoreQuarantine
import org.koitharu.kotatsu.backup.local.data.requireRestoreAccess
import org.koitharu.kotatsu.backup.local.domain.BackupUtils
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.os.OpenDocumentTreeHelper
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.PrivateFavouritesThemePreset
import org.koitharu.kotatsu.core.ui.PrivateFavouritesVisualResolver
import org.koitharu.kotatsu.core.ui.dialog.ExpressiveDialogCard
import org.koitharu.kotatsu.core.ui.dialog.ExpressiveDialogTextButton
import org.koitharu.kotatsu.core.ui.dialog.ExpressivePillButton
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.util.ext.resolveFile
import org.koitharu.kotatsu.core.util.ext.tryLaunch
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.favourites.ui.PrivateWorkspaceFragment
import org.koitharu.kotatsu.favourites.vault.DisablePrivateFavouritesDestination
import org.koitharu.kotatsu.favourites.vault.DisablePrivateFavouritesUseCase
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesAppearanceStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.NormalFolderRecovery
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.domain.PageSaveDestinationStore
import org.koitharu.kotatsu.scrobbling.discord.DiscordPrivateBehaviour
import org.koitharu.kotatsu.settings.compose.MiyorareSettingsTheme
import org.koitharu.kotatsu.settings.compose.LocalPrivateSettingsThemeSnapshot
import org.koitharu.kotatsu.settings.compose.SanctuaryRole
import org.koitharu.kotatsu.settings.compose.rememberPrivateSanctuary
import org.koitharu.kotatsu.settings.compose.PlainInfoSettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsGroup
import org.koitharu.kotatsu.settings.compose.SettingsItem
import org.koitharu.kotatsu.settings.compose.SettingsScaffold
import org.koitharu.kotatsu.settings.compose.SwitchSettingsItem
import org.koitharu.kotatsu.settings.compose.rememberBooleanPref
import org.koitharu.kotatsu.settings.protect.showPinSetupDialog
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InterruptedIOException
import java.util.zip.ZipInputStream
import javax.inject.Inject

// A document provider may return a pipe and leave it open indefinitely. Only time the
// wait for the next bytes, never decompression, database transactions or the whole ZIP.
private class PrivateZipInput(input: FileInputStream, private val job: Job) : FilterInputStream(input) {
	private val poll = arrayOf(StructPollfd().apply {
		fd = input.fd
		events = OsConstants.POLLIN.toShort()
	})
	var timedOut = false
		private set

	private fun awaitReadable() {
		val deadline = SystemClock.elapsedRealtime() + 30_000
		while (!timedOut) {
			job.ensureActive()
			if (Os.poll(poll, 500) > 0) return // Read also handles EOF and provider errors.
			timedOut = SystemClock.elapsedRealtime() >= deadline
		}
		throw InterruptedIOException("Private ZIP read timed out")
	}

	override fun read(): Int {
		awaitReadable()
		return super.read()
	}

	override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
		if (length > 0) awaitReadable()
		return super.read(bytes, offset, length)
	}
}

@AndroidEntryPoint
class PrivateFavouritesSettingsFragment : Fragment(), SharedPreferences.OnSharedPreferenceChangeListener {

	@Inject lateinit var security: PrivateFavouritesSecurityStore
	@Inject lateinit var session: PrivateFavouritesSession
	@Inject lateinit var appearance: PrivateFavouritesAppearanceStore
	@Inject lateinit var database: MangaDatabase
	@Inject lateinit var disablePrivateFavouritesUseCase: DisablePrivateFavouritesUseCase
	@Inject lateinit var pageSaveDestinationStore: PageSaveDestinationStore
	@Inject lateinit var storageManager: LocalStorageManager
	@Inject lateinit var destinationStore: DownloadDestinationStore
	@Inject lateinit var folderRecovery: NormalFolderRecovery
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var backup: LocalBackupRepository

	private val protectionState = MutableStateFlow(PrivateFavouritesProtection.BIOMETRIC)
	private val hasPinState = MutableStateFlow(false)
	private val batches = MutableStateFlow<List<Pair<RestoreQuarantine, RestoreQuarantine.State>>>(emptyList())
	private val backupState = MutableStateFlow(false)
	private val screenshotsState = MutableStateFlow(false)
	private val discordState = MutableStateFlow(DiscordPrivateBehaviour.EMPTY)
	private val privatePagesDirState = MutableStateFlow<String?>(null)
	private val downloadsDirState = MutableStateFlow<String?>(null)
	private val showDestinationWarning = MutableStateFlow(false)
	private var downloadsRefreshJob: Job? = null
	private var screenAccess by mutableStateOf<PrivateFavouritesSession.Access?>(null)
	private var settingsDialog: Dialog? = null
	private var authentication: BiometricPrompt? = null
	private var stoppedAt: Long? = null
	@Volatile private var currentAction: Any? = null
	private var pagesChange: PrivateFavouritesSecurityStore.Change? = null
	private var zipPickerChange: PrivateFavouritesSecurityStore.Change? = null
	private var zipRequest by mutableStateOf<Pair<Uri, PrivateFavouritesSecurityStore.Change>?>(null)
	private var privateRestoreJob: Job? = null
	private var feedPrompt by mutableStateOf<PrivateFavouritesSecurityStore.Change?>(null)
	private var feedReview by mutableStateOf<PrivateFavouritesSecurityStore.Change?>(null)

	private fun isPrivateDestination(): Boolean {
		val host = activity as? FavouritesActivity ?: return false
		val workspace = parentFragment as? PrivateWorkspaceFragment ?: return false
		return id == R.id.private_workspace_content && !host.isFinishing && !host.isDestroyed &&
			host.intent.getIntExtra(EXTRA_FAVOURITE_SPACE, -1) == FavouriteSpace.PRIVATE.dbValue &&
			host.supportFragmentManager.findFragmentById(R.id.container) === workspace &&
			workspace.childFragmentManager.primaryNavigationFragment === this
	}

	private fun canEdit(access: PrivateFavouritesSession.Access?): Boolean =
		access != null && access === screenAccess && access.isValid() && security.isConfigured &&
			isResumed && !isStateSaved && isPrivateDestination()

	private fun beginChange(): PrivateFavouritesSecurityStore.Change? {
		val access = screenAccess ?: return null
		if (!canEdit(access)) return null
		val lifecycle = viewLifecycleOwner.lifecycle
		val action = Any()
		currentAction = action
		return security.Change(access) {
			// Room and quarantine checks run off Main. Never traverse FragmentManager there.
			currentAction === action && lifecycle.currentState == Lifecycle.State.RESUMED &&
				(Looper.myLooper() != Looper.getMainLooper() || canEdit(access))
		}
	}

	private fun cancelSettingsActions() {
		closePrivateZip()
		currentAction = null
		feedPrompt = null
		feedReview = null
		val prompt = authentication
		authentication = null
		prompt?.cancelAuthentication()
		settingsDialog?.dismiss()
		settingsDialog = null
		pagesChange = null
		zipPickerChange = null
	}

	// The original grant never goes into a Bundle or an Intent. A recreated screen discards the result.
	private val pickPrivateZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		val change = zipPickerChange
		zipPickerChange = null
		if (uri != null && change != null) {
			val owner = viewLifecycleOwner
			owner.lifecycleScope.launch {
				owner.lifecycle.withResumed {
					if (change.isValid()) zipRequest = uri to change
				}
			}
		}
	}

	private fun choosePrivateZip() {
		if (zipPickerChange != null || zipRequest != null) return
		zipPickerChange = beginChange() ?: return
		if (!pickPrivateZip.tryLaunch(arrayOf(BackupUtils.MIME_TYPE, "application/*", "*/*"))) {
			zipPickerChange = null
			Toast.makeText(requireContext(), R.string.operation_not_supported, Toast.LENGTH_LONG).show()
		}
	}

	private fun closePrivateZip() {
		privateRestoreJob?.cancel()
		privateRestoreJob = null
		if (zipRequest == null) return
		currentAction = null
		zipRequest = null
	}

	@Composable
	private fun PrivateZipDialog(uri: Uri, change: PrivateFavouritesSecurityStore.Change) {
		val revision by security.revisionFlow.collectAsState()
		val scope = rememberCoroutineScope()
		var state by remember(change) { mutableStateOf<PrivateZipDialogState>(PrivateZipDialogState.Confirm) }
		val counts = remember(change) { mutableStateMapOf<PrivateRestoreStage, PrivateRestoreProgress>() }
		LaunchedEffect(revision) {
			if (!change.isValid()) {
				if (state == PrivateZipDialogState.Confirm) closePrivateZip()
				else privateRestoreJob?.cancel()
			}
		}
		val valid = change.isValid()
		if (!valid && !canEdit(screenAccess)) return
		val running = state is PrivateZipDialogState.Running || state == PrivateZipDialogState.Cancelling
		fun dismiss() {
			if (state is PrivateZipDialogState.Running) {
				state = PrivateZipDialogState.Cancelling
				privateRestoreJob?.cancel()
			} else if (state != PrivateZipDialogState.Cancelling) closePrivateZip()
		}
		androidx.compose.ui.window.Dialog(
			onDismissRequest = ::dismiss,
			properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn),
		) {
			val current = state
			ExpressiveDialogCard(
				icon = painterResource(R.drawable.ic_backup_restore),
				title = stringResource(R.string.private_favourites_restore),
				message = when (current) {
					PrivateZipDialogState.Confirm -> stringResource(R.string.private_zip_confirm)
					is PrivateZipDialogState.Running -> stringResource(if (valid) current.stage.titleRes else R.string.private_zip_access_expired)
					PrivateZipDialogState.Cancelling -> stringResource(R.string.private_zip_cancelling)
					is PrivateZipDialogState.Finished -> buildString {
						append(stringResource(current.messageRes))
						current.partialMessageRes?.let {
							append("\n\n")
							append(stringResource(it))
						}
						if (current.legacyRatingsSkipped > 0) {
							append("\n\n")
							append(stringResource(R.string.restore_legacy_private_ratings_skipped, current.legacyRatingsSkipped))
						}
						if (current.ratingsSkipped > 0) {
							append("\n\n")
							append(stringResource(R.string.restore_chapter_ratings_skipped, current.ratingsSkipped))
						}
						if (current.groupTrackingConflicts > 0) {
							append("\n\n")
							append(stringResource(R.string.restore_group_tracking_conflicts, current.groupTrackingConflicts))
						}
					}
				},
			) {
				if (valid && current is PrivateZipDialogState.Running) {
					LinearProgressIndicator(
						modifier = Modifier.fillMaxWidth(),
						color = MaterialTheme.colorScheme.primary,
						trackColor = MaterialTheme.colorScheme.surfaceVariant,
					)
				}
				if (valid && counts.isNotEmpty() && (current is PrivateZipDialogState.Running ||
						current is PrivateZipDialogState.Finished && current.messageRes == R.string.restore_report_completed)) {
					Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
						for (stage in PrivateRestoreStage.entries) {
							val progress = counts[stage] ?: continue
							val label = stage.countRes ?: continue
							val total = progress.total
							val count = stringResource(label, progress.processed)
							Text(
								text = if (total != null && total > 0) {
									stringResource(R.string.private_zip_progress_total, count, total, progress.processed * 100L / total)
								} else count,
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant,
								modifier = Modifier.padding(top = 8.dp),
							)
						}
					}
				}
				if (valid && current == PrivateZipDialogState.Confirm) {
					ExpressivePillButton(text = stringResource(R.string.restore_backup)) {
						if (state != PrivateZipDialogState.Confirm || !change.isValid()) return@ExpressivePillButton
						val resolver = requireContext().contentResolver
						val id = BackupOperationTracker.startIsolated()
						if (id == null) {
							state = PrivateZipDialogState.Finished(R.string.backup_operation_busy, null)
							return@ExpressivePillButton
						}
						state = PrivateZipDialogState.Running(PrivateRestoreStage.CHECKING_ACCESS)
						privateRestoreJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
							val diagnostics = LocalBackupRepository.RestoreDiagnostics()
							try {
								val message = withContext(Dispatchers.IO) {
									var stream: PrivateZipInput? = null
									val success = runCatchingCancellable {
										change.requireRestoreAccess()
										checkNotNull(resolver.openInputStream(uri)).use { input ->
											val source = if (input is FileInputStream) {
												PrivateZipInput(input, coroutineContext.job).also { stream = it }
											} else input
											ZipInputStream(source.buffered()).use { zip ->
												backup.restorePrivateBackup(zip, change, diagnostics) { progress ->
													withContext(Dispatchers.Main.immediate) {
														change.requireRestoreAccess()
														state = PrivateZipDialogState.Running(progress.stage)
														if (progress.stage.countRes != null) counts[progress.stage] = progress
													}
												}
											}.isAllSuccess
										}
									}.getOrDefault(false)
									when {
										stream?.timedOut == true -> R.string.private_zip_timeout
										success -> R.string.restore_report_completed
										else -> R.string.private_zip_failed
									}
								}
								change.requireRestoreAccess()
								state = PrivateZipDialogState.Finished(
									message,
									when {
										message != R.string.restore_report_completed -> diagnostics.writeState.interruptionMessageRes
										diagnostics.skippedPersonalData -> R.string.personal_data_skipped
										else -> null
									},
									legacyRatingsSkipped = diagnostics.skippedLegacyPrivateRatings,
									ratingsSkipped = diagnostics.skippedChapterRatings,
									groupTrackingConflicts = diagnostics.groupTrackingConflicts,
								)
							} catch (e: CancellationException) {
								state = PrivateZipDialogState.Finished(
									if (change.isValid()) R.string.private_zip_cancelled else R.string.private_zip_access_expired,
									diagnostics.writeState.interruptionMessageRes,
								)
								throw e
							} finally {
								BackupOperationTracker.finishIsolated(id)
								if (privateRestoreJob === coroutineContext.job) privateRestoreJob = null
							}
						}
					}
				}
				ExpressiveDialogTextButton(
					text = stringResource(if (running || state == PrivateZipDialogState.Confirm) android.R.string.cancel else android.R.string.ok),
					onClick = ::dismiss,
				)
			}
		}
	}

	private sealed interface PrivateZipDialogState {
		data object Confirm : PrivateZipDialogState
		data class Running(val stage: PrivateRestoreStage) : PrivateZipDialogState
		data object Cancelling : PrivateZipDialogState
		data class Finished(
			val messageRes: Int,
			val partialMessageRes: Int?,
			val legacyRatingsSkipped: Int = 0,
			val ratingsSkipped: Int = 0,
			val groupTrackingConflicts: Int = 0,
		) : PrivateZipDialogState
	}

	private fun closeFeedReview() {
		if (feedPrompt != null || feedReview != null) {
			currentAction = null
			feedPrompt = null
			feedReview = null
		}
	}

	private fun requestFeedReview() {
		if (authentication != null || feedPrompt != null || feedReview != null) return
		val change = beginChange() ?: return
		when (security.protection) {
			PrivateFavouritesProtection.NONE ->
				Toast.makeText(requireContext(), R.string.android_restore_unlock, Toast.LENGTH_LONG).show()
			PrivateFavouritesProtection.PIN, PrivateFavouritesProtection.BIOMETRIC_PIN -> feedPrompt = change
			PrivateFavouritesProtection.BIOMETRIC -> authenticateForSecurityChange {
				if (change.isValid()) feedReview = change
			}
		}
	}

	private val pickPrivatePagesDirLauncher = OpenDocumentTreeHelper(this) {
		val change = pagesChange
		pagesChange = null
		if (it != null && change != null) {
			val owner = viewLifecycleOwner
			owner.lifecycleScope.launch {
				owner.lifecycle.withResumed {
					if (change.isValid()) onPrivatePagesDirectoryPicked(it)
				}
			}
		}
	}
	private var recoveryAccess: PrivateFavouritesSession.Access? = null
	private var recoveryDialog: androidx.appcompat.app.AlertDialog? = null
	private val pickOriginal = OpenDocumentTreeHelper(this, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) { uri ->
		val access = recoveryAccess
		recoveryAccess = null
		if (uri != null && access != null && access.isValid()) reviewOriginal(uri, access)
	}

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	): View? {
		// FragmentManager can restore a former Settings back stack without calling openFragment.
		if (!isPrivateDestination() || !security.isConfigured || !session.Access().isValid()) {
			childFragmentManager.fragments.filterIsInstance<DialogFragment>().forEach { it.dismissNow() }
			if (activity is SettingsActivity) activity?.finish()
			return null
		}
		return ComposeView(requireContext()).apply { installSettings() }
	}

	private fun ComposeView.installSettings() {
		setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
		setContent {
			val access = screenAccess ?: return@setContent
			if (!access.isValid() || !isPrivateDestination()) return@setContent
			MiyorareSettingsTheme("private") {
				zipRequest?.let { (uri, change) -> PrivateZipDialog(uri, change) }
				val prompt = feedPrompt
				val review = feedReview
				if (prompt != null || review != null) {
					val revision by security.revisionFlow.collectAsState()
					androidx.compose.runtime.LaunchedEffect(revision) {
						if ((prompt ?: review)?.isValid() != true) closeFeedReview()
					}
					if (prompt != null && prompt.isValid()) {
						FeedReviewPin(onClose = ::closeFeedReview) { pin, result ->
							viewLifecycleOwner.lifecycleScope.launch {
								val valid = withContext(Dispatchers.Default) { security.verifyPin(pin) }
								if (feedPrompt !== prompt || !prompt.isValid()) return@launch
								result(valid)
								if (valid) {
									feedPrompt = null
									feedReview = prompt
								}
							}
						}
					} else if (review != null && review.isValid()) {
						FeedReviewDialog(database, review, ::closeFeedReview)
					}
				}
				val protection by protectionState.collectAsState()
				val hasPin by hasPinState.collectAsState()
				val held by batches.collectAsState()
				val includeBackup by backupState.collectAsState()
				val allowScreenshots by screenshotsState.collectAsState()
				val discordBehaviour by discordState.collectAsState()
				var notificationDetails by rememberBooleanPref(AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS, false)
				val privateTheme = LocalPrivateSettingsThemeSnapshot.current?.theme ?: appearance.themePreset
				val privatePagesDirectory by privatePagesDirState.collectAsState()
				val downloadsDirectory by downloadsDirState.collectAsState()
				val destinationWarning by showDestinationWarning.collectAsState()
				PrivateFavouritesSettingsScreen(
					protection = protection,
					hasPin = hasPin,
					includeBackup = includeBackup,
					allowScreenshots = allowScreenshots,
					notificationDetails = notificationDetails,
					genericDiscordStatus = discordBehaviour == DiscordPrivateBehaviour.GENERIC,
					privateTheme = privateTheme,
					privatePagesDirectory = privatePagesDirectory,
					downloadsDirectory = downloadsDirectory,
					showDestinationWarning = destinationWarning,
					onThemeClick = { if (canEdit(access)) showThemeChooser() },
					onThemeSelect = { if (canEdit(access)) changePrivateTheme(it) },
					onProtectionClick = { if (canEdit(access)) showProtectionChooser() },
					onChangePin = { if (canEdit(access)) changePin() },
					onLockNow = {
						if (canEdit(access)) {
							session.lock()
							Toast.makeText(requireContext(), R.string.private_favourites_lock_now, Toast.LENGTH_SHORT).show()
						}
					},
					onIncludeBackupChange = { if (canEdit(access)) changeBackupInclusion(it) },
					onRestoreZip = { if (canEdit(access)) choosePrivateZip() },
					recovery = {
						held.forEach { (batch, status) ->
							RestoreQuarantineItem(status) { if (canEdit(access)) recoverBackup(batch) }
						}
					},
					onAllowScreenshotsChange = { if (canEdit(access)) changePrivateScreenshots(it) },
					onNotificationDetailsChange = { if (canEdit(access)) notificationDetails = it },
					onGenericDiscordStatusChange = { show ->
						if (canEdit(access)) {
							settings.discordPrivateBehaviour = if (show) DiscordPrivateBehaviour.GENERIC else DiscordPrivateBehaviour.EMPTY
						}
					},
					onPrivatePagesDirectoryClick = { if (canEdit(access)) launchPrivatePagesDirectoryPicker() },
					onDownloadsDirectoryClick = { if (canEdit(access)) router.showDirectorySelectDialog(FavouriteSpace.PRIVATE) },
					onRecoverNormal = { if (canEdit(access)) pickNormalFolder() },
					onReviewFeed = { if (canEdit(access)) requestFeedReview() },
					onDisablePrivate = { if (canEdit(access)) confirmDisablePrivateFavourites() },
				)
			}
		}
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		bindSession(view, session.Access())
		settings.subscribe(this)
		val app = requireContext().applicationContext
		viewLifecycleOwner.lifecycleScope.launch {
			batches.value = withContext(Dispatchers.IO) {
				RestoreQuarantine.list(app).map { it to it.state() }
			}
		}
	}

	private fun bindSession(view: View, access: PrivateFavouritesSession.Access) {
		screenAccess = access
		viewLifecycleOwner.lifecycleScope.launch {
			access.awaitRevocation()
			if (screenAccess !== access) return@launch
			screenAccess = null
			view.visibility = View.INVISIBLE
			cancelSettingsActions()
			childFragmentManager.fragments.filterIsInstance<DialogFragment>().forEach { it.dismissAllowingStateLoss() }
			// Background expiry is handled by the existing workspace re-authentication flow.
			if (isResumed) activity?.finish()
		}
	}

	private fun recoverBackup(batch: RestoreQuarantine) {
		val change = beginChange() ?: return
		if (security.protection == PrivateFavouritesProtection.NONE) {
			Toast.makeText(requireContext(), R.string.android_restore_unlock, Toast.LENGTH_LONG).show()
			return
		}
		val owner = viewLifecycleOwner
		val app = requireContext().applicationContext
		authenticateForSecurityChange {
			owner.lifecycleScope.launch {
				if (!change.isValid()) return@launch
				val (success, states) = withContext(Dispatchers.IO) {
					val ok = batch.recover(app, database, security, change::isValid)
					ok to batches.value.map { it.first to it.first.state() }
				}
				if (!change.isValid()) return@launch
				batches.value = states
				if (!success) Toast.makeText(app, R.string.android_restore_failed, Toast.LENGTH_LONG).show()
			}
		}
	}

	private fun pickNormalFolder() {
		val access = session.Access()
		if (!security.isConfigured || security.protection == PrivateFavouritesProtection.NONE || !access.isValid()) {
			Toast.makeText(requireContext(), R.string.android_restore_unlock, Toast.LENGTH_LONG).show()
			return
		}
		recoveryAccess = access
		if (!pickOriginal.tryLaunch(null)) {
			recoveryAccess = null
			Toast.makeText(requireContext(), R.string.operation_not_supported, Toast.LENGTH_LONG).show()
		}
	}

	private fun reviewOriginal(uri: Uri, access: PrivateFavouritesSession.Access) {
		val owner = viewLifecycleOwner
		val app = requireContext().applicationContext
		fun authorized() = access.isValid() && security.isConfigured &&
			security.protection != PrivateFavouritesProtection.NONE && owner.lifecycle.currentState == Lifecycle.State.RESUMED
		owner.lifecycleScope.launch {
			val review = withContext(Dispatchers.IO) {
				if (uri.authority == "com.android.externalstorage.documents") {
					uri.resolveFile(app)?.let { folderRecovery.review(it) }
				} else null
			}
			owner.lifecycle.withResumed {
				if (!authorized()) return@withResumed
				if (review == null) {
					Toast.makeText(app, R.string.normal_recovery_failed, Toast.LENGTH_LONG).show()
					return@withResumed
				}
				recoveryDialog = buildAlertDialog(requireContext(), isCentered = true) {
					setTitle(R.string.normal_recovery_title)
					setMessage(getString(R.string.normal_recovery_confirm, review.folder.path, review.title, review.source, review.count))
					setNegativeButton(android.R.string.cancel, null)
					setPositiveButton(R.string.normal_recovery_accept) { _, _ ->
						if (authorized()) authenticateForSecurityChange {
							owner.lifecycleScope.launch {
								owner.lifecycle.withResumed { }
								val ok = folderRecovery.confirm(review, ::authorized)
								if (authorized()) Toast.makeText(app, if (ok) R.string.normal_recovery_done else R.string.normal_recovery_failed, Toast.LENGTH_LONG).show()
							}
						}
					}
				}.also { dialog ->
					dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
					dialog.show()
					owner.lifecycleScope.launch {
						access.awaitRevocation()
						dialog.dismiss()
					}.let { job -> dialog.setOnDismissListener { job.cancel() } }
				}
			}
		}
	}

	override fun onPause() {
		closePrivateZip()
		closeFeedReview()
		recoveryDialog?.dismiss()
		recoveryDialog = null
		super.onPause()
	}

	override fun onStop() {
		stoppedAt = SystemClock.elapsedRealtime()
		super.onStop()
	}

	override fun onResume() {
		super.onResume()
		// NONE keeps the workspace open, but a pending confirmation still has a time limit.
		if (!PrivateFavouritesSession.isFreshUnlock(true, stoppedAt, SystemClock.elapsedRealtime())) {
			cancelSettingsActions()
		}
		stoppedAt = null
		val root = view ?: return
		val access = screenAccess?.takeIf { it.isValid() } ?: session.Access()
		if (!isPrivateDestination() || !security.isConfigured || !access.isValid()) {
			root.visibility = View.INVISIBLE
			return
		}
		if (access !== screenAccess) bindSession(root, access)
		root.visibility = View.VISIBLE
		refreshState()
		refreshDownloadsDirectory()
	}

	override fun onDestroyView() {
		screenAccess = null
		cancelSettingsActions()
		recoveryAccess = null
		settings.unsubscribe(this)
		downloadsRefreshJob?.cancel()
		super.onDestroyView()
	}

	override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
		if (key == null || key == AppSettings.KEY_DISCORD_PRIVATE_BEHAVIOUR) {
			discordState.value = settings.discordPrivateBehaviour
		}
		when (key) {
			null, AppSettings.KEY_LOCAL_STORAGE, DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT ->
				refreshDownloadsDirectory()
		}
	}

	private fun refreshDownloadsDirectory() {
		val owner = viewLifecycleOwnerLiveData.value ?: return
		downloadsRefreshJob?.cancel()
		downloadsRefreshJob = owner.lifecycleScope.launch {
			val (root, availability, warning) = withContext(Dispatchers.IO) {
				val directory = destinationStore.effectiveRoot(FavouriteSpace.PRIVATE)
				val normalRoot = destinationStore.effectiveRoot(FavouriteSpace.NORMAL)
				Triple(directory, downloadDestinationAvailability(directory), downloadDestinationsShareOrNest(normalRoot, directory))
			}
			showDestinationWarning.value = warning
			downloadsDirState.value = when (availability) {
				DownloadDestinationAvailability.AVAILABLE ->
					storageManager.getDirectoryDisplayName(checkNotNull(root), isFullPath = true)
				DownloadDestinationAvailability.UNAVAILABLE -> if (root == null) {
					getString(R.string.not_available)
				} else {
					getString(R.string.download_destination_summary_unavailable, root.path)
				}
				DownloadDestinationAvailability.READ_ONLY ->
					getString(R.string.download_destination_read_only, checkNotNull(root).path)
			}
		}
	}

	private fun refreshState() {
		protectionState.value = security.protection
		hasPinState.value = security.hasPin
		backupState.value = security.includePrivateInBackup
		screenshotsState.value = security.allowPrivateScreenshots
		discordState.value = settings.discordPrivateBehaviour
		val privatePagesDir = pageSaveDestinationStore.getDirectory(FavouriteSpace.PRIVATE)
		privatePagesDirState.value = privatePagesDir?.uri?.resolveFile(requireContext())?.path
			?: privatePagesDir?.uri?.toString()
	}

	private fun onPrivatePagesDirectoryPicked(uri: Uri) {
		storageManager.takePermissions(uri)
		val directory = DocumentFile.fromTreeUri(requireContext(), uri)
			?.takeIf { it.isDirectory && it.canWrite() }
		if (directory == null) {
			Toast.makeText(requireContext(), R.string.operation_not_supported, Toast.LENGTH_SHORT).show()
			return
		}
		pageSaveDestinationStore.setDirectory(FavouriteSpace.PRIVATE, directory.uri)
		refreshState()
	}

	private fun launchPrivatePagesDirectoryPicker() {
		val current = pageSaveDestinationStore.getDirectory(FavouriteSpace.PRIVATE)?.uri
		pagesChange = beginChange() ?: return
		if (!pickPrivatePagesDirLauncher.tryLaunch(current)) {
			pagesChange = null
			Toast.makeText(requireContext(), R.string.operation_not_supported, Toast.LENGTH_SHORT).show()
		}
	}

	private fun showThemeChooser() {
		val access = screenAccess
		val values = PrivateFavouritesThemePreset.entries.toTypedArray()
		val labels = values.map { getString(it.titleResId) }.toTypedArray()
		val checked = values.indexOf(appearance.themePreset).coerceAtLeast(0)
		buildAlertDialog(requireContext(), isCentered = true) {
			setTitle(R.string.private_favourites_theme_title)
			setSingleChoiceItems(labels, checked) { dialog, which ->
				dialog.dismiss()
				if (canEdit(access)) changePrivateTheme(values[which])
			}
			setNegativeButton(android.R.string.cancel, null)
		}.showSettingsDialog()
	}

	private fun Dialog.showSettingsDialog() {
		window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
		settingsDialog = this
		show()
	}

	private fun changePrivateTheme(theme: PrivateFavouritesThemePreset) {
		appearance.themePreset = theme
	}

	private fun showProtectionChooser() {
		val change = beginChange() ?: return
		val modes = arrayOf(
			PrivateFavouritesProtection.BIOMETRIC,
			PrivateFavouritesProtection.BIOMETRIC_PIN,
			PrivateFavouritesProtection.PIN,
			PrivateFavouritesProtection.NONE,
		)
		val labels = arrayOf(
			getString(R.string.private_favourites_security_biometric),
			getString(R.string.private_favourites_security_biometric_pin),
			getString(R.string.private_favourites_security_pin),
			getString(R.string.private_favourites_security_none),
		)
		val checked = modes.indexOf(security.protection).coerceAtLeast(0)
		buildAlertDialog(requireContext(), isCentered = true) {
			setTitle(R.string.private_favourites_security)
			setSingleChoiceItems(labels, checked) { dialog, which ->
				dialog.dismiss()
				if (change.isValid()) applyProtection(modes[which], change)
			}
			setNegativeButton(android.R.string.cancel, null)
		}.showSettingsDialog()
	}

	private fun applyProtection(mode: PrivateFavouritesProtection, change: PrivateFavouritesSecurityStore.Change) {
		when (mode) {
			PrivateFavouritesProtection.NONE -> confirmDisableProtection(change)
			PrivateFavouritesProtection.PIN -> setupPinFor(mode, change)
			PrivateFavouritesProtection.BIOMETRIC -> {
				authenticateForSecurityChange {
					restoreIsolationAndProtect(change, mode)
				}
			}
			PrivateFavouritesProtection.BIOMETRIC_PIN -> {
				authenticateForSecurityChange {
					if (change.isValid()) setupPinFor(mode, change)
				}
			}
		}
	}

	private fun confirmDisableProtection(change: PrivateFavouritesSecurityStore.Change) {
		buildAlertDialog(requireContext(), isCentered = true) {
			setTitle(R.string.private_favourites_security_disable_title)
			setMessage(R.string.private_favourites_security_disable_message)
			setPositiveButton(android.R.string.ok) { _, _ ->
				if (!change.protection(PrivateFavouritesProtection.NONE)) return@setPositiveButton
				session.unlock()
				refreshState()
			}
			setNegativeButton(android.R.string.cancel, null)
		}.showSettingsDialog()
	}

	private fun confirmDisablePrivateFavourites() {
		val change = beginChange() ?: return
		buildAlertDialog(requireContext(), isCentered = true) {
			setTitle(R.string.private_favourites_disable_all_title)
			setMessage(R.string.private_favourites_disable_all_message)
			setPositiveButton(R.string.private_favourites_disable_keep_private) { _, _ ->
				disableAllPrivateSecurity(DisablePrivateFavouritesDestination.KEEP_PRIVATE, change)
			}
			setNeutralButton(R.string.private_favourites_disable_move_normal) { _, _ ->
				disableAllPrivateSecurity(DisablePrivateFavouritesDestination.MOVE_TO_NORMAL, change)
			}
			setNegativeButton(android.R.string.cancel, null)
		}.showSettingsDialog()
	}

	private fun disableAllPrivateSecurity(
		destination: DisablePrivateFavouritesDestination,
		change: PrivateFavouritesSecurityStore.Change,
	) {
		if (!change.isValid()) return
		val access = screenAccess
		val owner = viewLifecycleOwner
		owner.lifecycleScope.launch {
			val result = runCatchingCancellable {
				disablePrivateFavouritesUseCase(destination, change)
			}
			if (!canEdit(access)) return@launch
			if (result.isSuccess) {
				refreshState()
				val message = when (destination) {
					DisablePrivateFavouritesDestination.KEEP_PRIVATE ->
						R.string.private_favourites_disable_keep_done
					DisablePrivateFavouritesDestination.MOVE_TO_NORMAL ->
						R.string.private_favourites_disable_move_done
				}
				Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
			} else {
				Toast.makeText(
					requireContext(),
					R.string.private_favourites_disable_all_failed,
					Toast.LENGTH_LONG,
				).show()
			}
		}
	}

	private fun changePin() {
		val change = beginChange() ?: return
		val mode = when (security.protection) {
			PrivateFavouritesProtection.BIOMETRIC_PIN -> PrivateFavouritesProtection.BIOMETRIC_PIN
			PrivateFavouritesProtection.PIN -> PrivateFavouritesProtection.PIN
			else -> return
		}
		setupPinFor(mode, change)
	}

	private fun setupPinFor(mode: PrivateFavouritesProtection, change: PrivateFavouritesSecurityStore.Change) {
		settingsDialog = showPinSetupDialog(
			activity = requireActivity(),
			onPinConfirmed = { pin -> restoreIsolationAndProtect(change, mode, pin) },
		)
	}

	/** Re-enabling an authentication method must also restore the app-wide Private isolation boundary. */
	private fun restoreIsolationAndProtect(
		change: PrivateFavouritesSecurityStore.Change,
		mode: PrivateFavouritesProtection,
		pin: String? = null,
	) {
		if (!change.isValid()) return
		viewLifecycleOwner.lifecycleScope.launch {
			PrivateFavouritesIsolation.withSearchVisibilityTransaction(database) {
				if (!change.isValid()) throw CancellationException()
				PrivateFavouritesIsolation.setDisabledInCurrentTransaction(database, disabled = false)
				if (!change.isValid()) throw CancellationException()
			}
			if (change.protection(mode, pin)) session.lock()
		}
	}

	private fun changePrivateScreenshots(allow: Boolean) {
		val change = beginChange() ?: return
		if (!allow || security.privateScreenshotWarningAcknowledged) {
			if (change.screenshots(allow)) refreshState()
			return
		}
		buildAlertDialog(requireContext(), isCentered = true) {
			setTitle(R.string.private_favourites_screenshot_warning_title)
			setMessage(R.string.private_favourites_screenshot_warning_message)
			setPositiveButton(R.string.private_favourites_screenshot_allow_button) { _, _ ->
				if (change.screenshots(true)) refreshState()
			}
			setNegativeButton(android.R.string.cancel, null)
		}.showSettingsDialog()
	}

	private fun changeBackupInclusion(include: Boolean) {
		val change = beginChange() ?: return
		if (!include) {
			if (change.backup(false)) refreshState()
			return
		}
		buildAlertDialog(requireContext(), isCentered = true) {
			setTitle(R.string.private_favourites_backup_title)
			setMessage(R.string.private_favourites_include_backup_warning)
			setPositiveButton(android.R.string.ok) { _, _ ->
				if (change.backup(true)) refreshState()
			}
			setNegativeButton(android.R.string.cancel, null)
		}.showSettingsDialog()
	}

	private fun authenticateForSecurityChange(onSuccess: () -> Unit) {
		val access = screenAccess
		val owner = viewLifecycleOwner
		if (authentication != null || !canEdit(access)) return
		if (!isAuthenticationSupported()) {
			Toast.makeText(requireContext(), R.string.private_favourites_security_unavailable, Toast.LENGTH_LONG).show()
			return
		}
		val executor = ContextCompat.getMainExecutor(requireContext())
		lateinit var prompt: BiometricPrompt
		prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
			override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
				if (authentication !== prompt) return
				authentication = null
				owner.lifecycleScope.launch {
					owner.lifecycle.withResumed { if (canEdit(access)) onSuccess() }
				}
			}

			override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
				if (authentication === prompt) authentication = null
			}
		})
		val info = BiometricPrompt.PromptInfo.Builder()
			.setTitle(getString(R.string.private_favourites))
			.setSubtitle(getString(R.string.private_favourites_security_summary))
			.setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
			.setConfirmationRequired(false)
			.build()
		authentication = prompt
		prompt.authenticate(info)
	}

	private fun isAuthenticationSupported(): Boolean =
		BiometricManager.from(requireContext()).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) ==
			BiometricManager.BIOMETRIC_SUCCESS
}

@Composable
internal fun RestoreQuarantineItem(status: RestoreQuarantine.State, onRecover: () -> Unit) {
	val sanctuary = rememberPrivateSanctuary(LocalPrivateSettingsThemeSnapshot.current)
	val action = status == RestoreQuarantine.State.AVAILABLE || status == RestoreQuarantine.State.HELD
	val message = when (status) {
		RestoreQuarantine.State.INCOMPLETE -> R.string.android_restore_incomplete
		RestoreQuarantine.State.HELD -> R.string.android_restore_held
		RestoreQuarantine.State.AVAILABLE -> R.string.android_restore_available
		RestoreQuarantine.State.NORMAL_ONLY -> R.string.android_restore_normal
		RestoreQuarantine.State.RECOVERED -> R.string.android_restore_recovered
	}
	Spacer(Modifier.height(8.dp))
	SettingsGroup {
		item { pos ->
			SettingsItem(
				title = stringResource(R.string.android_restore_title),
				subtitle = stringResource(message) + "\n" + stringResource(R.string.android_restore_retention),
				shape = pos.shape,
				surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
			)
		}
		if (action) {
			item { pos ->
				SettingsItem(
					title = stringResource(R.string.android_restore_action),
					subtitle = stringResource(R.string.android_restore_scope),
					shape = pos.shape,
					surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
					onClick = onRecover,
				)
			}
		}
	}
}

@Composable
internal fun PrivateFavouritesSettingsScreen(
	protection: PrivateFavouritesProtection,
	hasPin: Boolean,
	includeBackup: Boolean,
	allowScreenshots: Boolean,
	notificationDetails: Boolean,
	genericDiscordStatus: Boolean,
	privateTheme: PrivateFavouritesThemePreset,
	privatePagesDirectory: String?,
	downloadsDirectory: String?,
	onThemeClick: () -> Unit,
	onThemeSelect: (PrivateFavouritesThemePreset) -> Unit,
	onProtectionClick: () -> Unit,
	onChangePin: () -> Unit,
	onLockNow: () -> Unit,
	onIncludeBackupChange: (Boolean) -> Unit,
	onAllowScreenshotsChange: (Boolean) -> Unit,
	onNotificationDetailsChange: (Boolean) -> Unit,
	onGenericDiscordStatusChange: (Boolean) -> Unit,
	onPrivatePagesDirectoryClick: () -> Unit,
	onDownloadsDirectoryClick: () -> Unit,
	onDisablePrivate: () -> Unit,
	onRecoverNormal: () -> Unit,
	onReviewFeed: () -> Unit = {},
	onRestoreZip: () -> Unit = {},
	showDestinationWarning: Boolean = false,
	recovery: @Composable () -> Unit = {},
) {
	val sanctuary = rememberPrivateSanctuary(LocalPrivateSettingsThemeSnapshot.current)
	val protectionTitle = when (protection) {
		PrivateFavouritesProtection.NONE -> stringResource(R.string.private_favourites_security_none)
		PrivateFavouritesProtection.PIN -> stringResource(R.string.private_favourites_security_pin)
		PrivateFavouritesProtection.BIOMETRIC -> stringResource(R.string.private_favourites_security_biometric)
		PrivateFavouritesProtection.BIOMETRIC_PIN -> stringResource(R.string.private_favourites_security_biometric_pin)
	}
	SettingsScaffold {
		item {
			SettingsGroup(title = stringResource(R.string.private_favourites_appearance_group), headingDecoration = sanctuary != null) {
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.private_favourites_theme_title),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.APPEARANCE),
						iconColors = sanctuary?.iconColors(SanctuaryRole.APPEARANCE),
						subtitle = stringResource(privateTheme.titleResId),
						icon = R.drawable.ic_palette,
						shape = pos.shape,
						onClick = onThemeClick,
					)
				}
				item {
					PrivateThemePreviewStrip(selected = privateTheme, onSelect = onThemeSelect, sanctuary = sanctuary != null)
				}
			}
		}
		item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
		item {
			SettingsGroup(title = stringResource(R.string.private_favourites_security_group), headingDecoration = sanctuary != null) {
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.private_favourites_security),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.PROTECTION),
						iconColors = sanctuary?.iconColors(SanctuaryRole.PROTECTION),
						subtitle = protectionTitle,
						icon = R.drawable.ic_lock,
						shape = pos.shape,
						onClick = onProtectionClick,
					)
				}
				if (protection == PrivateFavouritesProtection.PIN || protection == PrivateFavouritesProtection.BIOMETRIC_PIN) {
					item { pos ->
						SettingsItem(
							title = stringResource(R.string.private_favourites_change_pin),
							surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
							iconColors = sanctuary?.iconColors(SanctuaryRole.STANDARD),
							subtitle = stringResource(R.string.private_favourites_change_pin_summary),
							icon = R.drawable.ic_lock,
							shape = pos.shape,
							enabled = hasPin,
							onClick = onChangePin,
						)
					}
				}
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.private_favourites_lock_now),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.ACCENTED_STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.ACCENTED_STANDARD),
						subtitle = stringResource(R.string.private_favourites_lock_now_summary),
						icon = R.drawable.ic_lock,
						shape = pos.shape,
						onClick = onLockNow,
					)
				}
			}
		}
		item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
		item {
			SettingsGroup(title = stringResource(R.string.private_favourites_privacy_group), headingDecoration = sanctuary != null) {
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.feed_review_title),
						subtitle = stringResource(R.string.feed_review_summary),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.STANDARD),
						icon = R.drawable.ic_lock,
						shape = pos.shape,
						onClick = onReviewFeed,
					)
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.private_favourites_allow_screenshots),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.ACCENTED_STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.ACCENTED_STANDARD),
						subtitle = stringResource(R.string.private_favourites_allow_screenshots_summary),
						checked = allowScreenshots,
						onCheckedChange = onAllowScreenshotsChange,
						icon = R.drawable.ic_lock,
						shape = pos.shape,
					)
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.private_download_notification_details),
						subtitle = stringResource(R.string.private_download_notification_details_summary),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.ACCENTED_STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.ACCENTED_STANDARD),
						checked = notificationDetails,
						onCheckedChange = onNotificationDetailsChange,
						icon = R.drawable.ic_notification,
						shape = pos.shape,
					)
				}
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.discord_private_behaviour),
						subtitle = stringResource(R.string.discord_private_behaviour_summary),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.ACCENTED_STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.ACCENTED_STANDARD),
						checked = genericDiscordStatus,
						onCheckedChange = onGenericDiscordStatusChange,
						icon = R.drawable.ic_discord,
						shape = pos.shape,
					)
				}
			}
		}
		item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
		item {
			SettingsGroup(title = stringResource(R.string.private_favourites_saved_pages_group), headingDecoration = sanctuary != null) {
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.private_favourites_saved_pages_directory),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.STANDARD),
						subtitle = privatePagesDirectory
							?: stringResource(R.string.private_favourites_saved_pages_unset),
						icon = R.drawable.ic_download,
						shape = pos.shape,
						onClick = onPrivatePagesDirectoryClick,
					)
				}
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.manga_save_location),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.STANDARD),
						subtitle = downloadsDirectory,
						icon = R.drawable.ic_storage,
						shape = pos.shape,
						onClick = onDownloadsDirectoryClick,
					)
				}
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.normal_recovery_title),
						subtitle = stringResource(R.string.normal_recovery_summary),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.STANDARD),
						icon = R.drawable.ic_storage,
						shape = pos.shape,
						onClick = onRecoverNormal,
					)
				}
				if (showDestinationWarning) {
					item {
						PlainInfoSettingsItem(
							text = stringResource(R.string.download_destination_detection_warning),
							icon = R.drawable.ic_alert_outline,
						)
					}
				}
			}
		}
		item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
		item {
			SettingsGroup(title = stringResource(R.string.private_favourites_backup_group), headingDecoration = sanctuary != null) {
				item { pos ->
					SwitchSettingsItem(
						title = stringResource(R.string.private_favourites_include_backup),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.STANDARD),
						subtitle = stringResource(R.string.private_favourites_include_backup_summary),
						checked = includeBackup,
						onCheckedChange = onIncludeBackupChange,
						icon = R.drawable.ic_download,
						shape = pos.shape,
					)
				}
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.private_favourites_restore),
						subtitle = stringResource(R.string.private_favourites_restore_summary),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.STANDARD),
						iconColors = sanctuary?.iconColors(SanctuaryRole.STANDARD),
						icon = R.drawable.ic_backup_restore,
						shape = pos.shape,
						onClick = onRestoreZip,
					)
				}
			}
		}
		item { Column { recovery() } }
		item { Spacer(Modifier.height(8.dp).fillMaxWidth()) }
		item {
			SettingsGroup(title = stringResource(R.string.private_favourites_disable_group), headingDecoration = sanctuary != null) {
				item { pos ->
					SettingsItem(
						title = stringResource(R.string.private_favourites_disable_all),
						surfaceOverride = sanctuary?.surface(SanctuaryRole.DESTRUCTIVE),
						iconColors = sanctuary?.iconColors(SanctuaryRole.DESTRUCTIVE),
						subtitle = stringResource(R.string.private_favourites_disable_all_summary),
						icon = R.drawable.ic_delete_all,
						shape = pos.shape,
						onClick = onDisablePrivate,
					)
				}
			}
		}
	}
}

@Composable
private fun PrivateThemePreviewStrip(
	selected: PrivateFavouritesThemePreset,
	onSelect: (PrivateFavouritesThemePreset) -> Unit,
	sanctuary: Boolean = false,
) {
	Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
		Text(
			text = stringResource(R.string.private_favourites_theme_preview),
			style = MaterialTheme.typography.labelLarge,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
			modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
		)
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.horizontalScroll(rememberScrollState())
				.padding(horizontal = 12.dp, vertical = 6.dp),
		) {
			PrivateFavouritesThemePreset.entries.forEach { theme ->
				val spec = PrivateFavouritesVisualResolver.resolve(theme)
				val shape = RoundedCornerShape(16.dp)
				val selectedColor = spec?.let { Color(it.primary) } ?: MaterialTheme.colorScheme.primary
				Column(
					horizontalAlignment = Alignment.CenterHorizontally,
					modifier = Modifier
						.width(100.dp)
						.padding(horizontal = 4.dp)
						.let { if (sanctuary) it.selectable(selected = theme == selected, role = Role.RadioButton) { onSelect(theme) } else it.clickable { onSelect(theme) } },
				) {
					Box(
						contentAlignment = Alignment.Center,
						modifier = Modifier
							.size(width = 92.dp, height = 56.dp)
							.clip(shape)
							.background(MaterialTheme.colorScheme.surfaceContainerHigh)
							.border(
								width = if (theme == selected) 2.dp else 1.dp,
								color = if (theme == selected) selectedColor else Color.White.copy(alpha = 0.18f),
								shape = shape,
							),
					) {
						if (spec == null) {
							Box(
								modifier = Modifier
									.fillMaxSize()
									.background(
										Brush.linearGradient(
											listOf(
												MaterialTheme.colorScheme.surfaceContainerHigh,
												MaterialTheme.colorScheme.primary.copy(alpha = 0.42f),
												MaterialTheme.colorScheme.surface,
											),
										),
									),
							)
							Text(
								text = "Normal",
								style = MaterialTheme.typography.labelSmall,
								color = MaterialTheme.colorScheme.onSurface,
							)
						} else {
							Image(
								painter = painterResource(spec.artworkRes),
								contentDescription = null,
								contentScale = ContentScale.Crop,
								modifier = Modifier.fillMaxSize(),
							)
						}
						if (sanctuary && theme == selected) {
							Icon(painterResource(R.drawable.ic_check), contentDescription = null,
								tint = MaterialTheme.colorScheme.onSurface,
								modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp)
									.background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp)))
						}
					}
					Text(
						text = stringResource(theme.titleResId),
						style = MaterialTheme.typography.labelSmall,
						color = if (sanctuary) MaterialTheme.colorScheme.onSurface else Color.Unspecified,
						maxLines = if (sanctuary) Int.MAX_VALUE else 1,
						overflow = TextOverflow.Ellipsis,
						modifier = Modifier.padding(top = 5.dp),
					)
				}
			}
		}
	}
}
