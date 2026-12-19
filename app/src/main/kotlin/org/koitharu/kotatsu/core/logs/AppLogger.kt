package org.koitharu.kotatsu.core.logs

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.core.prefs.AppSettings
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppLogger @Inject constructor(
	@ApplicationContext private val context: Context,
) {
	enum class Phase { INITIALIZING, IDLE, STARTING, RECORDING, STOPPING, STOP_FAILED }

	data class State(
		val phase: Phase = Phase.INITIALIZING,
		val hasSavedLog: Boolean = false,
		val capturePartial: Boolean = false,
		val savedPartial: Boolean = false,
		val failed: Boolean = false,
		val info: LogInfo? = null,
		val endsAt: Long = 0,
		val expired: Boolean = false,
	)

	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val files = Mutex()
	private val initialized = AtomicBoolean()
	private val store = VerboseLogStore(File(context.noBackupFilesDir, "verbose-diagnostics"))
	private val mutableState = MutableStateFlow(State())
	val state: StateFlow<State> = mutableState
	private var checkpoint: Job? = null
	private var unsavedReport: String? = null
	private var sampling: Job? = null
	@Volatile private var window: RecordingWindow? = null
	private var environment: DiagnosticEnvironment? = null
	private val shareDirectory get() = File(context.cacheDir, "diagnostic-share")
	private val preferences by lazy { PreferenceManager.getDefaultSharedPreferences(context) }
	private val changes = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
		if (key != null && PerformanceDiagnostics.current() != null && !prefs.getBoolean(AppSettings.KEY_INCOGNITO_MODE, false)) {
			PerformanceDiagnostics.journal?.changed(key)
		}
	}
	private var previousHandler: Thread.UncaughtExceptionHandler? = null
	private val crashHandler = Thread.UncaughtExceptionHandler { thread, error ->
		val next = previousHandler
		try {
			runCatching {
				val page = PerformanceDiagnostics.current() ?: return@runCatching
				PerformanceDiagnostics.journal?.failure(page.screen, error, crash = true)
				saveCheckpoint()
			}
		} finally {
			next?.uncaughtException(thread, error)
		}
	}

	private fun RecordingWindow.remaining() = remaining(System.currentTimeMillis(), SystemClock.elapsedRealtime())

	private fun RecordingWindow.reachedLimit() = reachedLimit(System.currentTimeMillis(), SystemClock.elapsedRealtime())

	private fun info() = runCatching { store.info(unsavedReport) }.getOrNull()

	fun initialize() {
		if (!initialized.compareAndSet(false, true)) return
		scope.launch {
			files.withLock {
				val legacy = File(context.filesDir, "logs")
				listOf("session.log", "session.log.old", "previous_session.log").forEach { File(legacy, it).delete() }
				shareDirectory.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - RecordingWindow.DAY }
					?.forEach { it.deleteRecursively() }
				val prior = runCatching { store.window() }.getOrNull()
				val resume = prior != null && prior.remaining() > 0
				val revoked = resume || revokeResume()
				val expired = prior?.reachedLimit() == true
				if (expired && revoked && !resume) runCatching { store.sealExpiredCheckpoint() }
				mutableState.value = State(
					phase = when {
						resume -> Phase.STARTING
						!revoked -> Phase.STOP_FAILED
						else -> Phase.IDLE
					},
					hasSavedLog = store.hasSaved || store.hasStoppedCheckpoint,
					savedPartial = store.hasStoppedCheckpoint || (store.hasSaved &&
						runCatching { store.savedIsPartial() }.getOrDefault(true)),
					expired = if (prior != null) expired else runCatching { store.stoppedAtLimit() }.getOrDefault(false),
					info = info(),
				)
				if (resume) start(requireNotNull(prior), resume = true)
			}
		}
	}

	fun setEnabled(enabled: Boolean) {
		fun accepts(phase: Phase): Boolean =
			if (enabled) phase == Phase.IDLE else phase == Phase.RECORDING || phase == Phase.STOP_FAILED
		val next = if (enabled) Phase.STARTING else Phase.STOPPING
		val previous = mutableState.getAndUpdate { state ->
			if (accepts(state.phase)) state.copy(phase = next, failed = if (enabled) false else state.failed) else state
		}
		if (!accepts(previous.phase)) return
		scope.launch {
			files.withLock {
				if (enabled) {
					if (persistUnsaved()) {
						start(RecordingWindow(System.currentTimeMillis(), SystemClock.elapsedRealtime()), resume = false)
					} else {
						mutableState.update { it.copy(phase = Phase.IDLE, failed = true) }
					}
				} else {
					stop()
				}
			}
		}
	}

	fun checkExpiry() {
		if (window?.remaining() == 0L && mutableState.value.phase == Phase.RECORDING) setEnabled(false)
	}

	fun mark(): Long? {
		if (mutableState.value.phase != Phase.RECORDING) return null
		val journal = PerformanceDiagnostics.journal ?: return null
		val now = System.currentTimeMillis()
		journal.mark()
		scope.launch {
			files.withLock {
				if (journal !== PerformanceDiagnostics.journal) return@withLock
				val env = environment ?: return@withLock
				runCatching { env.sample() }
				if (journal !== PerformanceDiagnostics.journal) return@withLock
				journal.sample(env.snapshot())
				if (!saveCheckpoint()) mutableState.update { it.copy(capturePartial = true) }
			}
		}
		return now
	}

	suspend fun share(note: String): Uri? = withContext(Dispatchers.IO) {
		files.withLock {
			if (mutableState.value.phase != Phase.IDLE) return@withLock null
			val name = info()?.filename() ?: return@withLock null
			runCatching {
				val directory = File(shareDirectory, java.util.UUID.randomUUID().toString())
				val file = File(directory, name)
				if (!directory.mkdirs() || !store.export(unsavedReport, note) { file.outputStream() }) {
					directory.deleteRecursively()
					return@withLock null
				}
				scope.launch { delay(60 * 60_000L); directory.deleteRecursively() }
				FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", file)
			}.getOrNull()
		}
	}

	suspend fun export(uri: Uri, note: String = ""): Boolean = withContext(Dispatchers.IO) {
		files.withLock {
			if (mutableState.value.phase != Phase.IDLE) return@withLock false
			persistUnsaved()
			store.export(unsavedReport, note) { context.contentResolver.openOutputStream(uri, "wt") }
		}
	}

	suspend fun deleteSaved(): Boolean = withContext(Dispatchers.IO) {
		files.withLock {
			if (mutableState.value.phase != Phase.IDLE) return@withLock false
			runCatching { check(shareDirectory.deleteRecursively()); store.deleteSaved() }.onSuccess {
				unsavedReport = null
				mutableState.update { State(phase = Phase.IDLE) }
			}.isSuccess
		}
	}

	private fun start(period: RecordingWindow, resume: Boolean) {
		var partial = resume
		window = period
		val env = DiagnosticEnvironment(context)
		environment = env
		val started = runCatching {
			store.prepare(resume, period)
			PerformanceDiagnostics.start(context) {
				val phase = mutableState.value.phase
				(phase == Phase.RECORDING || phase == Phase.STARTING) && period.remaining() > 0
			}
		}
		if (started.isFailure) {
			runCatching { PerformanceDiagnostics.stop() }
			val revoked = revokeResume()
			environment = null
			window = null
			mutableState.update { it.copy(phase = if (revoked) Phase.IDLE else Phase.STOP_FAILED, failed = true) }
			return
		}
		preferences.registerOnSharedPreferenceChangeListener(changes)
		previousHandler = Thread.getDefaultUncaughtExceptionHandler()
		if (previousHandler != null) Thread.setDefaultUncaughtExceptionHandler(crashHandler)
		if (runCatching { env.sample() }.isFailure) partial = true
		if (!saveCheckpoint()) partial = true
		mutableState.update {
			it.copy(phase = Phase.RECORDING, capturePartial = partial, failed = false,
				expired = false, endsAt = period.start + RecordingWindow.DAY)
		}
		sampling = scope.launch {
			launch { runCatching { env.measureStorage() } }
			while (isActive && period.remaining() > 0) {
				runCatching { env.measureQueue() }
				delay(60_000)
			}
		}
		checkpoint = scope.launch {
			while (isActive) {
				delay(minOf(5_000L, period.remaining()))
				if (period.remaining() <= 0) {
					checkExpiry()
					break
				}
				if (!PerformanceDiagnostics.enabled) break
				val sampled = runCatching { env.sample() }.isSuccess
				if (!saveCheckpoint() || !sampled || PerformanceDiagnostics.captureFailed()) {
					mutableState.update { it.copy(capturePartial = true) }
				}
			}
		}
	}

	@Synchronized private fun saveCheckpoint(): Boolean {
		val report = PerformanceDiagnostics.exportSnapshot() ?: return false
		return runCatching { store.checkpoint(header("checkpoint") + report) }.isSuccess
	}

	private suspend fun stop() {
		// Commit the user's choice before waiting for the checkpoint or writing the report.
		val expired = window?.reachedLimit() == true
		val clockInvalid = !expired && window?.remaining() == 0L
		val resumeRevoked = revokeResume()
		preferences.unregisterOnSharedPreferenceChangeListener(changes)
		if (Thread.getDefaultUncaughtExceptionHandler() === crashHandler) {
			Thread.setDefaultUncaughtExceptionHandler(previousHandler)
		}
		sampling?.cancel()
		sampling = null
		checkpoint?.cancelAndJoin()
		checkpoint = null
		if (clockInvalid || PerformanceDiagnostics.captureFailed()) mutableState.update { it.copy(capturePartial = true) }
		val report = PerformanceDiagnostics.stop()
		if (report.isNotEmpty()) {
			val env = environment
			if (env?.sizes == "storage_bytes=unknown" || env?.queue == "public_queue=unknown") {
				mutableState.update { it.copy(capturePartial = true) }
			}
			val reason = when {
				expired -> "limit"
				clockInvalid -> "clock_changed"
				else -> "user"
			}
			unsavedReport = header(reason) + report
		}
		environment = null
		window = null
		val saved = persistUnsaved()
		val metadata = info()
		mutableState.update {
			it.copy(
				phase = if (resumeRevoked) Phase.IDLE else Phase.STOP_FAILED,
				hasSavedLog = store.hasSaved || unsavedReport != null || store.hasStoppedCheckpoint,
				savedPartial = !saved || it.savedPartial,
				capturePartial = false,
				failed = !saved || !resumeRevoked,
				info = metadata, expired = expired || it.expired, endsAt = 0,
			)
		}
	}

	private fun revokeResume(): Boolean = runCatching { store.revokeResumePermission() }.isSuccess

	private fun persistUnsaved(): Boolean {
		val report = unsavedReport ?: return true
		return try {
			val partial = store.finish(report, mutableState.value.capturePartial || mutableState.value.failed)
			unsavedReport = null
			mutableState.update { it.copy(hasSavedLog = true, savedPartial = partial, failed = false) }
			true
		} catch (_: IOException) {
			false
		} catch (_: SecurityException) {
			false
		}
	}

	private fun header(reason: String): String {
		val period = requireNotNull(window)
		val env = requireNotNull(environment)
		val duration = RecordingWindow.DAY - period.remaining()
		val finish = if (reason == "clock_changed") System.currentTimeMillis() else period.start + duration
		return env.header + "started=${Instant.ofEpochMilli(period.start)} finished=${Instant.ofEpochMilli(finish)} " +
			"duration_ms=${if (reason == "clock_changed") "unknown" else duration}\nfinished_ms=$finish\nstop_reason=$reason\n" + env.snapshot()
	}
}
