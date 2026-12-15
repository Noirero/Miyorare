package org.koitharu.kotatsu.widget.stats

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class StatsSnapshotTest {
	private val zone = ZoneId.of("America/New_York")
	private val monday = LocalDate.of(2026, 11, 2)
	private fun LocalDate.at(hour: Int, minute: Int = 0) = atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

	@Test fun streakDoesNotResetOnMondayAndStopsAtFirstGap() = runBlocking {
		suspend fun snapshot(today: LocalDate, offsets: List<Int>): StatsSnapshot {
			val starts = offsets.map { monday.plusDays(it.toLong()).at(10) }
			val week = ReadingWeek(today.at(12), zone)
			starts.forEach { week.add(it, 60_000) }
			return week.snapshot { from, end -> starts.filter { it in from until end } }
		}
		val beforeReading = snapshot(monday, listOf(-2, -1))
		assertEquals(0L, beforeReading.weekMillis)
		assertEquals(2, beforeReading.streakDays)
		assertTrue(beforeReading.hasAny)
		val tuesday = snapshot(monday.plusDays(1), listOf(-3, -1, 0, 0, 1))
		assertEquals(3, tuesday.streakDays)
		assertEquals(180_000L, tuesday.weekMillis)
		assertEquals(0, snapshot(monday, listOf(-2)).streakDays)
		assertEquals(62, snapshot(monday, (-61..0).toList()).streakDays)
	}

	@Test fun actualMidnightsBoundShortNormalAndLongWeeks() = runBlocking {
		for ((date, hours) in listOf("2026-03-08" to 167, "2026-05-17" to 168, "2026-11-01" to 169)) {
			val sunday = LocalDate.parse(date)
			val now = sunday.at(23, 55)
			val week = ReadingWeek(now, zone)
			week.add(week.start - 60_000, 120_000)
			week.add(sunday.minusDays(1).at(23, 55), 600_000)
			week.add(sunday.at(23, 15), 600_000)
			week.add(sunday.at(23, 50), 600_000)
			week.add(sunday.at(23, 56), 600_000)
			val result = week.snapshot { _, _ -> listOf(sunday.minusDays(1).at(23, 55)) }
			assertEquals(hours * 3_600_000L, sunday.plusDays(1).at(0) - week.start)
			assertEquals(6, result.todayBucket)
			assertEquals(20 * 60_000L, result.todayMillis)
			assertEquals(26 * 60_000L, result.weekMillis)
			assertEquals(5 * 60_000L, result.dailyMillis[5])
			assertEquals(1, result.streakDays)
		}
	}
}
