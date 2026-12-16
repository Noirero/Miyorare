package org.koitharu.kotatsu.favourites.domain

import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation

/** Active Normal membership only; no Private-derived identifiers or metadata. */
internal data class NormalLibraryMembership(
	val revision: PrivateFavouritesIsolation.SearchRevision,
	val ids: Set<Long>,
	val edit: PrivateFavouritesIsolation.SearchRevision,
) {
	val isCurrent: Boolean
		get() = revision.mutations == 0 && PrivateFavouritesIsolation.searchRevision.value == revision
}
