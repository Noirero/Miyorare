package org.koitharu.kotatsu.suggestions.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SuggestionPagesTest {
	@Test fun distinguishTotalFailureFromSuccessfulEmptyOrSkipped() = runBlocking {
		assertNull(flowOf<List<Int>?>(null, null).collectSuggestionPages(4))
		assertEquals(emptyList<Int>(), flowOf<List<Int>?>(null, emptyList()).collectSuggestionPages(4))
		assertEquals(emptyList<Int>(), flowOf<List<Int>?>().collectSuggestionPages(4))
	}

	@Test fun partialSuccessKeepsTheLimitAndStopsCollection() = runBlocking {
		val pages = flow<List<Int>?> {
			emit(null)
			emit(listOf(1, 2, 3))
			error("Collected past the limit")
		}
		assertEquals(listOf(1, 2), pages.collectSuggestionPages(2))
	}

	@Test fun cancellationDoesNotBecomeAnEmptyPage() = runBlocking {
		val cancelled = CancellationException()
		val pages = flow<List<Int>?> { throw cancelled }
		assertSame(cancelled, runCatching { pages.collectSuggestionPages(1) }.exceptionOrNull())
	}
}
