package org.koitharu.kotatsu.search.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Session ownership is not part of a remote semantic cache key. */
internal class SearchExecutionOwner(private val drainGraceMillis: Long = DRAIN_GRACE_MILLIS) {
	private val publicationLock = Any()
	private val executionLock = Mutex()
	private var epoch = 0L
	private var currentJob: Job? = null

	fun begin(reset: () -> Unit): Long = checkNotNull(replace(null, reset))

	/** Dependency changes and retries may replace only their own active session. */
	fun restart(token: Long, reset: () -> Unit): Long? = replace(token, reset)

	private fun replace(expected: Long?, reset: () -> Unit): Long? {
		val (token, previous) = synchronized(publicationLock) {
			if (expected != null && epoch != expected) return null
			val old = currentJob
			currentJob = null
			val token = ++epoch
			reset()
			token to old
		}
		previous?.cancel()
		return token
	}

	/** Registration may race replacement, but an obsolete job cannot acquire ownership. */
	fun attach(token: Long, job: Job) {
		val accepted = synchronized(publicationLock) {
			if (epoch != token) false else {
				currentJob = job
				true
			}
		}
		if (!accepted) job.cancel()
		else job.invokeOnCompletion {
			synchronized(publicationLock) {
				if (currentJob === job) currentJob = null
			}
		}
	}

	fun retire(token: Long) {
		val previous = synchronized(publicationLock) {
			if (epoch != token) return
			epoch += 1
			currentJob.also { currentJob = null }
		}
		previous?.cancel()
	}

	fun retire() {
		val previous = synchronized(publicationLock) {
			epoch += 1
			currentJob.also { currentJob = null }
		}
		previous?.cancel()
	}

	fun isCurrent(token: Long): Boolean = synchronized(publicationLock) { epoch == token }

	fun publish(token: Long, update: () -> Unit): Boolean = synchronized(publicationLock) {
		if (epoch != token) return@synchronized false
		update()
		true
	}

	suspend fun run(token: Long, block: suspend CoroutineScope.() -> Unit) {
		executionLock.withLock {
			if (!isCurrent(token)) return@withLock
			val context = currentCoroutineContext()
			context.ensureActive()
			// Hold the barrier until every child has actually drained, even on cancellation.
			// The drain is bounded: a provider invocation that ignores cancellation must not
			// wedge every later search for the rest of the process lifetime. A child abandoned
			// this way stays fenced by the epoch checks in publish().
			val supervisor = SupervisorJob(context[Job])
			val execution = CoroutineScope(context + supervisor).async { coroutineScope(block) }
			try {
				execution.await()
			} catch (cancelled: CancellationException) {
				withContext(NonCancellable) {
					withTimeoutOrNull(drainGraceMillis) { execution.join() }
				}
				throw cancelled
			} finally {
				// A standalone supervisor never completes on its own; without this the
				// caller's job would wait for it forever even after the execution drained.
				supervisor.complete()
			}
		}
	}
	/** Only Global Search Activities share this owner; other helper consumers retain their own policy. */
	companion object {
		private const val DRAIN_GRACE_MILLIS = 10_000L

		val globalSearch = SearchExecutionOwner()
	}
}
