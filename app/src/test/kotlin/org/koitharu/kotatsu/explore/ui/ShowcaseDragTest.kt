package org.koitharu.kotatsu.explore.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowcaseDragTest {
	@Test
	fun bothPagesFollowTheFingerAndPartialReleaseNeverChangesPage() {
		for (returning in listOf(false, true)) {
			val drag = ShowcaseDrag(returning, 240f)
			val end = if (returning) -240f else 240f
			assertEquals(0.5f, drag.position(end / 2), 0f)
			for (delta in listOf(-end, 0f, end / 2, end * 0.999f)) {
				assertEquals(returning, drag.destination(delta, false))
			}
			assertEquals(returning, drag.destination(end, true))
			assertEquals(!returning, drag.destination(end, false))
			assertEquals(!returning, drag.destination(2 * end, false))
		}
	}

	@Test
	fun retreatFromEndpointBeforeReleaseCancels() {
		val opening = ShowcaseDrag(false, 80f)
		assertEquals(1f, opening.position(80f), 0f)
		assertFalse(opening.destination(79f, false))
		val returning = ShowcaseDrag(true, 80f)
		assertEquals(0f, returning.position(-80f), 0f)
		assertTrue(returning.destination(-79f, false))
	}
}
