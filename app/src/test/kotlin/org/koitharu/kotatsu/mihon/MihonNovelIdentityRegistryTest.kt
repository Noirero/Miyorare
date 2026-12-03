package org.koitharu.kotatsu.mihon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MihonNovelIdentityRegistryTest {

	@Test
	fun historicalIdentitySurvivesAbsentObservationsAndFreshRegistry() {
		var persisted = setOf(1L)
		var writes = 0
		val registry = MihonNovelIdentityRegistry(persisted)
		fun scan(vararg observations: Pair<Long, Boolean>) {
			registry.prepare(observations.toList(), observations.toMap()) { persisted = it; writes++ }
			registry.publish()
		}
		assertTrue(registry.contains(1L))
		scan(2L to true, 3L to true, 4L to false)
		assertEquals(setOf(1L, 2L, 3L), persisted)
		scan()
		scan(2L to true)
		assertEquals(1, writes)
		assertEquals(persisted, registry.state.value.knownNovelIds)
		val fresh = MihonNovelIdentityRegistry(persisted)
		assertTrue(fresh.contains(3L))
		assertFalse(fresh.contains(4L))
	}

	@Test
	fun conflictIsVisibleWithoutErasingOrInventingHistory() {
		val registry = MihonNovelIdentityRegistry(setOf(1L))
		fun scan(vararg observations: Pair<Long, Boolean>) {
			registry.prepare(observations.toList(), observations.toMap()) {}
			registry.publish()
		}
		scan(2L to false)
		scan(1L to false, 2L to true, 3L to true, 3L to false)
		assertEquals(setOf(1L, 2L, 3L), registry.state.value.conflictingIds)
		assertEquals(setOf(1L), registry.state.value.knownNovelIds)
		assertEquals(mapOf(1L to false, 2L to true, 3L to false), registry.state.value.liveConflictTypes)
		scan()
		assertEquals(setOf(1L), registry.state.value.knownNovelIds)
		assertTrue(registry.state.value.liveConflictTypes.isEmpty())
		assertEquals(setOf(1L, 2L, 3L), registry.state.value.conflictingIds)
	}

	@Test
	fun persistedIdentityIsAvailableBeforeChangeSignal() {
		val registry = MihonNovelIdentityRegistry()
		var persisted = emptySet<Long>()
		registry.prepare(listOf(1L to true), mapOf(1L to true)) { persisted = it }
		assertEquals(setOf(1L), persisted)
		assertTrue(registry.contains(1L))
		assertTrue(registry.state.value.knownNovelIds.isEmpty())
		registry.publish()
		assertEquals(persisted, registry.state.value.knownNovelIds)
	}
	@Test fun obsoleteIdentitySnapshotCannotPublishAcrossPreparedOrCommittedChanges() {
		val registry = MihonNovelIdentityRegistry()
		val old = registry.state.value
		assertTrue(registry.publishIfCurrent(old) {})
		registry.prepare(listOf(42L to true), mapOf(42L to true)) {}
		assertFalse(registry.publishIfCurrent(old) { error("Published while identity transition pending") })
		registry.publish()
		assertFalse(registry.publishIfCurrent(old) { error("Published obsolete identity") })
		assertTrue(registry.publishIfCurrent(registry.state.value) {})
	}

}
