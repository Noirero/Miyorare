package org.koitharu.kotatsu.reader.ui

internal class PageDwell {
	private var accumulated = 0L
	private var activeSince: Long? = null

	fun reset(now: Long? = null) {
		accumulated = 0
		activeSince = now
	}

	fun pause(now: Long) {
		val start = activeSince ?: return
		accumulated += now - start
		activeSince = null
	}

	fun elapsed(now: Long): Long {
		val start = activeSince ?: now.also { activeSince = it }
		return accumulated + (now - start)
	}
}
