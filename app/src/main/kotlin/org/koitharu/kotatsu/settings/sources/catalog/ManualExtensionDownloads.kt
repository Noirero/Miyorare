package org.koitharu.kotatsu.settings.sources.catalog

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Main-thread confined APK reservations. The Activity retains its request and installer queues.
 * Keep each slot through installation, so completed downloads cannot build up behind a prompt.
 */
internal class ManualExtensionDownloads(
	private val scope: CoroutineScope,
	private val onSlotAvailable: () -> Unit,
) {
	private val entries = HashMap<Long, Entry>()
	val canStart: Boolean get() = entries.size < LIMIT

	fun start(
		id: Long,
		cancelDownload: () -> Unit,
		cleanup: () -> Unit,
		download: suspend () -> Unit,
		onReady: () -> Unit,
		onFailure: (Exception) -> Unit,
	) {
		check(canStart && id !in entries)
		val entry = Entry(cancelDownload, cleanup)
		entries[id] = entry
		val job = scope.launch(start = CoroutineStart.LAZY) {
			try {
				download()
				currentCoroutineContext().ensureActive()
				entry.delivered = true
				onReady()
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				entry.delivered = false
				onFailure(e)
			}
		}
		entry.job = job
		job.invokeOnCompletion { cause ->
			entry.job = null
			if (cause != null || !entry.delivered || entry.finished) release(id, entry)
		}
		job.start()
	}

	fun finish(id: Long) {
		val entry = entries[id] ?: return
		entry.finished = true
		if (entry.job == null) release(id, entry)
	}

	fun cancel(id: Long) {
		val entry = entries[id] ?: return
		entry.finished = true
		entry.cancelDownload()
		val job = entry.job
		if (job == null) release(id, entry) else job.cancel()
	}

	private fun release(id: Long, entry: Entry) {
		if (entries.remove(id) !== entry) return
		try {
			entry.cleanup()
		} finally {
			onSlotAvailable()
		}
	}

	private class Entry(val cancelDownload: () -> Unit, val cleanup: () -> Unit) {
		var job: Job? = null
		var delivered = false
		var finished = false
	}

	companion object {
		const val LIMIT = 4
	}
}
