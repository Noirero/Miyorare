package org.koitharu.kotatsu.favourites.ui.list

import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup

internal fun List<LibraryGroup>.groupsByMember(): Map<Long, LibraryGroup> = buildMap {
	for (group in this@groupsByMember) for (member in group.members) put(member.mangaId, group)
}

/** Only the first matching member occupies a slot. Keep the query order and the original group. */
internal fun <T> List<T>.takeGroupPage(limit: Int, byMember: Map<Long, LibraryGroup>, id: (T) -> Long): List<T> {
	if (byMember.isEmpty()) return take(limit)
	val seen = HashSet<Long>()
	return asSequence().filter { item ->
		val group = byMember[id(item)]
		group == null || seen.add(group.id)
	}.take(limit).toList()
}

// Stop automatic reads after four extra source pages. A very large group may be the entire
// library, so the next batch beyond this point requires an explicit request.
internal fun nextGroupWindow(window: Int, limit: Int, pageSize: Int): Int =
	minOf(window + 2L * pageSize, limit + 4L * pageSize, Int.MAX_VALUE.toLong()).toInt()
		.coerceAtLeast(window)
