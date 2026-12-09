package org.koitharu.kotatsu.explore.ui.model

import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel

data class RecommendationsItem(
	val manga: List<MangaCompactListModel>,
	val hiddenCount: Int = 0,
	val visibilityGeneration: Long = PrivateFavouritesIsolation.searchRevision.value.generation,
	val hideLibrary: Boolean = true,
	val nsfwDisabled: Boolean = false,
) : ListModel {

	internal val isCurrent: Boolean
		get() = PrivateFavouritesIsolation.searchRevision.value.let {
			it.mutations == 0 && it.generation == visibilityGeneration
		}

	override fun areItemsTheSame(other: ListModel): Boolean {
		return other is RecommendationsItem
	}
}
