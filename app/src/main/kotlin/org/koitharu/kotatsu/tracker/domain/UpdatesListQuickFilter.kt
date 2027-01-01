package org.koitharu.kotatsu.tracker.domain

import org.koitharu.kotatsu.core.prefs.AppSettings
import androidx.lifecycle.SavedStateHandle
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.MangaListQuickFilter
import javax.inject.Inject

class UpdatesListQuickFilter @Inject constructor(
	private val favouritesRepository: FavouritesRepository,
	settings: AppSettings,
	savedState: SavedStateHandle,
) : MangaListQuickFilter(settings) {
	private val space = FavouriteSpace.fromArgument(savedState[EXTRA_FAVOURITE_SPACE] ?: 0)

	override suspend fun getAvailableFilterOptions(): List<ListFilterOption> =
		favouritesRepository.getMostUpdatedCategories(
			limit = 4,
			space = space,
		).map {
			ListFilterOption.Favorite(it)
		}
}
