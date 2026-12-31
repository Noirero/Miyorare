package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class RefreshMode(val chapters: Boolean, val downloads: Boolean) {
	CHAPTERS(true, false), DOWNLOADS(false, true), BOTH(true, true);

	fun steps(count: Int) = if (this == BOTH) count * 2 else count
}

internal enum class RefreshResult { CHECKED, UPDATED, SKIPPED, FAILED }

internal enum class DownloadScanMode {
	FAST, BALANCED, THOROUGH;

	fun needsChapterCheck(stamp: Long, cached: Long): Boolean =
		this == THOROUGH || this == BALANCED && (stamp <= 0 || (cached != stamp && cached != -stamp))
}

internal class RefreshOffline : IllegalStateException()

internal data class RefreshCounts(
	val total: Int,
	val checked: Int = 0,
	val updated: Int = 0,
	val skipped: Int = 0,
	val failed: Int = 0,
	val unverifiedFiles: Int = 0,
) {
	val done get() = checked + updated + skipped + failed
	val remaining get() = total - done
	val percent get() = if (total == 0) 0 else (100L * done / total).toInt()

	fun record(result: RefreshResult) = when (result) {
		RefreshResult.CHECKED -> copy(checked = checked + 1)
		RefreshResult.UPDATED -> copy(updated = updated + 1)
		RefreshResult.SKIPPED -> copy(skipped = skipped + 1)
		RefreshResult.FAILED -> copy(failed = failed + 1)
	}
}

/** Count each committed step separately: a cancelled scan cannot undo a successful chapter check. */
internal suspend fun runCategoryRefresh(
	ids: Collection<Long>,
	mode: RefreshMode,
	chapters: suspend (Long) -> RefreshResult,
	downloads: suspend (Long) -> RefreshResult,
	progress: (RefreshCounts) -> Unit,
) {
	val titles = ids.toSet()
	if (titles.isEmpty()) return
	var counts = RefreshCounts(mode.steps(titles.size))
	progress(counts)
	suspend fun step(id: Long, action: suspend (Long) -> RefreshResult) {
		currentCoroutineContext().ensureActive()
		val result = try {
			action(id)
		} catch (e: CancellationException) {
			currentCoroutineContext().ensureActive()
			RefreshResult.FAILED
		} catch (e: RefreshOffline) {
			throw e
		} catch (_: Exception) {
			RefreshResult.FAILED
		}
		counts = counts.record(result)
		progress(counts)
	}
	for (id in titles) {
		if (mode.chapters) step(id, chapters)
		if (mode.downloads) step(id, downloads)
	}
}
