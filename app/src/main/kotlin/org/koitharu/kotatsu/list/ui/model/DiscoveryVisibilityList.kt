package org.koitharu.kotatsu.list.ui.model

import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation

/** A projection is not authority after a Normal/Private visibility transition. */
internal class DiscoveryVisibilityList(
	val revision: PrivateFavouritesIsolation.SearchRevision,
	private val rows: List<ListModel>,
	// Scoped to one source ViewModel. Changes on query/filter/sort replacement, never on append.
	internal val listingGeneration: Long? = null,
	val edit: PrivateFavouritesIsolation.SearchRevision = PrivateFavouritesIsolation.normalEdits.value,
	val hideLibrary: Boolean = false,
	private val membershipCurrent: () -> Boolean = { true },
	private val current: () -> Boolean = { true },
) : List<ListModel> by rows {
	val visibilityValid: Boolean
		get() = revision.mutations == 0 && PrivateFavouritesIsolation.searchRevision.value == revision && current()

	val isCurrent: Boolean
		get() = visibilityValid && edit.mutations == 0 && edit == PrivateFavouritesIsolation.normalEdits.value &&
			membershipCurrent()
}
