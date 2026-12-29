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
		const val REQUESTED = "favourite_context_search_requested"
		val requests = FavouriteContextSearch()
	}
}

/** One pending handle per Details instance. The Activity owns cleanup, even for a failed launch. */
internal class PendingFavouriteSearch(private val requests: FavouriteContextSearch = FavouriteContextSearch.requests) {
	private var pending: Pair<FavouriteSpace, String>? = null

	fun offer(space: FavouriteSpace, query: String): String {
		clear()
		return requests.offer(space, query).also { pending = space to it }
	}

	fun clear() {
		pending?.let { (space, handle) -> requests.take(space, handle) }
		pending = null
	}
}
