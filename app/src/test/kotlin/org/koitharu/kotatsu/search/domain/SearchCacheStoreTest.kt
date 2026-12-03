package org.koitharu.kotatsu.search.domain

import org.junit.Assert.*
import org.junit.Test

class SearchCacheStoreTest {
	@Test fun policyTransitionsAndAbaRetireCapturedResults() {
		var disabled = false
		val store = SearchCacheStore<String, String>({ 0L }) { disabled }
		val a = store.capture()
		assertTrue(store.putIfCurrent("title", a, "mixed") { true })
		disabled = true
		store.policyChanged()
		val b = store.capture()
		assertTrue(b.nsfwDisabled)
		assertNull(store.get("title", b))
		assertFalse(store.putIfCurrent("title", a, "late mixed") { true })
		assertTrue(store.putIfCurrent("title", b, "safe") { true })
		disabled = false
		store.policyChanged()
		val nextA = store.capture()
		assertFalse(nextA.nsfwDisabled)
		assertNull(store.get("title", nextA))
		assertFalse(store.putIfCurrent("title", a, "late A") { true })
		assertFalse(store.putIfCurrent("title", b, "late B") { true })
		assertTrue(store.putIfCurrent("title", nextA, "fresh mixed") { true })
		assertEquals("fresh mixed", store.get("title", nextA))
	}

	@Test fun currentPolicyReadAlsoRejectsMissedNotification() {
		var disabled = false
		val store = SearchCacheStore<String, String>({ 0L }) { disabled }
		val a = store.capture()
		assertTrue(store.putIfCurrent("title", a, "mixed") { true })
		disabled = true
		assertNull(store.get("title", a))
		assertFalse(store.putIfCurrent("title", a, "late mixed") { true })
		val b = store.capture()
		assertTrue(b.nsfwDisabled)
		assertFalse(store.putIfCurrent("title", b, "cancelled") { false })
		assertNull(store.get("title", b))
	}

	@Test fun ttlAndAccessOrderedCapacityAreUnchanged() {
		var now = 0L
		val store = SearchCacheStore<Int, String>({ now }) { false }
		val policy = store.capture()
		for (i in 0 until 96) assertTrue(store.putIfCurrent(i, policy, "item $i") { true })
		assertEquals("item 0", store.get(0, policy))
		assertTrue(store.putIfCurrent(96, policy, "new") { true })
		assertNull(store.get(1, policy))
		now = 90_000L
		assertEquals("item 0", store.get(0, policy))
		now++
		assertNull(store.get(0, policy))
	}
}
