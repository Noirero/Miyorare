package org.koitharu.kotatsu.download.ui.list

import android.content.Context
import android.graphics.Color
import android.text.format.DateUtils
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.work.WorkInfo
import kotlinx.coroutines.flow.StateFlow
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.download.domain.DownloadPhase
import org.koitharu.kotatsu.download.ui.list.chapters.DownloadChaptersState
import org.koitharu.kotatsu.list.ui.ListModelDiffCallback
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.parsers.model.Manga
import java.time.Instant
import java.util.UUID
import androidx.appcompat.R as appcompatR

enum class DownloadUiAction { PAUSING, RESUMING, CANCELLING }

/** Why a queued (ENQUEUED/BLOCKED) download is still waiting, as far as the work data proves. */
enum class DownloadQueueReason { NONE, WAITING_FOR_SLOT, WAITING_FOR_WIFI, UNKNOWN }

/** Whether the recorded download container is still where the index says it is. */
enum class DownloadFilePresence { UNKNOWN, PRESENT, MISSING_OR_MOVED }

data class DownloadItemModel(
	val id: UUID,
	val workState: WorkInfo.State,
	val isIndeterminate: Boolean,
	val isPaused: Boolean,
	val isFinalizing: Boolean,
	val phase: DownloadPhase,
	val phaseChapter: Int,
	val requestedChapters: Int,
	val retryAttempt: Int,
	val manga: Manga?,
	val error: String?,
	val max: Int,
	val progress: Int,
	val eta: Long,
	val isStuck: Boolean,
	val timestamp: Instant,
	val chaptersDownloaded: Int,
	val downloadSizeBytes: Long,
	val isExpanded: Boolean,
	val chapters: StateFlow<DownloadChaptersState>,
	val uiAction: DownloadUiAction? = null,
	val workIds: Set<UUID> = setOf(id),
	val groupCanPause: Boolean? = null,
	val groupCanResume: Boolean? = null,
	val groupCanRetry: Boolean? = null,
	val queueReason: DownloadQueueReason = DownloadQueueReason.NONE,
	val allowMeteredNetwork: Boolean = true,
	val filePresence: DownloadFilePresence = DownloadFilePresence.UNKNOWN,
) : ListModel, Comparable<DownloadItemModel> {
	val selectionId: Long get() = manga?.id ?: id.mostSignificantBits
	val percent: Float get() = if (max > 0) progress / max.toFloat() else 0f
	val hasEta: Boolean get() = uiAction == null && workState == WorkInfo.State.RUNNING && !isPaused && !isFinalizing && phase == DownloadPhase.DOWNLOADING && !isIndeterminate && eta > 0L
	val canPause: Boolean get() = groupCanPause ?: (uiAction == null && workState == WorkInfo.State.RUNNING && !isPaused && !isFinalizing && error == null)
	val canResume: Boolean get() = groupCanResume ?: (uiAction == null && workState == WorkInfo.State.RUNNING && isPaused)
	val canRetry: Boolean get() = groupCanRetry ?: (uiAction == null && manga != null && (workState == WorkInfo.State.FAILED || workState == WorkInfo.State.CANCELLED))
	val canCancel: Boolean get() = uiAction != DownloadUiAction.CANCELLING && !workState.isFinished
	fun getEtaString(): CharSequence? = if (hasEta) DateUtils.getRelativeTimeSpanString(eta, System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS) else null
	fun getErrorMessage(context: Context): CharSequence? = if (error != null) buildSpannedString { bold { color(context.getThemeColor(appcompatR.attr.colorError, Color.RED)) { append(error) } } } else null
	override fun compareTo(other: DownloadItemModel): Int = timestamp compareTo other.timestamp
	override fun areItemsTheSame(other: ListModel): Boolean = other is DownloadItemModel && other.selectionId == selectionId
	override fun getChangePayload(previousState: ListModel): Any? = when {
		previousState !is DownloadItemModel -> super.getChangePayload(previousState)
		workIds != previousState.workIds || chapters !== previousState.chapters -> null
		workState != previousState.workState -> null
		isExpanded != previousState.isExpanded -> ListModelDiffCallback.PAYLOAD_CHECKED_CHANGED
		else -> ListModelDiffCallback.PAYLOAD_ANYTHING_CHANGED
	}
}

/** Historical progress contributes totals, while only members of the visible state own live flags. */
internal fun DownloadItemModel.withGroupRuntimeState(
	stateMembers: List<DownloadItemModel>,
	members: List<DownloadItemModel>,
): DownloadItemModel = copy(
	isIndeterminate = stateMembers.any { it.isIndeterminate },
	isFinalizing = stateMembers.any { it.isFinalizing },
	retryAttempt = stateMembers.maxOfOrNull { it.retryAttempt } ?: retryAttempt,
	eta = stateMembers.map { it.eta }.filter { it > 0L }.maxOrNull() ?: -1L,
	isStuck = stateMembers.any { it.isStuck },
	groupCanPause = members.any { it.canPause },
	groupCanResume = members.any { it.canResume },
	groupCanRetry = members.any { it.canRetry },
)
