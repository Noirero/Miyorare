package org.koitharu.kotatsu.list.ui.model

import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation

/** A projection is not authority after a Normal/Private visibility transition. */
internal data class DiscoveryVisibilityList(
	val revision: PrivateFavouritesIsolation.SearchRevision,
	private val rows: List<ListModel>,
) : List<ListModel> by rows {
	val isCurrent: Boolean
		get() = revision.mutations == 0 && PrivateFavouritesIsolation.searchRevision.value == revision
}
