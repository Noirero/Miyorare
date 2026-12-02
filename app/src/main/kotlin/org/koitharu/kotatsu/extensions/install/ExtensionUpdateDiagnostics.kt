package org.koitharu.kotatsu.extensions.install

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.koitharu.kotatsu.BuildConfig
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Temporary, process-local observation of manual Update All. No package names, URLs,
 * library contents or exception messages are collected. Release/preview builds never
 * create a session or schedule a heartbeat. The existing scheduler remains the owner
 * of every operation; metrics do not participate in its decisions.
 */
internal object ExtensionUpdateDiagnostics {
	const val TAG = "BulkExtensionDiag"
	private const val HEARTBEAT_MS = 1000L
	private const val STALL_THRESHOLD_MS = 250L
	private const val TAIL_MS = 60_000L

	enum class Metric {
		PLAN, DOWNLOAD, APK_VALIDATION, APK_ARCHIVE, PRIVATE_INSTALL, OWNER_WRITE,
		MIHON_REQUEST, RELOAD_REQUEST, RELOAD_WAIT, RELOAD_RUN,
		CATALOG_BUILD, CATALOG_SUBMIT, LIBRARY_QUERY,
	}

	enum class EndReason { SUPERSEDED, NO_REQUESTS, ACTIVITY_DESTROYED, TAIL_COMPLETE }

	@Volatile
	private var active: Session? = null

	fun current(): Session? = if (isBulkDiagnosticEnabled(BuildConfig.DEBUG, BuildConfig.BUILD_TYPE)) active else null

	// Session ownership and heartbeat operations are confined to the main thread.
	fun begin(method: ExtensionInstallerMethod): Session? {
		if (!isBulkDiagnosticEnabled(BuildConfig.DEBUG, BuildConfig.BUILD_TYPE)) return null
		end(active, EndReason.SUPERSEDED)
		return Session(method).also {
			active = it
			it.begin()
		}
	}

	fun end(session: Session?, reason: EndReason) {
		if (!isBulkDiagnosticEnabled(BuildConfig.DEBUG, BuildConfig.BUILD_TYPE) || session == null || active !== session) return
		active = null
		session.close(reason)
	}

	inline fun <T> measure(metric: Metric, session: Session? = current(), block: () -> T): T {
		if (!isBulkDiagnosticEnabled(BuildConfig.DEBUG, BuildConfig.BUILD_TYPE)) return block()
		val span = session?.start(metric)
		try {
			return block()
		} finally {
			span?.finish()
		}
	}

	class Session internal constructor(private val method: ExtensionInstallerMethod) {
		private val id = UUID.randomUUID().toString()
		private val handler = Handler(Looper.getMainLooper())
		private val startedAt = SystemClock.uptimeMillis()
		private val timings = Array(Metric.values().size) { DiagnosticTiming() }
		val downloads = DiagnosticDownloads()

		@Volatile
		private var closed = false

		// Only read and written from the main thread.
		private var batchSize = 0
		private var succeeded = 0
		private var failed = 0
		private var pending = 0
		private var ready = 0
		private var peakPending = 0
		private var peakReady = 0
		private var stallCount = 0
		private var maxLag = 0L
		private var expectedTick = 0L
		private var tailDeadline: Long? = null

		private val heartbeat = object : Runnable {
			override fun run() {
				if (closed) return
				val now = SystemClock.uptimeMillis()
				val lag = (now - expectedTick).coerceAtLeast(0L)
				if (lag >= STALL_THRESHOLD_MS) stallCount++
				maxLag = maxOf(maxLag, lag)
				val deadline = tailDeadline
				if (deadline != null && now >= deadline) {
					end(this@Session, EndReason.TAIL_COMPLETE)
					return
				}
				snapshot("heartbeat", lag)
				expectedTick = SystemClock.uptimeMillis() + HEARTBEAT_MS
				handler.postAtTime(this, expectedTick)
			}
		}

		internal fun begin() {
			snapshot("start")
			expectedTick = SystemClock.uptimeMillis() + HEARTBEAT_MS
			handler.postAtTime(heartbeat, expectedTick)
		}

		fun start(metric: Metric): Span? {
			if (closed) return null
			val timing = timings[metric.ordinal]
			timing.start(Looper.myLooper() == Looper.getMainLooper())
			return Span(timing, SystemClock.elapsedRealtimeNanos())
		}

		fun setBatchSize(size: Int) {
			if (!closed) {
				batchSize = size
				snapshot("batch_start")
			}
		}

		fun recordResult(successCount: Int, failureCount: Int) {
			if (closed) return
			succeeded = successCount
			failed = failureCount
		}

		fun observeQueues(pendingCount: Int, readyCount: Int) {
			if (closed) return
			pending = pendingCount
			ready = readyCount
			peakPending = maxOf(peakPending, pending)
			peakReady = maxOf(peakReady, ready)
		}

		fun batchFinished() {
			if (closed) return
			tailDeadline = SystemClock.uptimeMillis() + TAIL_MS
			snapshot("batch_done")
		}

		internal fun close(reason: EndReason) {
			if (closed) return
			closed = true
			handler.removeCallbacks(heartbeat)
			snapshot(reason.name.lowercase())
		}

		// Atomic samples are approximate across concurrent operations, not transactional state.
		// Timing columns: started/completed/main-thread-started/total_ms/max_ms.
		private fun snapshot(event: String, lag: Long = 0L) {
			val d = downloads.snapshot()
			Log.i(TAG, buildString {
				append("id=").append(id).append(" event=").append(event)
				append(" method=").append(method.name)
				append(" uptime_ms=").append(SystemClock.uptimeMillis() - startedAt)
				append(" batch=").append(batchSize).append('/').append(succeeded).append('/').append(failed)
				append(" downloads=").append(d.scheduled).append('/').append(d.completed)
				append(" outstanding=").append(d.outstanding).append('/').append(d.peakOutstanding)
				append(" running=").append(d.running).append('/').append(d.peakRunning)
				append(" pending=").append(pending).append('/').append(peakPending)
				append(" ready=").append(ready).append('/').append(peakReady)
				append(" ui_lag_ms=").append(lag).append('/').append(maxLag)
				append(" ui_lag_count=").append(stallCount)
				for (metric in Metric.values()) {
					val t = timings[metric.ordinal].snapshot()
					append(' ').append(metric.name.lowercase()).append('=')
					append(t.started).append('/').append(t.completed).append('/').append(t.mainStarted)
					append('/').append(t.totalNanos / 1_000_000).append('/').append(t.maxNanos / 1_000_000)
				}
			})
		}
	}

	class Span internal constructor(private val timing: DiagnosticTiming, private val startNanos: Long) {
		fun finish() = timing.finish((SystemClock.elapsedRealtimeNanos() - startNanos).coerceAtLeast(0L))
	}
}

// Preview is debuggable too, but is an official Beta build, not a diagnostic build.
internal fun isBulkDiagnosticEnabled(debuggable: Boolean, buildType: String): Boolean =
	debuggable && buildType == "debug"

/** Outstanding includes jobs queued for IO and jobs awaiting their completion callback. */
internal class DiagnosticDownloads {
	private val scheduled = AtomicInteger()
	private val completed = AtomicInteger()
	private val outstanding = AtomicInteger()
	private val peakOutstanding = AtomicInteger()
	private val running = AtomicInteger()
	private val peakRunning = AtomicInteger()

	fun scheduled() {
		scheduled.incrementAndGet()
		peakOutstanding.recordPeak(outstanding.incrementAndGet())
	}

	fun started() {
		peakRunning.recordPeak(running.incrementAndGet())
	}

	fun finished() {
		running.decrementAndGet()
	}

	fun completed() {
		completed.incrementAndGet()
		outstanding.decrementAndGet()
	}

	fun snapshot() = Snapshot(
		scheduled.get(), completed.get(), outstanding.get(), peakOutstanding.get(),
		running.get(), peakRunning.get(),
	)

	data class Snapshot(
		val scheduled: Int, val completed: Int, val outstanding: Int, val peakOutstanding: Int,
		val running: Int, val peakRunning: Int,
	)
}

internal class DiagnosticTiming {
	private val started = AtomicLong()
	private val completed = AtomicLong()
	private val mainStarted = AtomicLong()
	private val total = AtomicLong()
	private val max = AtomicLong()

	fun start(onMain: Boolean) {
		started.incrementAndGet()
		if (onMain) mainStarted.incrementAndGet()
	}

	fun finish(nanos: Long) {
		total.addAndGet(nanos)
		var previous = max.get()
		while (nanos > previous && !max.compareAndSet(previous, nanos)) previous = max.get()
		completed.incrementAndGet()
	}

	fun snapshot() = Snapshot(started.get(), completed.get(), mainStarted.get(), total.get(), max.get())

	data class Snapshot(
		val started: Long, val completed: Long, val mainStarted: Long, val totalNanos: Long, val maxNanos: Long,
	)
}

private fun AtomicInteger.recordPeak(value: Int) {
	var previous = get()
	while (value > previous && !compareAndSet(previous, value)) previous = get()
}
