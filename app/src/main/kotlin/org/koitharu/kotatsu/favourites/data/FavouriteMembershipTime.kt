package org.koitharu.kotatsu.favourites.data

/** Local membership edits must stay distinguishable while an in-memory Undo is available. */
internal object FavouriteMembershipTime {
	private var last = 0L

	@Synchronized
	fun next(now: Long = System.currentTimeMillis()): Long {
		last = maxOf(now, last + 1)
		return last
	}
}
