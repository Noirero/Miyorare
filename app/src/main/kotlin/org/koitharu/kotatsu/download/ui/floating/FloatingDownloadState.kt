package org.koitharu.kotatsu.download.ui.floating

import java.util.UUID

internal enum class TransferState { ACTIVE, PAUSED, FAILED, SUCCEEDED, CANCELLED }
internal enum class DownloadBadgeStatus { ACTIVE, PAUSED, FAILED, COMPLETE }

internal data class TransferProgress(
	val id: UUID,
	val state: TransferState,
	val pages: Int = 0,
	val totalPages: Int = 0,
)

internal data class DownloadBadge(
	val count: Int,
	val percent: Int?,
	val status: DownloadBadgeStatus,
	val terminal: Boolean = false,
)

/** Retains terminal feedback only for work observed in the current queue. */
internal class FloatingDownloadState {
	private val observed = mutableSetOf<UUID>()

	fun update(transfers: List<TransferProgress>): DownloadBadge? {
		val active = transfers.filter { it.state == TransferState.ACTIVE || it.state == TransferState.PAUSED }
		observed.retainAll(transfers.map { it.id }.toSet())
		val recentFailures = transfers.count { it.id in observed && it.state == TransferState.FAILED }
		if (active.isEmpty()) {
			val succeeded = observed.isNotEmpty() &&
				transfers.filter { it.id in observed }.all { it.state == TransferState.SUCCEEDED }
			observed.clear()
			return when {
				recentFailures > 0 -> DownloadBadge(recentFailures, null, DownloadBadgeStatus.FAILED, terminal = true)
				succeeded -> DownloadBadge(0, 100, DownloadBadgeStatus.COMPLETE)
				else -> null
			}
		}

		active.mapTo(observed) { it.id }
		val status = when {
			recentFailures > 0 -> DownloadBadgeStatus.FAILED
			active.all { it.state == TransferState.PAUSED } -> DownloadBadgeStatus.PAUSED
			else -> DownloadBadgeStatus.ACTIVE
		}
		val percent = if (active.all { it.totalPages > 0 }) {
			val pages = active.sumOf { it.pages.coerceIn(0, it.totalPages).toLong() }
			val total = active.sumOf { it.totalPages.toLong() }
			(pages * 100 / total).toInt()
		} else null
		return DownloadBadge(active.size, percent, status)
	}
}

internal fun nextDownloadPercent(displayed: Int, target: Int): Int = when {
	displayed < target -> displayed + 1
	displayed > target -> displayed - 1
	else -> displayed
}
