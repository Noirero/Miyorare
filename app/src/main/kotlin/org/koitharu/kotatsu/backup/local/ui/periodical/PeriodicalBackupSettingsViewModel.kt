package org.koitharu.kotatsu.backup.local.ui.periodical

import android.content.Context
import android.content.Intent
import android.net.Uri
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.backup.local.domain.ExternalBackupStorage
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.resolveFile
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.util.Date
import javax.inject.Inject

@HiltViewModel
class PeriodicalBackupSettingsViewModel @Inject constructor(
	private val settings: AppSettings,
	private val backupStorage: ExternalBackupStorage,
	@ApplicationContext private val appContext: Context,
) : BaseViewModel() {

	val lastBackupDate = MutableStateFlow<Date?>(null)
	val backupsDirectory = MutableStateFlow<String?>("")

	val permissionDenied = MutableStateFlow(false)
	val saving = MutableStateFlow(false)
	private var refresh: Job? = null

	fun selectDirectory(uri: Uri) {
		if (saving.value) return
		saving.value = true
		launchJob {
			try {
				val allowed = withContext(Dispatchers.IO) {
					persistBackupDirectory(
						take = {
							appContext.contentResolver.takePersistableUriPermission(
								uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
							)
						},
						verify = { backupStorage.isAvailable(uri) },
					)
				}
				permissionDenied.value = !allowed
				if (allowed) settings.enablePeriodicalBackup(uri)
				updateSummaryData()
			} finally {
				saving.value = false
			}
		}
	}

	fun updateSummaryData() {
		refresh?.cancel()
		lastBackupDate.value = null
		backupsDirectory.value = ""
		refresh = launchJob {
			val dir = settings.periodicalBackupDirectory
			backupsDirectory.value = withContext(Dispatchers.IO) {
				runCatchingCancellable {
					dir?.takeIf(backupStorage::isAvailable)?.let { it.resolveFile(appContext)?.path ?: it.toString() }
				}.getOrNull()
			}
			if (backupsDirectory.value != null) {
				lastBackupDate.value = runCatchingCancellable { backupStorage.getLastBackupDate() }.getOrNull()
			}
		}
	}
}

internal fun persistBackupDirectory(take: () -> Unit, verify: () -> Boolean): Boolean =
	try {
		take()
		verify()
	} catch (e: CancellationException) {
		throw e
	} catch (_: Exception) {
		false
	}
