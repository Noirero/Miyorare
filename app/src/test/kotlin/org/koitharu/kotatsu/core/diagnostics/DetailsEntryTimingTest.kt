package org.koitharu.kotatsu.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsEntryTimingTest {
	@Test fun onlyConfirmedPublicMatchingContentCanPublish() {
		fun canExport(normal: Boolean = true, classified: Boolean = true, matching: Boolean = true,
			safe: Boolean = true, incognito: Boolean = false, secure: Boolean = false) =
			DetailsEntryTiming.canExport(normal, classified, matching, safe, incognito, secure)
		assertTrue(canExport())
		assertFalse(canExport(normal = false))
		assertFalse(canExport(classified = false))
		assertFalse(canExport(matching = false))
		assertFalse(canExport(safe = false))
		assertFalse(canExport(incognito = true))
		assertFalse(canExport(secure = true))
	}

	@Test fun distinguishesGateFromCompositionAndProtectedDrawWithoutPublishingEarly() {
		var now = 20_000_000L
		val timing = DetailsEntryTiming("recording", 0L) { now }
		now = 50_000_000L
		timing.activityReady()
		now = 70_000_000L
		timing.composition(true, false, false, false)
		now = 85_000_000L
		assertNull(timing.preDraw(false))
		now = 120_000_000L
		timing.composition(true, true, false, false)
		now = 180_000_000L
		timing.composition(true, true, true, true)
		now = 200_000_000L
		assertNull(timing.preDraw(false))
		now = 230_000_000L
		val sample = requireNotNull(timing.preDraw(true))
		assertEquals(DetailsEntryTiming.Sample(20, 50, 70, 70, 120, 180, 70, 180, 85, 200, 230), sample)
		assertEquals("activity_ms=20 ready_ms=50 compose_ms=70 details_ms=70 style_ms=120 membership_ms=180 " +
			"gate_ms=70 content_ms=180 draw_ms=85 content_draw_ms=200 public_draw_ms=230", sample.fields())
		assertNull(timing.preDraw(true))
	}

	@Test fun noContentOrExpiredEntryCannotPublish() {
		var now = 0L
		val timing = DetailsEntryTiming("recording", 0L) { now }
		timing.composition(false, true, false, false)
		assertNull(timing.preDraw(true))
		now = 10_001_000_000L
		timing.composition(true, true, true, true)
		assertTrue(timing.expired())
		assertNull(timing.preDraw(true))
	}
}
