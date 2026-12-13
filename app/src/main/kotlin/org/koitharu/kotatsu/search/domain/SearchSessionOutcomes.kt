package org.koitharu.kotatsu.search.domain

/**
 * Terminal outcomes belong to a single query/kind ViewModel, not to the global TTL cache.
 * The two scope keys cannot collide, and a missing/invalid outcome is never a completion.
 * The caller serializes record/clear with its execution-owner publication guard.
 */
internal class SearchSessionOutcomes<T : Any, V : Any>(
	private val sameValidity: (T, T) -> Boolean,
) {
	private data class Entry<T, V>(val validity: T, val value: V)
	private val entries = HashMap<Pair<Boolean, String>, Entry<T, V>>()

	@Synchronized
	fun record(novelScope: Boolean, source: String, validity: T, value: V) {
		entries[novelScope to source] = Entry(validity, value)
	}

	@Synchronized
	fun retained(novelScope: Boolean, source: String, validity: T): V? {
		val key = novelScope to source
		val entry = entries[key] ?: return null
		if (!sameValidity(entry.validity, validity)) {
			entries.remove(key)
			return null
		}
		return entry.value
	}

	@Synchronized
	fun hasScope(novelScope: Boolean): Boolean = entries.keys.any { it.first == novelScope }

	@Synchronized
	fun clearScope(novelScope: Boolean) {
		entries.keys.removeAll { it.first == novelScope }
	}

	@Synchronized
	fun clearInvalid(predicate: (T) -> Boolean) {
		entries.entries.removeAll { predicate(it.value.validity) }
	}
}
