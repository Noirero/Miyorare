package org.koitharu.kotatsu.search.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchExecutionOwnerTest {

	@Test fun cancelledIntermediateRequestCannotReleaseThePreviousExecutionBarrier() = runBlocking {
		val owner = SearchExecutionOwner()
		val entered = CompletableDeferred<Unit>()
		val release = CompletableDeferred<Unit>()
		val drained = CompletableDeferred<Unit>()
		val a = owner.begin { }
		val first = launch {
			owner.run(a) {
				launch {
					withContext(NonCancellable) {
						entered.complete(Unit)
						release.await()
						drained.complete(Unit)
					}
				}
			}
		}
		try {
			withTimeout(5_000) {
				entered.await()
				val b = owner.begin { }
				first.cancel()
				val second = launch(start = CoroutineStart.UNDISPATCHED) {
					owner.run(b) { error("Superseded B must not execute") }
				}
				second.cancel()
				val c = owner.begin { }
				val thirdStarted = CompletableDeferred<Boolean>()
				val third = launch(start = CoroutineStart.UNDISPATCHED) {
					owner.run(c) { thirdStarted.complete(drained.isCompleted) }
				}
				assertFalse("C must not start while cancelled A still owns a child", thirdStarted.isCompleted)
				assertFalse(owner.publish(a) { error("Obsolete A publication") })
				assertFalse(owner.publish(b) { error("Obsolete B publication") })
				release.complete(Unit)
				assertTrue("C must observe child drain", thirdStarted.await())
				joinAll(first, second, third)
			}
		} finally {
			release.complete(Unit)
			first.join()
		}
	}

	@Test fun replacementCancelsAttachedJobAndObsoleteActivityCannotRetireNewOwner() = runBlocking {
		val owner = SearchExecutionOwner()
		val entered = CompletableDeferred<Unit>()
		val release = CompletableDeferred<Unit>()
		val drained = CompletableDeferred<Unit>()
		val a = owner.begin {}
		val first = launch {
			owner.run(a) {
				withContext(NonCancellable) {
					entered.complete(Unit)
					release.await()
					drained.complete(Unit)
				}
			}
		}
		owner.attach(a, first)
		try {
			withTimeout(5_000) {
				entered.await()
				val b = owner.begin {}
				assertTrue(first.isCancelled)
				val started = CompletableDeferred<Boolean>()
				val second = launch(start = CoroutineStart.UNDISPATCHED) {
					owner.run(b) { started.complete(drained.isCompleted) }
				}
				owner.attach(b, second)
				owner.retire(a)
				assertTrue(owner.isCurrent(b))
				assertFalse(second.isCancelled)
				assertFalse(started.isCompleted)
				assertFalse(owner.publish(a) { error("Obsolete Activity published") })
				release.complete(Unit)
				assertTrue(started.await())
				joinAll(first, second)
				val obsolete = launch(start = CoroutineStart.LAZY) { error("Obsolete job executed") }
				owner.attach(a, obsolete)
				assertTrue(obsolete.isCancelled)
				owner.retire(b)
				assertFalse(owner.isCurrent(b))
			}
		} finally {
			release.complete(Unit)
			first.join()
		}
	}

	@Test fun abandonedDrainReleasesTheBarrierForTheNextSession() = runBlocking {
		val owner = SearchExecutionOwner(drainGraceMillis = 100)
		val entered = CompletableDeferred<Unit>()
		val neverDrains = CompletableDeferred<Unit>()
		val detached = CoroutineScope(Job())
		val a = owner.begin { }
		val first = detached.launch {
			owner.run(a) {
				launch {
					withContext(NonCancellable) {
						entered.complete(Unit)
						neverDrains.await()
					}
				}
			}
		}
		entered.await()
		val b = owner.begin { }
		first.cancel()
		var executed = false
		withTimeout(5_000) { owner.run(b) { executed = true } }
		assertTrue("A session whose predecessor never drains must still execute", executed)
		detached.cancel()
	}

	@Test fun obsoleteRetryCannotResetOrReplaceReservedSuccessor() {
		val owner = SearchExecutionOwner()
		val first = owner.begin {}
		val successor = owner.begin {}
		assertNull(owner.restart(first) { error("Obsolete retry reset state") })
		assertTrue(owner.isCurrent(successor))
		val resumed = checkNotNull(owner.restart(successor) {})
		assertFalse(owner.isCurrent(successor))
		assertTrue(owner.isCurrent(resumed))
		assertNull(owner.restart(successor) { error("Obsolete reserved token") })
	}

	@Test fun semanticAbaDoesNotRestoreOldPublicationOwnership() {
		var published = "initial"
		val owner = SearchExecutionOwner()
		val a = owner.begin { published = "A" }
		val b = owner.begin { published = "B" }
		val nextA = owner.begin { published = "A" }
		assertFalse(owner.publish(a) { published = "old A" })
		assertFalse(owner.publish(b) { published = "old B" })
		assertTrue(owner.publish(nextA) { published = "new A" })
		assertEquals("new A", published)
		owner.retire()
		assertFalse(owner.publish(nextA) { published = "retired" })
		assertEquals("new A", published)
	}
}
