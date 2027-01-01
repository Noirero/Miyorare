package org.koitharu.kotatsu.download.ui.floating

import android.content.Context
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import org.koitharu.kotatsu.download.domain.DownloadPhase
import org.koitharu.kotatsu.download.domain.DownloadState
import org.koitharu.kotatsu.download.ui.worker.DownloadPauseStore
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Shares the queue summary and displayed percentage across screens, with no download metadata. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Singleton
class FloatingDownloads @Inject constructor(
	@ApplicationContext context: Context,
	scheduler: Provider<DownloadWorker.Scheduler>,
) {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	private val queue = FloatingDownloadState()
	private var displayed: Int? = null
	private var activeCount = 0

	// The badge is optional. An Activity can be hosted in an Application that has
	// neither initialized WorkManager nor supplied a configuration for lazy startup.
	internal val badge = flow {
		if (WorkManager.isInitialized() || context is Configuration.Provider) {
			emitAll(scheduler.get().observeWorks())
		} else {
			emit(emptyList())
		}
	}
		.map { rows ->
			rows.map { work ->
				val data = work.progress
				val state = when (work.state) {
					WorkInfo.State.FAILED -> TransferState.FAILED
					WorkInfo.State.SUCCEEDED -> TransferState.SUCCEEDED
					WorkInfo.State.CANCELLED -> TransferState.CANCELLED
					else -> if (DownloadPauseStore.getPaused(context, work.id) ?: DownloadState.isPaused(data)) {
						TransferState.PAUSED
					} else TransferState.ACTIVE
				}
				val total = when {
					DownloadState.getPhase(data) == DownloadPhase.RESOLVING -> 0
					DownloadState.isIndeterminate(data) && !DownloadState.isFinalizing(data) -> 0
					else -> DownloadState.getMax(data)
				}
				TransferProgress(work.id, state, DownloadState.getProgress(data), total)
			}
		}
		.distinctUntilChanged()
		.map(queue::update)
		.distinctUntilChanged()
		.transformLatest<DownloadBadge?, DownloadBadge?> { summary ->
			suspend fun moveTo(target: Int, present: suspend (Int) -> Unit) {
				var step = displayed ?: target
				present(step)
				displayed = step
				while (step != target) {
					delay(24)
					step = nextDownloadPercent(step, target)
					present(step)
					displayed = step
				}
			}
			when {
				summary == null -> {
					displayed = null
					emit(null)
				}
				summary.status == DownloadBadgeStatus.COMPLETE ||
					(summary.status == DownloadBadgeStatus.FAILED && summary.percent == null && summary.terminal) -> {
					if (summary.status == DownloadBadgeStatus.COMPLETE && displayed != null && displayed != 100) {
						moveTo(100) { emit(DownloadBadge(activeCount, it, DownloadBadgeStatus.ACTIVE)) }
					}
					emit(summary)
					delay(if (summary.status == DownloadBadgeStatus.FAILED) 5000 else 1800)
					displayed = null
					emit(null)
				}
				else -> {
					activeCount = summary.count
					if (summary.percent == null) emit(summary)
					else moveTo(summary.percent) { emit(summary.copy(percent = it)) }
				}
			}
		}
		.stateIn(scope, SharingStarted.WhileSubscribed(5000, replayExpirationMillis = 0), null)
}
