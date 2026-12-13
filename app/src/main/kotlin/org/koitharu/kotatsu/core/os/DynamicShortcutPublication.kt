package org.koitharu.kotatsu.core.os

/** Serialize launcher writes only. An OFF → ON transition invalidates icons still being loaded. */
internal class DynamicShortcutPublication(private val enabled: () -> Boolean) {
	@Volatile
	var generation = 0L
		private set

	@Synchronized
	fun publish(startedAt: Long, write: () -> Unit) {
		if (startedAt == generation && enabled()) write()
	}

	@Synchronized
	fun clear(remove: () -> Unit) {
		generation++
		remove()
	}
}
