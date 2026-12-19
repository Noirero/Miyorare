package org.koitharu.kotatsu.core.logs

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Restarting the process never renews consent. A clock rollback or reboot fails closed. */
internal data class RecordingWindow(val start: Long, val elapsed: Long) {
	fun reachedLimit(now: Long, uptime: Long): Boolean = now - start >= DAY || uptime - elapsed >= DAY

	fun remaining(now: Long, uptime: Long): Long {
		if (now < start || uptime < elapsed) return 0
		return (DAY - maxOf(now - start, uptime - elapsed)).coerceAtLeast(0)
	}

	fun encode() = "$start $elapsed"

	companion object {
		const val DAY = 86_400_000L
		fun parse(text: String): RecordingWindow? {
			val parts = text.trim().split(' ')
			if (parts.size != 2) return null
			val wall = parts[0].toLongOrNull()?.takeIf { it > 0 } ?: return null
			val monotonic = parts[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
			return RecordingWindow(wall, monotonic)
		}
	}
}

data class LogInfo(val finished: Long, val bytes: Long, val lines: Int) {
	fun filename(zone: ZoneId = ZoneId.systemDefault()): String {
		val time = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)
			.withZone(zone).format(Instant.ofEpochMilli(finished))
		return "miyorare-diagnostik-$time.txt"
	}
}

internal object RecordingReport {
	private val counts = Regex("""(?m)^segment_errors=(\d+) network_failures=(\d+) markers=(\d+)""")
	private val finished = Regex("""(?m)^finished_ms=(\d+)\b""")

	fun assemble(body: String, partial: Boolean): String = buildString {
		appendLine(if (partial) "capture_status=partial" else "capture_status=complete")
		val totals = LongArray(3)
		var hasSummary = false
		for (line in counts.findAll(body)) {
			hasSummary = true
			for (i in totals.indices) totals[i] += line.groupValues[i + 1].toLong()
		}
		if (hasSummary) {
			appendLine("errors=${totals[0]} network_failures=${totals[1]} markers=${totals[2]}")
		}
		append(body)
	}

	fun info(text: String, modified: Long) = LogInfo(
		finished.findAll(text).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: modified,
		text.toByteArray().size.toLong(),
		text.count { it == '\n' } + if (text.isNotEmpty() && !text.endsWith('\n')) 1 else 0,
	)
}
