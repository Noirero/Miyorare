package org.koitharu.kotatsu.settings.work

import android.content.Context
import android.content.SharedPreferences
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.backup.local.ui.periodical.PeriodicalBackupWorker
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import org.koitharu.kotatsu.extensions.install.ExtensionUpdateWorker
import org.koitharu.kotatsu.kotatsu.runtime.KotatsuRuntimePreferences
import org.koitharu.kotatsu.kotatsu.runtime.KotatsuRuntimeUpdateWorker
import org.koitharu.kotatsu.lnreader.LnPluginManager
import org.koitharu.kotatsu.suggestions.ui.SuggestionsWorker
import org.koitharu.kotatsu.sync.data.SyncSettings
import org.koitharu.kotatsu.sync.work.SyncWorker
import org.koitharu.kotatsu.tracker.work.TrackWorker
import org.koitharu.kotatsu.tsuki.MiyorareSourcePackUpdateWorker
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WorkScheduleManager @Inject constructor(
	private val settings: AppSettings,
	private val syncSettings: SyncSettings,
	private val workManager: WorkManager,
	private val suggestionScheduler: SuggestionsWorker.Scheduler,
	private val trackerScheduler: TrackWorker.Scheduler,
	private val backupScheduler: PeriodicalBackupWorker.Scheduler,
	private val syncScheduler: SyncWorker.Scheduler,
	private val extensionUpdateScheduler: ExtensionUpdateWorker.Scheduler,
	private val sourcePackUpdateScheduler: MiyorareSourcePackUpdateWorker.Scheduler,
	private val kotatsuRuntimeUpdateScheduler: KotatsuRuntimeUpdateWorker.Scheduler,
	private val kotatsuRuntimePreferences: KotatsuRuntimePreferences,
	@ApplicationContext private val context: Context,
) : SharedPreferences.OnSharedPreferenceChangeListener {

	private val initialWork = InitialWorkSchedule(::enqueueInitialWork)

	val isKotatsuRuntimeAutoUpdateEnabled: Boolean
		get() = kotatsuRuntimePreferences.isAutoUpdateEnabled

	override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
		if (!initialWork.started) {
			// The two keys are committed together. Verify the install ID as well as the flag.
			// Initial scheduling will read the latest settings, including restored preferences.
			if (key == AppSettings.KEY_ONBOARDING_COMPLETED || key == AppSettings.KEY_ONBOARDING_INSTALL_ID) {
				initialWork.onboardingChanged(settings.isOnboardingCompleted)
			}
			return
		}
		when (key) {
			AppSettings.KEY_TRACKER_ENABLED,
			AppSettings.KEY_TRACKER_FREQUENCY,
			AppSettings.KEY_TRACKER_WIFI_ONLY -> updateWorker(
				scheduler = trackerScheduler,
				isEnabled = settings.isTrackerEnabled,
				force = key != AppSettings.KEY_TRACKER_ENABLED,
			)

			AppSettings.KEY_SUGGESTIONS,
			AppSettings.KEY_SUGGESTIONS_WIFI_ONLY -> updateWorker(
				scheduler = suggestionScheduler,
				isEnabled = settings.isSuggestionsEnabled,
				force = key != AppSettings.KEY_SUGGESTIONS,
			)

			AppSettings.KEY_BACKUP_PERIODICAL_ENABLED,
			AppSettings.KEY_BACKUP_PERIODICAL_FREQ,
			AppSettings.KEY_BACKUP_PERIODICAL_OUTPUT -> updateWorker(
				scheduler = backupScheduler,
				isEnabled = settings.isPeriodicalBackupEnabled && settings.periodicalBackupDirectory != null,
				force = key != AppSettings.KEY_BACKUP_PERIODICAL_ENABLED,
			)

			AppSettings.KEY_AUTO_UPDATE_EXTENSIONS,
			AppSettings.KEY_SHIZUKU_INSTALLER,
			AppSettings.KEY_EXTENSION_UPDATE_NOTIFICATIONS,
			AppSettings.KEY_PRIVATE_INSTALLER -> {
				val extensionEnabled = isExtensionUpdateWorkerNeeded()
				updateWorker(extensionUpdateScheduler, extensionEnabled, force = false)
				if (extensionEnabled) {
					processLifecycleScope.launch(Dispatchers.Default) {
						extensionUpdateScheduler.startNow()
					}
				}

				// Official Source Packs are internal JARs and do not depend on Package Installer or
				// Shizuku. They follow the user's existing extension auto-update/notification policy.
				val sourcePackEnabled = isSourcePackUpdateWorkerNeeded()
				updateWorker(sourcePackUpdateScheduler, sourcePackEnabled, force = false)
				if (sourcePackEnabled) {
					processLifecycleScope.launch(Dispatchers.Default) {
						sourcePackUpdateScheduler.startNow()
					}
				}
			}
		}
	}

	fun setKotatsuRuntimeAutoUpdatesEnabled(enabled: Boolean) {
		if (kotatsuRuntimePreferences.isAutoUpdateEnabled == enabled) return
		kotatsuRuntimePreferences.isAutoUpdateEnabled = enabled
		updateWorker(kotatsuRuntimeUpdateScheduler, enabled, force = false)
		if (enabled) {
			processLifecycleScope.launch(Dispatchers.Default) {
				kotatsuRuntimeUpdateScheduler.startNow()
			}
		}
	}

	fun init() {
		// Subscribe first so completion cannot fall between the initial check and registration.
		settings.subscribe(this)
		val freshInstall = runCatching {
			val info = context.packageManager.getPackageInfo(context.packageName, 0)
			info.firstInstallTime == info.lastUpdateTime
		}.getOrDefault(false)
		initialWork.initialize(freshInstall) { settings.isOnboardingCompleted }
	}

	private fun enqueueInitialWork() {
		processLifecycleScope.launch(Dispatchers.Default) {
			updateWorkerImpl(trackerScheduler, settings.isTrackerEnabled, true)
			updateWorkerImpl(suggestionScheduler, settings.isSuggestionsEnabled, true)
			updateWorkerImpl(
				scheduler = backupScheduler,
				isEnabled = settings.isPeriodicalBackupEnabled && settings.periodicalBackupDirectory != null,
				force = false,
			)
			// Sync metadata can outlive the Google grant. Only schedule work when both still agree.
			val syncAccountReady = syncScheduler.isAccountReady()
			updateWorkerImpl(
				scheduler = syncScheduler,
				isEnabled = syncAccountReady && syncSettings.intervalMinutes > 0,
				force = false,
			)
			val extensionUpdatesEnabled = isExtensionUpdateWorkerNeeded()
			updateWorkerImpl(extensionUpdateScheduler, extensionUpdatesEnabled, force = false)
			if (extensionUpdatesEnabled) {
				extensionUpdateScheduler.startNow()
			}

			val sourcePackUpdatesEnabled = isSourcePackUpdateWorkerNeeded()
			updateWorkerImpl(sourcePackUpdateScheduler, sourcePackUpdatesEnabled, force = false)
			if (sourcePackUpdatesEnabled) {
				sourcePackUpdateScheduler.startNow()
			}

			val runtimeUpdatesEnabled = kotatsuRuntimePreferences.isAutoUpdateEnabled
			updateWorkerImpl(kotatsuRuntimeUpdateScheduler, runtimeUpdatesEnabled, force = false)
			if (runtimeUpdatesEnabled) {
				kotatsuRuntimeUpdateScheduler.startNow()
			}

			if (syncAccountReady && syncSettings.isSyncOnStart) {
				SyncWorker.enqueueManual(workManager)
			}
		}
	}

	// The worker checks for updates when either auto-install (Shizuku) or the update notification
	// is turned on — either one needs the periodic repo check to run. Installed novel plugins need it
	// unconditionally: updating them is just writing a file, so there is nothing to opt into.
	private fun isExtensionUpdateWorkerNeeded(): Boolean =
		settings.isPrivateInstallEnabled ||
			(settings.isAutoUpdateExtensionsEnabled && settings.isShizukuInstallerEnabled) ||
			settings.isExtensionUpdateNotificationsEnabled ||
			LnPluginManager.hasInstalledPlugins(context)

	// Official Miyorare Source Packs are installed into app-private storage, so they can safely use
	// the same user policy without requiring Shizuku or Android Package Installer confirmation.
	private fun isSourcePackUpdateWorkerNeeded(): Boolean =
		settings.isAutoUpdateExtensionsEnabled || settings.isExtensionUpdateNotificationsEnabled

	private fun updateWorker(scheduler: PeriodicWorkScheduler, isEnabled: Boolean, force: Boolean) {
		processLifecycleScope.launch(Dispatchers.Default) {
			updateWorkerImpl(scheduler, isEnabled, force)
		}
	}

	private suspend fun updateWorkerImpl(scheduler: PeriodicWorkScheduler, isEnabled: Boolean, force: Boolean) {
		if (force || scheduler.isScheduled() != isEnabled) {
			if (isEnabled) {
				scheduler.schedule()
			} else {
				scheduler.unschedule()
			}
		}
	}
}
