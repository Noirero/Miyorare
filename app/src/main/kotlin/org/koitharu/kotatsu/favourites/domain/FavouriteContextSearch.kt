package org.koitharu.kotatsu.favourites.domain

import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import java.util.UUID

/** Only a one-use handle crosses the Activity boundary. No title in an Intent or saved state. */
internal class FavouriteContextSearch {
	private val pending = mutableMapOf<String, Pair<FavouriteSpace, String>>()

	@Synchronized
	fun offer(space: FavouriteSpace, query: String): String =
		UUID.randomUUID().toString().also { pending[it] = space to query }

	@Synchronized
	fun take(space: FavouriteSpace, handle: String): String? =
		pending.remove(handle)?.takeIf { it.first == space }?.second

	companion object {
		const val EXTRA = "favourite_context_search_id"
		val requests = FavouriteContextSearch()
	}
}
