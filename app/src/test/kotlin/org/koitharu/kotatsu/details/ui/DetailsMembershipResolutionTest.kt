package org.koitharu.kotatsu.details.ui

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DetailsMembershipResolutionTest {

	private class QueuedDispatcher : CoroutineDispatcher() {
		private val queue = ArrayDeque<Runnable>()
		override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
		fun drain() {
			while (queue.isNotEmpty()) queue.removeFirst().run()
		}
	}

	@Test
	fun replacementWhileMainIsBusyRejectsOldNormalProof() = runTest {
		val worker = QueuedDispatcher()
		val actual = MutableStateFlow<Long?>(12L)
		val old = CompletableDeferred<Boolean?>()
		val replacement = CompletableDeferred<Boolean?>()
		val membership = startDetailsMembershipResolution(
			backgroundScope, 12L, MutableStateFlow(Unit),
			{ if (it == 12L) old.await() else replacement.await() }, { actual }, { it }, worker,
		)
		worker.drain()
		actual.value = 13L
		old.complete(false)
		worker.drain()
		assertEquals(DetailsMembership(13L), membership.value)
		replacement.complete(true)
		worker.drain()
		assertEquals(DetailsMembership(13L, PrivateContentState.PRIVATE, false), membership.value)
	}

	@Test
	fun firstRendererUsesCompletedMatchingLookupWhileActivityIsStillSettingUp() = runTest {
		val worker = QueuedDispatcher()
		val actual = MutableStateFlow<Long?>(12L)
		val answer = CompletableDeferred<Boolean?>()
		val membership = startDetailsMembershipResolution(
			scope = backgroundScope, navigationId = 12L, invalidations = MutableStateFlow(Unit),
			resolvePrivateOnly = { answer.await() }, details = { actual }, detailsId = { it },
			lookupDispatcher = worker,
		)
		val style = MangaDetailsVisualStyle.NEXUS
		worker.drain()
		assertNull(membership.value.presentationStyle(12L, true, style, false))
		answer.complete(false)
		worker.drain()
		assertEquals(style, membership.value.presentationStyle(12L, true, style, false))
	}

	@Test
	fun cachedReopenWithLookupReadyDuringInitializationSelectsNexusOnFirstPresentation() = runTest {
		val style = MangaDetailsVisualStyle.NEXUS
		var lookups = 0
		repeat(2) { visit ->
			val actual = MutableStateFlow(12L)
			val membership = startDetailsMembershipResolution(
				scope = backgroundScope,
				navigationId = actual.value,
				invalidations = MutableStateFlow(Unit),
				resolvePrivateOnly = { lookups++; false },
				details = {
					// Let the scheduled lookup finish during synchronous ViewModel initialization.
					runCurrent()
					actual
				},
				detailsId = { it },
				lookupDispatcher = StandardTestDispatcher(testScheduler),
			)
			// Before running another collector turn, the UI must choose Nexus directly.
			assertEquals(style, membership.value.presentationStyle(actual.value, true, style, false))
			assertEquals(visit + 1, lookups)
		}
	}

	@Test
	fun navigationHintResolvesBeforeDetailsWithoutDuplicateLookupOnMatch() = runTest {
		val actual = MutableStateFlow<Long?>(null)
		val calls = mutableListOf<Long>()
		val membership = startDetailsMembershipResolution(
			scope = backgroundScope,
			navigationId = 12L,
			invalidations = MutableStateFlow(0),
			resolvePrivateOnly = { calls += it; false },
			details = { actual },
			detailsId = { it },
			lookupDispatcher = StandardTestDispatcher(testScheduler),
		)
		runCurrent()
		assertEquals(listOf(12L), calls)
		assertEquals(DetailsMembership(null), membership.value)

		actual.value = 12L
		runCurrent()
		assertEquals(DetailsMembership(12L, PrivateContentState.NORMAL, false), membership.value)
		assertEquals(MangaDetailsVisualStyle.NEXUS, membership.value.presentationStyle(12L, true, MangaDetailsVisualStyle.NEXUS, false))
		assertEquals(listOf(12L), calls)
	}

	@Test
	fun mismatchedHintCannotAuthorizeTheActualSubject() = runTest {
		val actual = MutableStateFlow<Long?>(null)
		val gate = CompletableDeferred<Boolean?>()
		val calls = mutableListOf<Long>()
		val membership = startDetailsMembershipResolution(
			scope = backgroundScope,
			navigationId = 12L,
			invalidations = MutableStateFlow(0),
			resolvePrivateOnly = { calls += it; if (it == 12L) false else gate.await() },
			details = { actual },
			detailsId = { it },
			lookupDispatcher = StandardTestDispatcher(testScheduler),
		)
		runCurrent()
		actual.value = 13L
		runCurrent()
		assertEquals(listOf(12L, 13L), calls)
		assertEquals(DetailsMembership(13L), membership.value)
		assertNull(membership.value.presentationStyle(13L, true, MangaDetailsVisualStyle.NEXUS, false))
		gate.complete(true)
		runCurrent()
		assertEquals(DetailsMembership(13L, PrivateContentState.PRIVATE, false), membership.value)
		assertEquals(MangaDetailsVisualStyle.CLASSIC, membership.value.presentationStyle(13L, true, MangaDetailsVisualStyle.NEXUS, false))
	}

	@Test
	fun databaseInvalidationRetiresTheProofAndPreservesFailedLookupFallback() = runTest {
		val actual = MutableStateFlow<Long?>(12L)
		val invalidations = MutableStateFlow(0)
		val gate = CompletableDeferred<Boolean?>()
		var calls = 0
		val membership = startDetailsMembershipResolution(
			scope = backgroundScope,
			navigationId = 12L,
			invalidations = invalidations,
			resolvePrivateOnly = { if (++calls == 1) false else gate.await() },
			details = { actual },
			detailsId = { it },
			lookupDispatcher = StandardTestDispatcher(testScheduler),
		)
		runCurrent()
		assertEquals(DetailsMembership(12L, PrivateContentState.NORMAL, false), membership.value)
		invalidations.value++
		runCurrent()
		assertEquals(DetailsMembership(12L), membership.value)
		gate.complete(null)
		runCurrent()
		assertEquals(DetailsMembership(12L, PrivateContentState.UNKNOWN, false), membership.value)
		assertEquals(MangaDetailsVisualStyle.CLASSIC, membership.value.presentationStyle(12L, true, MangaDetailsVisualStyle.NEXUS, false))
	}

	@Test
	fun missingHintAndSubjectReplacementCancelObsoleteWork() = runTest {
		val actual = MutableStateFlow<Long?>(null)
		val gate = CompletableDeferred<Boolean?>()
		val calls = mutableListOf<Long>()
		var cancelled = false
		val membership = startDetailsMembershipResolution(
			scope = backgroundScope,
			navigationId = null,
			invalidations = MutableStateFlow(0),
			resolvePrivateOnly = {
				calls += it
				if (it == 12L && calls.size == 1) {
					try { gate.await() } finally { cancelled = true }
				} else false
			},
			details = { actual },
			detailsId = { it },
			lookupDispatcher = StandardTestDispatcher(testScheduler),
		)
		runCurrent()
		assertTrue(calls.isEmpty())
		actual.value = 12L
		runCurrent()
		assertEquals(DetailsMembership(12L), membership.value)
		actual.value = 13L
		runCurrent()
		assertTrue(cancelled)
		assertEquals(DetailsMembership(13L, PrivateContentState.NORMAL, false), membership.value)
		actual.value = null
		runCurrent()
		assertEquals(DetailsMembership(null), membership.value)
		actual.value = 12L
		runCurrent()
		assertEquals(listOf(12L, 13L, 12L), calls)
		assertEquals(DetailsMembership(12L, PrivateContentState.NORMAL, false), membership.value)
	}
}
