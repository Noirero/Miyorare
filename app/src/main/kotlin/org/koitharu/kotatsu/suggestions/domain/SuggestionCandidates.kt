package org.koitharu.kotatsu.suggestions.domain

import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.parsers.model.Manga

internal data class SuggestionCandidate(val manga: Manga, val inNormalLibrary: Boolean, val relevance: Float)

internal data class SuggestionCandidates(
	val revision: PrivateFavouritesIsolation.SearchRevision,
	val edit: PrivateFavouritesIsolation.SearchRevision,
	val rows: List<SuggestionCandidate>,
) {
	val isCurrent: Boolean
		get() = revision.mutations == 0 && PrivateFavouritesIsolation.searchRevision.value == revision
}
