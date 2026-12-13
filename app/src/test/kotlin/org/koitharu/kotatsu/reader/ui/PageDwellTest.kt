package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PageDwellTest {
	@Test fun backgroundTimeDoesNotCompleteThePageDelay() {
		val dwell = PageDwell()
		dwell.reset(0)
		dwell.pause(2_000)
		dwell.pause(16_000)
		assertEquals(2_000L, dwell.elapsed(17_000))
		assertEquals(9_999L, dwell.elapsed(24_999))
		assertEquals(10_000L, dwell.elapsed(25_000))
	}

	@Test fun progressAndTouchDiscardPreviousDwell() {
		val dwell = PageDwell()
		dwell.reset(0)
		assertEquals(10_000L, dwell.elapsed(10_000))
		dwell.reset(11_000)
		assertEquals(1_000L, dwell.elapsed(12_000))
		dwell.pause(12_000)
		dwell.reset()
		assertEquals(0L, dwell.elapsed(30_000))
	}
}
