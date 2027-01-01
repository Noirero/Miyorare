package org.koitharu.kotatsu.favourites.ui.container

import org.koitharu.kotatsu.list.domain.ListFilterOption.Group

internal data class BadgeGroup(
	val id: Long,
	val title: String,
	val members: List<Long>,
	val categories: Set<Long>,
)

/** Count the unpaged cards. A matching group can contribute at most one card, even if
 * several members match or an explicit placement also exists in this category. */
internal fun Set<Long>.visibleCardCount(
	categoryId: Long?,
	matching: Set<Long>?,
	groups: List<BadgeGroup>,
	query: String,
	allowExplicit: Boolean,
	mode: Group? = null,
	groupedIds: Set<Long> = emptySet(),
): Int {
	if (mode == Group.UNGROUPED) return count { it !in groupedIds && (matching == null || it in matching) }
	if (groups.isEmpty() && mode == Group.ONLY) return 0
	if (groups.isEmpty()) return if (matching == null) size else count { it in matching }
	val byMember = HashMap<Long, Long>()
	val emitted = HashSet<Long>()
	for (group in groups) {
		if (categoryId != null && group.categories.isNotEmpty() && categoryId !in group.categories) continue
		for (id in group.members) byMember[id] = group.id
		if (!group.title.contains(query, ignoreCase = true)) continue
		// Only also includes placements on All; virtual shelves always require a matching member.
		val placed = allowExplicit && group.categories.isNotEmpty() && (categoryId != null || mode == Group.ONLY)
		val matched = query.isNotBlank() && group.members.any { it in this }
		if (placed || matched) emitted.add(group.id)
	}
	var titles = 0
	for (id in this) {
		if (matching != null && id !in matching) continue
		val group = byMember[id]
		if (group != null) emitted.add(group) else if (mode != Group.ONLY) titles++
	}
	return titles + emitted.size
}
