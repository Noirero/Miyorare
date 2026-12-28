package org.koitharu.kotatsu.favourites.groups.ui

import org.koitharu.kotatsu.favourites.data.FavouriteSpace

internal const val MEMBER_BATCH = 320

internal fun memberPageEnd(loaded: Int, total: Int): Int =
	(loaded.toLong() + MEMBER_BATCH).coerceAtMost(total.toLong()).toInt()

/** Build the entire slice before publishing it. A failed read leaves the cursor unchanged. */
internal suspend fun <T, R> loadMemberPage(items: List<T>, start: Int, load: suspend (T) -> R): List<R> =
	items.subList(start, memberPageEnd(start, items.size)).map { load(it) }

internal data class ScrollAnchor(val index: Int, val offset: Int)
internal data class ScrollScope(val space: FavouriteSpace, val id: Long, val shelf: String? = null)

/** Session-only. Never serialize Private positions, requests or member data. */
internal class GroupScrollMemory {
	private val anchors = LinkedHashMap<ScrollScope, ScrollAnchor>()

	@Synchronized fun read(scope: ScrollScope) = anchors[scope]

	@Synchronized fun save(scope: ScrollScope, anchor: ScrollAnchor) {
		anchors.remove(scope)
		if (anchor.index > 0 || anchor.offset != 0) anchors[scope] = anchor
		if (anchors.size > 100) anchors.remove(anchors.keys.first())
	}

	companion object {
		val session = GroupScrollMemory()
	}
}
