package org.koitharu.kotatsu.favourites.ui.container

import android.content.Context
import android.util.AtomicFile
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.RefreshCategoryTitles
import org.koitharu.kotatsu.favourites.domain.DownloadScanMode
import org.koitharu.kotatsu.favourites.domain.RefreshCounts
import org.koitharu.kotatsu.favourites.domain.RefreshMode
import org.koitharu.kotatsu.favourites.domain.RefreshOffline
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import java.io.File
import javax.inject.Inject

internal data class RefreshChoice(
	val mode: RefreshMode = RefreshMode.CHAPTERS,
	val skipPrompt: Boolean = false,
	val scanMode: DownloadScanMode = DownloadScanMode.BALANCED,
)

/** Device-local in both spaces. A preferences import cannot alter or enable unattended refresh. */
internal class RefreshChoices(context: Context, space: FavouriteSpace) {
	private val file = AtomicFile(File(context.noBackupFilesDir, "category_refresh_${space.dbValue}"))

	fun read(): RefreshChoice = runCatching {
		val fields = file.readFully().decodeToString().split(':')
		RefreshChoice(RefreshMode.valueOf(fields[0]), fields[1].toBooleanStrict(),
			fields.getOrNull(2)?.let { DownloadScanMode.valueOf(it) } ?: DownloadScanMode.BALANCED)
	}.getOrDefault(RefreshChoice())

	fun save(choice: RefreshChoice) {
		val stream = file.startWrite()
		try {
			stream.write("${choice.mode}:${choice.skipPrompt}:${choice.scanMode}".encodeToByteArray())
			file.finishWrite(stream)
		} catch (e: Exception) {
			file.failWrite(stream)
			throw e
		}
	}
}

internal data class RefreshStatus(val counts: RefreshCounts, val terminalMessage: Int? = null)

@HiltViewModel
internal class CategoryRefreshViewModel @Inject constructor(
	@ApplicationContext private val context: Context,
	private val refresh: Lazy<RefreshCategoryTitles>,
	private val session: PrivateFavouritesSession,
) : ViewModel() {
	private val mutableStatus = MutableStateFlow<RefreshStatus?>(null)
	val status = mutableStatus.asStateFlow()
	private var job: Job? = null
	private var access: PrivateFavouritesSession.Access? = null

	fun valid() = access?.isValid() != false

	fun open(space: FavouriteSpace): Boolean {
		if (job?.isCompleted == false || status.value != null) return false
		access = if (space == FavouriteSpace.PRIVATE) session.Access() else null
		return valid()
	}

	suspend fun watchLock() {
		access?.awaitRevocation()
	}

	fun dismiss() {
		if (status.value?.terminalMessage != null) mutableStatus.value = null
	}

	fun cancel() = job?.cancel()

	fun reindexNormal() {
		if (open(FavouriteSpace.NORMAL)) start(null, FavouriteSpace.NORMAL, null, RefreshMode.DOWNLOADS, scanMode = DownloadScanMode.FAST)
	}

	fun start(
		ids: Set<Long>?, space: FavouriteSpace, category: Long?, mode: RefreshMode, setId: Long? = null,
		scanMode: DownloadScanMode = DownloadScanMode.BALANCED,
	) {
		if ((space == FavouriteSpace.PRIVATE) != (access != null) || !valid() || ids?.isEmpty() == true || job?.isCompleted == false) return
		val initial = RefreshCounts(mode.steps(ids?.size ?: 0))
		if (!running.tryLock()) {
			mutableStatus.value = RefreshStatus(initial, R.string.category_refresh_busy)
			return
		}
		mutableStatus.value = RefreshStatus(initial)
		val notifications = if (space == FavouriteSpace.NORMAL) RefreshNotifications(context) else null
		job = viewModelScope.launch {
			val watch = access?.let { token ->
				launch {
					token.awaitRevocation()
					this@CategoryRefreshViewModel.cancel()
					mutableStatus.value = null
				}
			}
			var message = R.string.category_refresh_done
			try {
				withContext(Dispatchers.IO) {
					val titles = ids ?: refresh.get().normalLibraryIds()
					if (titles.isEmpty()) {
						message = R.string.category_refresh_empty
						return@withContext
					}
					refresh.get().run(titles, space, category, mode, ::valid, setId, scanMode) { counts ->
						if (!valid()) throw CancellationException()
						mutableStatus.value = RefreshStatus(counts)
						if (counts.remaining > 0) notifications?.update(counts.percent)
					}
				}
			} catch (_: RefreshOffline) {
				message = R.string.category_refresh_offline
			} catch (_: CancellationException) {
				message = R.string.category_refresh_cancelled
			} catch (_: Exception) {
				message = R.string.category_refresh_error
			} finally {
				watch?.cancel()
				notifications?.clear()
				running.unlock()
				mutableStatus.value = if (valid()) mutableStatus.value?.copy(terminalMessage = message) else null
			}
		}
	}

	private companion object {
		val running = Mutex()
	}
}

internal class RefreshNotifications(private val context: Context) {
	private val manager = NotificationManagerCompat.from(context)
	private var last = -1

	fun update(percent: Int) {
		if (last == percent) return
		runCatching {
			if (last == -1) {
				manager.createNotificationChannel(
					NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
						.setName(context.getString(R.string.category_refresh)).setShowBadge(false).build(),
				)
			}
			last = percent
			if (!context.checkNotificationPermission(CHANNEL)) return
			manager.notify(CHANNEL, 1, build(percent))
		}
	}

	internal fun build(percent: Int) = NotificationCompat.Builder(context, CHANNEL)
		.setContentTitle(context.getString(R.string.category_refresh))
		.setSmallIcon(R.drawable.general_notification)
		.setContentText("$percent%")
		.setProgress(100, percent, false)
		.setOnlyAlertOnce(true).setSilent(true).setTimeoutAfter(60_000L)
		.setVisibility(NotificationCompat.VISIBILITY_SECRET).build()

	fun clear() {
		runCatching { manager.cancel(CHANNEL, 1) }
	}

	private companion object {
		const val CHANNEL = "favourites_category_refresh"
	}
}
