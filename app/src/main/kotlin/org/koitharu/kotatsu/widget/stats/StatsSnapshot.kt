package org.koitharu.kotatsu.widget.stats

import androidx.room.withTransaction
import org.koitharu.kotatsu.core.db.MangaDatabase
import java.time.Instant
import java.time.ZoneId

data class StatsSnapshot(
	val todayMillis: Long,
	val weekMillis: Long,
	val streakDays: Int,
	val dailyMillis: LongArray,
	val todayBucket: Int,
) {
	val hasAny: Boolean get() = weekMillis > 0 || streakDays >= 2
}

suspend fun MangaDatabase.loadStatsSnapshot(): StatsSnapshot = withTransaction {
	val dao = getStatsDao()
	val week = ReadingWeek(System.currentTimeMillis(), ZoneId.systemDefault())
	for (entry in dao.getDurationEntriesIntersecting(week.start)) {
		week.add(entry.startedAt, entry.duration)
	}
	week.snapshot(dao::getSessionStarts)
}

internal class ReadingWeek(private val now: Long, private val zone: ZoneId) {
	private val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
	private val todayBucket = today.dayOfWeek.value - 1
	private val daily = LongArray(7)
	private val boundaries = LongArray(8) {
		today.plusDays((it - todayBucket).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
	}
	val start: Long get() = boundaries.first()

	fun add(startedAt: Long, duration: Long) {
		if (duration <= 0 || startedAt >= now) return
		val end = minOf(startedAt, Long.MAX_VALUE - duration) + duration
		for (day in 0..todayBucket) {
			val from = maxOf(startedAt, boundaries[day])
			val until = minOf(end, now, boundaries[day + 1])
			if (until > from) daily[day] += until - from
		}
	}

	// Streaks use session start dates, not the days a long session overlaps.
	suspend fun snapshot(starts: suspend (Long, Long) -> List<Long>): StatsSnapshot {
		var day = today
		var until = now + 1
		var streak = 0
		while (true) {
			val first = day.minusDays(27)
			val from = first.atStartOfDay(zone).toInstant().toEpochMilli()
			val dates = starts(from, until).mapTo(HashSet()) { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
			if (day == today && day !in dates) day = day.minusDays(1)
			while (day in dates) {
				streak++
				day = day.minusDays(1)
			}
			if (day >= first) break
			until = from
		}
		return StatsSnapshot(daily[todayBucket], daily.sum(), streak, daily, todayBucket)
	}
}
