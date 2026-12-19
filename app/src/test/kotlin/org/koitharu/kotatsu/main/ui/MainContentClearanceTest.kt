package org.koitharu.kotatsu.main.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.explore.ui.explorePageClearance

class MainContentClearanceTest {
	@Test fun overlayHeightIncludesSystemPaddingAndFollowsTranslation() {
		assertEquals(168, mainContentClearance(48, 1920, 1920, 1752))
		assertEquals(220, mainContentClearance(48, 1920, 1920, 1700))
		assertEquals(80, mainContentClearance(48, 1920, 1920, 1840))
		assertEquals(48, mainContentClearance(48, 1920, 1920, 1920))
		assertEquals(0, mainContentClearance(48, 1920, 1700, 1700))
		assertEquals(32, mainContentClearance(32, 800, 800, null))
		assertEquals(0, mainContentClearance(0, 800, 800, null))
		assertEquals(48, mainContentClearance(48, 0, 0, 0))
	}

	@Test fun lastRowAndBothRailHitAreasStayAboveTheBarEvenWithTwoExpandedHeaders() {
		for (window in listOf(780, 1920)) for (bar in listOf(null, window - 82, window - 165, window)) {
			val safe = minOf(window - 32, bar ?: window)
			for (offset in listOf(0, 106)) {
				val bottom = window + offset
				val inset = mainContentClearance(32, window, bottom, bar)
				assertEquals(safe, bottom - inset)
				assertTrue(bottom - inset - 12 < safe)
				for (header in listOf(0, 140)) {
					val entry = explorePageClearance(inset, window, window + header, 16)
					assertEquals(safe - 16, bottom + header - entry)
				}
			}
		}
	}
}
