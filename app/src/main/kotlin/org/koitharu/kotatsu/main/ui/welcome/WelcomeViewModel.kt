package org.koitharu.kotatsu.main.ui.welcome

import android.content.Intent
import android.net.Uri
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import org.koitharu.kotatsu.backup.BackupOperationTracker
import org.koitharu.kotatsu.backup.MihonBackupManager
import org.koitharu.kotatsu.backup.MihonBackupManager.RestoreReport
import org.koitharu.kotatsu.backup.RestoreWriteState
import org.koitharu.kotatsu.core.prefs.ColorScheme
import org.koitharu.kotatsu.core.prefs.MiyorareAdaptivePalette
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.sync.data.GoogleDriveAuth
import org.koitharu.kotatsu.sync.domain.GoogleDriveSyncRepository
import org.koitharu.kotatsu.sync.work.SyncWorker
import javax.inject.Inject

data class RestoreBackupResult(
	val report: RestoreReport?,
	val error: Throwable?,
	val interruptionMessageRes: Int? = null,
)

@HiltViewModel
class WelcomeViewModel @Inject constructor(
	private val settings: AppSettings,
	private val storageManager: LocalStorageManager,
	private val backupManager: MihonBackupManager,
	private val googleDriveAuth: GoogleDriveAuth,
	private val syncRepository: GoogleDriveSyncRepository,
	private val syncScheduler: SyncWorker.Scheduler,
) : BaseViewModel() {

	val selectedTheme = MutableStateFlow(settings.theme)
	val selectedColorScheme = MutableStateFlow(settings.colorScheme)
	val selectedDesignStyle = MutableStateFlow(settings.miyorareDesignStyle)
	val selectedThemePreset = MutableStateFlow(settings.miyorareThemePreset)
	val selectedPaletteSource = MutableStateFlow(settings.miyorareModernPaletteSource)
	val customAccent: String get() = settings.miyorareCustomAccent
	val customAdaptivePalette: MiyorareAdaptivePalette? get() = settings.miyorareAdaptivePalette
	val isAmoledEnabled = MutableStateFlow(settings.isAmoledTheme)
	val storageSummary = MutableStateFlow<String?>(null)
	val onBackupRestored = MutableEventFlow<RestoreBackupResult>()
	val onGoogleSignInLaunch = MutableEventFlow<Intent>()
	val onGoogleSignInCompleted = MutableEventFlow<Boolean>()

	init {
		launchJob(Dispatchers.Default) {
			refreshStorageSummary()
		}
		// Restores and other preference writers must update the onboarding selection as well.
		// The settings store is authoritative; the flows are only live UI projections.
		launchJob(Dispatchers.Default) {
			settings.observe(
				AppSettings.KEY_THEME,
				AppSettings.KEY_COLOR_THEME,
				AppSettings.KEY_THEME_AMOLED,
				MiyorareAppearance.KEY_DESIGN_STYLE,
				MiyorareAppearance.KEY_THEME_PRESET,
				MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE,
			).collect {
				selectedTheme.value = settings.theme
				selectedColorScheme.value = settings.colorScheme
				isAmoledEnabled.value = settings.isAmoledTheme
				selectedDesignStyle.value = settings.miyorareDesignStyle
				selectedThemePreset.value = settings.miyorareThemePreset
				selectedPaletteSource.value = settings.miyorareModernPaletteSource
			}
		}
	}

	fun setTheme(mode: Int) {
		if (selectedTheme.value == mode) {
			return
		}
		selectedTheme.value = mode
		settings.setTheme(mode)
	}

	fun setColorScheme(colorScheme: ColorScheme) {
		if (selectedColorScheme.value == colorScheme) {
			return
		}
		selectedColorScheme.value = colorScheme
		settings.setColorScheme(colorScheme)
	}

	fun setDesignStyle(style: MiyorareDesignStyle) {
		if (selectedDesignStyle.value == style) return
		settings.setMiyorareDesignStyle(style)
		selectedDesignStyle.value = style
	}

	fun setThemePreset(preset: MiyorareThemePreset) {
		if (selectedThemePreset.value == preset) return
		settings.setMiyorareThemePreset(preset)
		selectedThemePreset.value = preset
	}

	fun setPaletteSource(source: MiyorareModernPaletteSource) {
		if (selectedPaletteSource.value == source) return
		settings.setMiyorareModernPaletteSource(source)
		selectedPaletteSource.value = source
	}

	fun setAmoledTheme(isEnabled: Boolean) {
		if (isAmoledEnabled.value == isEnabled) {
			return
		}
		isAmoledEnabled.value = isEnabled
		settings.setAmoledTheme(isEnabled)
	}

	fun refreshStorageSummary() {
		launchJob(Dispatchers.Default) {
			val summary = storageManager.getDefaultWriteableDir()?.let {
				storageManager.getDirectoryDisplayName(it, isFullPath = true)
			}
			storageSummary.value = summary
		}
	}

	fun restoreBackup(uri: Uri): Boolean {
		val id = BackupOperationTracker.startIsolated() ?: return false
		launchLoadingJob(Dispatchers.Default) {
			val writeState = RestoreWriteState()
			val result = runCatching {
				backupManager.restoreBackup(uri, MihonBackupManager.Options(), writeState = writeState)
			}
			(result.exceptionOrNull() as? CancellationException)?.let { throw it }
			onBackupRestored.call(
				RestoreBackupResult(
					report = result.getOrNull(),
					error = result.exceptionOrNull(),
					interruptionMessageRes = if (result.isFailure) writeState.interruptionMessageRes else null,
				),
			)
		}.invokeOnCompletion { BackupOperationTracker.finishIsolated(id) }
		return true
	}

	fun launchGoogleSignIn() {
		onGoogleSignInLaunch.call(googleDriveAuth.signInIntent)
	}

	fun handleGoogleSignInResult(data: Intent?) {
		launchLoadingJob(Dispatchers.Default) {
			val account = runCatching { googleDriveAuth.accountFromIntent(data) }.getOrNull()
			if (account != null) {
				syncRepository.onSignedIn(account.email, account.displayName, account.photoUrl?.toString())
				syncScheduler.schedule()
				onGoogleSignInCompleted.call(true)
			} else {
				onGoogleSignInCompleted.call(false)
			}
		}
	}

	fun completeOnboarding() {
		settings.isOnboardingCompleted = true
	}
}
