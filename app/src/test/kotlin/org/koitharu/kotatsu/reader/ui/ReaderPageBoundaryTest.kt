package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.koitharu.kotatsu.reader.ui.pager.doublepage.spreadAnchor
import org.koitharu.kotatsu.reader.ui.pager.doublepage.relativeSpread
import org.koitharu.kotatsu.reader.ui.pager.webtoon.hasPageRemainder

class ReaderPageBoundaryTest {
	@Test fun reversedAdvanceMovesExactlyOnePhysicalPair() {
		assertEquals(4, relativeSpread(6, -1))
		assertEquals(2, relativeSpread(4, -1))
		assertEquals(6, relativeSpread(4, 1))
	}

	@Test fun anchorMatchesLowerLogicalPage() {
		for (count in 1..12) for (first in 0 until count step 2) {
			assertEquals(first, spreadAnchor(first, count, false))
			val logical = count - 1 - spreadAnchor(first, count, true)
			assertEquals((count - 2 - first).coerceAtLeast(0), logical)
		}
	}

	@Test fun oneTallPageHasTwoDifferentBoundaries() {
		for (offset in listOf(0, 1800, 4000)) {
			assertEquals(offset < 4000, hasPageRemainder(1, 0, 2000, 2000, offset, 4000))
			assertEquals(offset > 0, hasPageRemainder(-1, 0, 2000, 2000, offset, 4000))
		}
		assertEquals(true, hasPageRemainder(1, 200, 2200, 2000, 0, 0))
		assertEquals(true, hasPageRemainder(-1, -200, 1800, 2000, 0, 0))
	}
}
