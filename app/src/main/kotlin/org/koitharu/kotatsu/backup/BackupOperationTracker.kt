package org.koitharu.kotatsu.backup

import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.progress.Progress

/** Shared progress/result state for every manual backup/restore entry point. */
object BackupOperationTracker {

	enum class Kind(
		@StringRes val titleRes: Int,
		val isRestore: Boolean,
	) {
		LOCAL_BACKUP(R.string.create_backup, false),
		LOCAL_RESTORE(R.string.restore_backup, true),
		MIHON_RESTORE(R.string.restore_from_tachiyomi, true),
		MIHON_EXPORT(R.string.export_to_mihon, false),
	}

	sealed interface State {
		data object Idle : State

		data class Running(
			val id: Long,
			val kind: Kind,
			@StringRes val stageRes: Int,
			val progress: Progress,
			val details: String? = null,
		) : State

		data class Finished(
			val id: Long,
			val kind: Kind,
			val outcome: Outcome,
			@StringRes val stageRes: Int,
			val details: String? = null,
			val errorType: String? = null,
			val errorMessage: String? = null,
			val errorLocation: String? = null,
		) : State
	}

	enum class Outcome {
		SUCCESS,
		CANCELLED,
		FAILED,
	}

	private var nextId = kotlin.random.Random.nextLong(1, Long.MAX_VALUE)
	private var pendingService: Long? = null
	private var isolatedId: Long? = null
	private val mutableState = MutableStateFlow<State>(State.Idle)
	val state: StateFlow<State> = mutableState.asStateFlow()

	// Onboarding and the secure dialog own their results. Never publish them to Settings.
	@Synchronized
	fun startIsolated(): Long? {
		if (isolatedId != null || mutableState.value is State.Running) return null
		val id = nextId++
		isolatedId = id
		return id
	}

	@Synchronized
	fun finishIsolated(id: Long) {
		if (isolatedId == id) isolatedId = null
	}

	@Synchronized
	fun start(kind: Kind, @StringRes stageRes: Int): Long? {
		if (isolatedId != null || mutableState.value is State.Running) return null
		val id = nextId++
		pendingService = if (kind == Kind.LOCAL_BACKUP || kind == Kind.LOCAL_RESTORE) id else null
		mutableState.value = State.Running(id, kind, stageRes, Progress.INDETERMINATE)
		return id
	}

	@Synchronized
	fun claimService(id: Long, kind: Kind): Boolean {
		val current = mutableState.value as? State.Running ?: return false
		if (pendingService != id || current.id != id || current.kind != kind) return false
		pendingService = null
		return true
	}

	@Synchronized
	fun update(
		id: Long,
		progress: Progress,
		@StringRes stageRes: Int? = null,
	) {
		val current = mutableState.value as? State.Running ?: return
		if (current.id != id) return
		mutableState.value = current.copy(stageRes = stageRes ?: current.stageRes, progress = progress)
	}

	@Synchronized
	fun updateDetails(
		id: Long,
		@StringRes stageRes: Int,
		details: String?,
	) {
		val current = mutableState.value as? State.Running ?: return
		if (current.id != id) return
		mutableState.value = current.copy(stageRes = stageRes, details = details)
	}

	fun updateStage(
		id: Long,
		@StringRes stageRes: Int,
		progress: Progress = Progress.INDETERMINATE,
	) {
		update(id, progress, stageRes)
	}

	fun success(id: Long, details: String? = null) = finish(id, Outcome.SUCCESS, details)

	fun cancelled(id: Long, details: String? = null) = finish(id, Outcome.CANCELLED, details)

	fun failed(id: Long, error: Throwable, details: String? = null) = finish(id, Outcome.FAILED, details, error)

	@Synchronized
	private fun finish(id: Long, outcome: Outcome, details: String?, error: Throwable? = null) {
		val current = mutableState.value as? State.Running ?: return
		if (current.id != id) return
		pendingService = null
		val root = error?.let { generateSequence(it) { cause -> cause.cause }.last() }
		mutableState.value = State.Finished(
			id = id,
			kind = current.kind,
			outcome = outcome,
			stageRes = current.stageRes,
			details = details,
			errorType = root?.javaClass?.let { it.simpleName.ifBlank { it.name } },
			errorMessage = root?.message?.takeIf { it.isNotBlank() },
			errorLocation = error?.let(::findErrorLocation),
		)
	}

	@Synchronized
	fun acknowledge(id: Long) {
		val current = mutableState.value as? State.Finished ?: return
		if (current.id == id) mutableState.value = State.Idle
	}

	private fun findErrorLocation(error: Throwable): String? {
		val chain = generateSequence(error) { it.cause }.toList().asReversed()
		val frame = chain.asSequence()
			.flatMap { it.stackTrace.asSequence() }
			.firstOrNull { it.className.startsWith("org.koitharu.kotatsu.") }
			?: chain.asSequence().flatMap { it.stackTrace.asSequence() }.firstOrNull()
			?: return null
		val file = frame.fileName ?: frame.className.substringAfterLast('.')
		return if (frame.lineNumber > 0) {
			"$file:${frame.lineNumber} — ${frame.className}.${frame.methodName}"
		} else {
			"$file — ${frame.className}.${frame.methodName}"
		}
	}
}
