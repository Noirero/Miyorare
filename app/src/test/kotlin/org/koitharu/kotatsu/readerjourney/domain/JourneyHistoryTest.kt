package org.koitharu.kotatsu.readerjourney.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JourneyHistoryTest {
	@Test fun allRankPreviewsRespectThresholdsAndStopAtLegend() {
		assertEquals(listOf(1, 5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100), ReaderRank.entries.map { it.minLevel })
		for (rank in ReaderRank.entries.drop(1)) {
			val threshold = (1 until rank.minLevel).sumOf(ReaderJourneyRules::xpRequiredForNextLevel)
			val before = ReaderJourneyRules.progress(threshold - 1)
			assertEquals(rank, before.nextRank)
			assertEquals(1L, before.xpUntilNextRank)
			assertEquals(rank, ReaderJourneyRules.progress(threshold).rank)
		}
		assertNull(ReaderJourneyRules.progress(Long.MAX_VALUE).xpUntilNextRank)
	}

	@Test fun groupedAwardsReconcileEveryReadingTierWithoutInventingDates() {
		for (base in listOf(8L, 10L, 12L, 15L, 20L)) {
			for (rereads in 0..3) {
				val row = JourneyHistoryRow(base != 10L, 1 + rereads, base + rereads, 100, 200)
				assertEquals(rereads.toLong(), row.rereadXp)
				assertEquals(base, row.firstXp)
			}
		}
		assertEquals(101L, JourneyHistory(134, 10, 20, 3).carriedXp)
		assertEquals(0L, JourneyHistory().carriedXp)
	}
}
