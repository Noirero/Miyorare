package org.koitharu.kotatsu.readerjourney.domain

/** Only award amounts and dates cross the UI boundary. The ledger stores one row per chapter. */
data class JourneyHistoryRow(
	val novel: Boolean,
	val completions: Int,
	val xp: Long,
	val firstAt: Long,
	val latestAt: Long,
) {
	val rereadXp: Long
		get() = (completions.coerceIn(1, 1 + ReaderJourneyRules.MAX_REREAD_AWARDS) - 1)
			.times(ReaderJourneyRules.REREAD_XP.toLong()).coerceAtMost(xp.coerceAtLeast(0))
	val firstXp: Long get() = xp - rereadXp
}

data class JourneyHistory(
	val total: Long = 0,
	val mangaXp: Long = 0,
	val novelXp: Long = 0,
	val rereadXp: Long = 0,
	val recent: List<JourneyHistoryRow> = emptyList(),
) {
	val carriedXp: Long get() = (total - mangaXp - novelXp - rereadXp).coerceAtLeast(0)
}

val ReaderJourneyProgress.nextRank: ReaderRank?
	get() = ReaderRank.entries.firstOrNull { it.minLevel > level }

val ReaderJourneyProgress.xpUntilNextRank: Long?
	get() = nextRank?.let { target ->
		(level until target.minLevel).sumOf(ReaderJourneyRules::xpRequiredForNextLevel) - xpIntoLevel
	}
