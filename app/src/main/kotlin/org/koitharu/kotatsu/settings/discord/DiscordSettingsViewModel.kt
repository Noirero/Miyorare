package org.koitharu.kotatsu.settings.discord

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.scrobbling.discord.DiscordFailureEntry
import org.koitharu.kotatsu.scrobbling.discord.InstalledDiscordTransport
import javax.inject.Inject

/** How long the quick pause lasts, in settings and in the reader menu. */
const val DISCORD_QUICK_PAUSE_MILLIS = 60L * 60L * 1000L

@HiltViewModel
class DiscordSettingsViewModel @Inject constructor(
	private val settings: AppSettings,
	private val transport: InstalledDiscordTransport,
) : BaseViewModel() {

	val status = transport.status
	val restorePending = settings.discordRestorePending
	internal val apps = transport.apps

	/** Coarse on-device failure history (times and codes only). */
	val failureHistory: StateFlow<List<DiscordFailureEntry>> =
		settings.observe(AppSettings.KEY_DISCORD_FAILURE_HISTORY)
			.map { settings.discordFailureHistory() }
			.stateIn(
				viewModelScope + Dispatchers.Default,
				SharingStarted.Eagerly,
				settings.discordFailureHistory(),
			)

	/** Quick-pause deadline; 0 or past means presence is not paused. */
	val pausedUntilMillis: StateFlow<Long> =
		settings.observe(AppSettings.KEY_DISCORD_PAUSED_UNTIL)
			.transformLatest {
				val deadline = settings.discordPausedUntilMillis
				emit(deadline)
				val remaining = deadline - System.currentTimeMillis()
				if (remaining > 0) {
					delay(remaining)
					emit(0L)
				}
			}
			.stateIn(
				viewModelScope + Dispatchers.Default,
				SharingStarted.Eagerly,
				settings.discordPausedUntilMillis,
			)

	fun refreshStatus() = transport.refresh()

	fun selectApp(packageName: String) = transport.select(packageName)

	fun testConnection() = transport.testConnection()

	/** Quick pause for one hour, or resume immediately when already paused. */
	fun toggleQuickPause() {
		settings.discordPausedUntilMillis = if (settings.isDiscordPaused()) {
			0L
		} else {
			System.currentTimeMillis() + DISCORD_QUICK_PAUSE_MILLIS
		}
	}

	fun clearFailureHistory() {
		settings.clearDiscordFailureHistory()
	}
}
