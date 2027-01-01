package org.koitharu.kotatsu.favourites.domain

import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup

/** A placement overrides implicit membership. Unplaced groups need a matching title on this page. */
internal fun List<LibraryGroup>.groupsInScope(
	space: FavouriteSpace,
	categoryIds: Collection<Long>,
	hideNsfw: Boolean,
): List<LibraryGroup> {
	val categories = categoryIds.toHashSet()
	return filter { group ->
		group.space == space && (!hideNsfw || !group.containsNsfw) &&
			(group.categoryIds.isEmpty() || group.categoryIds.any(categories::contains))
	}
}

/** Ungrouped means no group in this space, even if a group is hidden or placed elsewhere. */
internal fun List<LibraryGroup>.groupedIds(space: FavouriteSpace): Set<Long> = buildSet {
	for (group in this@groupedIds) {
		if (group.space == space) group.members.mapTo(this) { it.mangaId }
	}
}

/** Count distinct cards before pagination. Pins order matches; they never add a match. */
internal fun List<LibraryGroup>.matchingGroupCards(
	matchingIds: Sequence<Long>,
	includePlacements: Boolean,
	query: String,
	pins: List<Long>,
	fromBottom: Boolean = false,
	limit: Int = Int.MAX_VALUE,
): List<LibraryGroup> {
	val byMember = HashMap<Long, LibraryGroup>()
	for (group in this) for (member in group.members) byMember[member.mangaId] = group
	val matches = LinkedHashMap<Long, LibraryGroup>()
	for (id in matchingIds) {
		if (fromBottom && !includePlacements && matches.size == limit) break
		val group = byMember[id] ?: continue
		matches[group.id] = group
	}
	// Placement-only cards follow member matches, so a bottom read must visit them first.
	val cards = if (fromBottom && includePlacements) LinkedHashMap<Long, LibraryGroup>() else matches
	if (includePlacements) {
		for (group in if (fromBottom) asReversed() else this) {
			if (fromBottom && cards.size == limit) break
			if (group.id !in matches && group.categoryIds.isNotEmpty() && group.title.contains(query, ignoreCase = true)) {
				cards[group.id] = group
			}
		}
		if (fromBottom) {
			for ((id, group) in matches) {
				if (cards.size == limit) break
				cards[id] = group
			}
		}
	}
	return buildList {
		for (id in pins) {
			if (size == limit) break
			cards.remove(id)?.let(::add)
		}
		val page = cards.values.take(limit - size)
		addAll(if (fromBottom) page.asReversed() else page)
	}
}
