package org.koitharu.kotatsu.search.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Session ownership is not part of a remote semantic cache key. */
internal class SearchExecutionOwner {
	private val publicationLock = Any()
	private val executionLock = Mutex()
	private var epoch = 0L

	fun begin(reset: () -> Unit): Long = synchronized(publicationLock) {
		val token = ++epoch
		reset()
		token
	}

	fun retire() = synchronized(publicationLock) { epoch += 1 }

	fun isCurrent(token: Long): Boolean = synchronized(publicationLock) { epoch == token }

	fun publish(token: Long, update: () -> Unit): Boolean = synchronized(publicationLock) {
		if (epoch != token) return@synchronized false
		update()
		true
	}

	suspend fun run(token: Long, block: suspend CoroutineScope.() -> Unit) {
		executionLock.withLock {
			if (!isCurrent(token)) return@withLock
			currentCoroutineContext().ensureActive()
			// Hold the barrier until every child has actually drained, even on cancellation.
			coroutineScope(block)
		}
	}
}
