package org.koitharu.kotatsu.search.ui.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalSearchRemotePlanStateTest {

	@Test
	fun `no eligible source differs from a source excluded by filters`() {
		assertEquals(GlobalSearchRemoteAvailability.NO_ELIGIBLE_SOURCES,
			GlobalSearchRemotePlanState.fromSources(0, 0).availability)
		assertEquals(GlobalSearchRemoteAvailability.FILTERED_OUT,
			GlobalSearchRemotePlanState.fromSources(3, 0).availability)
		assertEquals(GlobalSearchRemoteAvailability.SELECTED,
			GlobalSearchRemotePlanState.fromSources(3, 2).availability)
	}

	@Test
	fun `all remote failures require a completed nonempty selected plan`() {
		val plan = GlobalSearchRemotePlanState.fromSources(3, 2)
		assertFalse(plan.allRemoteFailed(loading = true, failedCount = 2))
		assertFalse(plan.allRemoteFailed(loading = false, failedCount = 1))
		assertFalse(plan.allRemoteFailed(loading = false, failedCount = 0))
		assertTrue(plan.allRemoteFailed(loading = false, failedCount = 2))
		assertFalse(plan.allRemoteFailed(loading = false, failedCount = 3))
	}

	@Test
	fun `local only and unavailable plans never report all remote sources failed`() {
		for (availability in GlobalSearchRemoteAvailability.entries.filter { it != GlobalSearchRemoteAvailability.SELECTED }) {
			assertFalse(GlobalSearchRemotePlanState(availability).allRemoteFailed(loading = false, failedCount = 0))
			assertFalse(GlobalSearchRemotePlanState(availability).allRemoteFailed(loading = false, failedCount = 2))
		}
	}
}
