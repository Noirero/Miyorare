package org.koitharu.kotatsu.favourites.ui.list

/** Main-thread viewport batches only. A later batch may retry a failed cover once. */
internal class CoverPrefetchHistory(private val capacity: Int, private val now: () -> Long) {
	private val active = mutableSetOf<String>()
	private val retryAt = LinkedHashMap<String, Long>()

	suspend fun attempt(key: String, load: suspend () -> Boolean) {
		val previous = retryAt[key]
		if (previous != null && now() < previous) return
		if (!active.add(key)) return
		try {
			val success = load()
			retryAt[key] = if (success || previous != null) Long.MAX_VALUE else now() + 30_000L
			if (retryAt.size > capacity) retryAt.remove(retryAt.keys.first())
		} finally {
			active.remove(key)
		}
	}
}
