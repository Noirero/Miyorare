package org.koitharu.kotatsu.settings.about

import android.net.Uri
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import org.koitharu.kotatsu.core.github.AppUpdateRepository
import org.koitharu.kotatsu.core.github.AppVersion
import org.koitharu.kotatsu.core.logs.AppLogger
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import javax.inject.Inject

@HiltViewModel
class AboutSettingsViewModel @Inject constructor(
	private val appUpdateRepository: AppUpdateRepository,
	val appLogger: AppLogger,
) : BaseViewModel() {

	val isUpdateSupported = flow {
		emit(appUpdateRepository.isUpdateSupported())
	}.stateIn(viewModelScope, SharingStarted.Eagerly, false)

	val onUpdateAvailable = MutableEventFlow<AppVersion?>()

	// Sanitized text survives a document picker rotation, never process death or backup.
	var pendingNote: String? = null
	val onLogActionResult = MutableEventFlow<LogActionResult>()

	enum class LogActionResult { SAVED, DELETED, FAILED }

	fun checkForUpdates() {
		launchLoadingJob {
			val update = appUpdateRepository.fetchUpdateOrThrow()
			onUpdateAvailable.call(update)
		}
	}

	val onShare = MutableEventFlow<Uri>()

	fun shareLog(note: String) {
		launchLoadingJob {
			val uri = appLogger.share(note)
			if (uri != null) onShare.call(uri) else onLogActionResult.call(LogActionResult.FAILED)
		}
	}

	fun saveLog(uri: Uri?) {
		val note = pendingNote
		pendingNote = null
		if (uri == null) return
		if (note == null) {
			onLogActionResult.call(LogActionResult.FAILED)
			return
		}
		launchLoadingJob {
			onLogActionResult.call(if (appLogger.export(uri, note)) LogActionResult.SAVED else LogActionResult.FAILED)
		}
	}

	fun deleteLog() {
		launchLoadingJob {
			onLogActionResult.call(if (appLogger.deleteSaved()) LogActionResult.DELETED else LogActionResult.FAILED)
		}
	}
}
