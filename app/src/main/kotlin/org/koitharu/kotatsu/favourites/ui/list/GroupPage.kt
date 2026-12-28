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

// The first three source reads reach 320, then continue in bounded increments.
internal fun nextGroupWindow(window: Int, limit: Int, pageSize: Int): Int {
	val step = if (window < limit.toLong() + 4L * pageSize) 2L * pageSize else 5L * pageSize
	return (window + step).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

internal fun nearPageEnd(first: Int, last: Int, size: Int): Boolean =
	first >= 0 && last >= first && size > 0 && size - 1 - last <= 2L * (last - first + 1)
