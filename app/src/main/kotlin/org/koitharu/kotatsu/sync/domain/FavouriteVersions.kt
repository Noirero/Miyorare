package org.koitharu.kotatsu.sync.domain

import org.koitharu.kotatsu.favourites.data.FavouriteEntity

/** Compare full local rows, including absent keys, tombstones, pin and order changes. */
internal fun changedFavouriteKeys(
	before: Map<Pair<Long, Long>, FavouriteEntity>?,
	current: Map<Pair<Long, Long>, FavouriteEntity>,
): Set<Pair<Long, Long>> {
	if (before == null) return emptySet()
	return buildSet {
		for ((key, row) in current) if (before[key] != row) add(key)
		for (key in before.keys) if (key !in current) add(key)
	}
}
