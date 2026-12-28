package org.koitharu.kotatsu.favourites.ui.container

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
): Int {
	if (groups.isEmpty()) return if (matching == null) size else count { it in matching }
	val byMember = HashMap<Long, Long>()
	val emitted = HashSet<Long>()
	for (group in groups) {
		if (categoryId != null && group.categories.isNotEmpty() && categoryId !in group.categories) continue
		for (id in group.members) byMember[id] = group.id
		if (!group.title.contains(query, ignoreCase = true)) continue
		val placed = allowExplicit && categoryId != null && categoryId in group.categories
		val matched = query.isNotBlank() && group.members.any { it in this }
		if (placed || matched) emitted.add(group.id)
	}
	var titles = 0
	for (id in this) {
		if (matching != null && id !in matching) continue
		val group = byMember[id]
		if (group == null) titles++ else emitted.add(group)
	}
	return titles + emitted.size
}
