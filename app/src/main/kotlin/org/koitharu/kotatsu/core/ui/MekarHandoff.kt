package org.koitharu.kotatsu.core.ui

/** Owned by one launcher window. Only its first destination can supply a readiness check. */
internal class MekarHandoff {
	private var pageReady: (() -> Boolean)? = { false }
	private var bound = false
	private var deadline = 0L

	val waiting get() = pageReady != null

	fun start(now: Long): Long {
		if (deadline == 0L) deadline = now + 3_000L
		return (deadline - now).coerceAtLeast(0L)
	}

	fun bind(check: () -> Boolean) {
		if (bound || !waiting) return
		bound = true
		pageReady = check
	}

	fun cancelWait() {
		pageReady = null
	}

	// Called only at pre-draw, after retiring the flower surface.
	fun canReveal(now: Long, wallpaperReady: Boolean): Boolean {
		if (waiting && deadline != 0L && now >= deadline) return true
		if (!wallpaperReady) return false
		val check = pageReady ?: return true
		return try {
			check()
		} catch (_: RuntimeException) {
			// A disappearing page must not strand the opaque launch window.
			true
		}
	}

	companion object {
		fun forLaunch(firstActivity: Boolean, directLauncher: Boolean, startsInFavourites: Boolean): MekarHandoff? =
			if (firstActivity && directLauncher && startsInFavourites) MekarHandoff() else null
	}
}
