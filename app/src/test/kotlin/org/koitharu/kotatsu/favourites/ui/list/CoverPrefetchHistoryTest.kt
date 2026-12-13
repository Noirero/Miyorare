package org.koitharu.kotatsu.favourites.ui.list

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CoverPrefetchHistoryTest {
	@Test fun retryRequiresAnotherVisitAfterCooldownAndIsBounded() = runBlocking {
		var time = 0L
		val history = CoverPrefetchHistory(3) { time }
		val calls = mutableListOf<String>()
		suspend fun visit(key: String, success: Boolean) = history.attempt(key) {
			calls.add(key)
			success
		}
		visit("success", true)
		visit("offline", false)
		time = 29_999
		visit("offline", false)
		assertEquals(listOf("success", "offline"), calls)
		time++
		visit("offline", false)
		time += 60_000
		visit("offline", true)
		visit("success", true)
		assertEquals(listOf("success", "offline", "offline"), calls)
	}

	@Test fun cancellationDoesNotConsumeRetryAndActiveRequestsAreDeduplicated() = runBlocking {
		var time = 0L
		val history = CoverPrefetchHistory(1) { time }
		history.attempt("old") { false }
		time = 30_000
		val cancelled = CancellationException()
		assertSame(cancelled, runCatching {
			history.attempt("old") {
				history.attempt("old") { error("duplicate") }
				throw cancelled
			}
		}.exceptionOrNull())
		val calls = mutableListOf<String>()
		for (key in listOf("old", "old", "new", "old")) history.attempt(key) { calls.add(key) }
		assertEquals(listOf("old", "new", "old"), calls)
	}
}
