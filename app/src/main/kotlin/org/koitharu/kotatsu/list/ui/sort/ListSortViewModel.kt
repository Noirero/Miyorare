package org.koitharu.kotatsu.list.ui.sort

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.require
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.DOWNLOADED_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.FavouriteNavigationPreferences
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.domain.LOCAL_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.PRIVATE_COMPLETED_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.PRIVATE_IN_PROGRESS_CATEGORY_ID
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListFragment.Companion.NO_ID
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.ui.config.ListConfigSection
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

@HiltViewModel
class ListSortViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val settings: AppSettings,
	private val favouritesRepository: FavouritesRepository,
	private val navigation: FavouriteNavigationPreferences,
) : BaseViewModel() {

	private val section = when (val target = savedStateHandle.require<ListConfigSection>(AppRouter.KEY_LIST_SECTION)) {
		ListConfigSection.LocalFavourites -> ListConfigSection.Favorites(LOCAL_FAVOURITES_CATEGORY_ID, FavouriteSpace.NORMAL)
		ListConfigSection.PrivateLocalFavourites -> ListConfigSection.Favorites(LOCAL_FAVOURITES_CATEGORY_ID, FavouriteSpace.PRIVATE)
		else -> target
	}

	private val favourite = section as? ListConfigSection.Favorites
	private val virtualSort = when (favourite?.categoryId) {
		DOWNLOADED_FAVOURITES_CATEGORY_ID, LOCAL_FAVOURITES_CATEGORY_ID -> VirtualSort.DOWNLOADED
		NO_ID, PRIVATE_IN_PROGRESS_CATEGORY_ID, PRIVATE_COMPLETED_CATEGORY_ID -> VirtualSort.ALL
		else -> null
	}

	val virtualSortTitle = when (virtualSort) {
		VirtualSort.DOWNLOADED -> if (favourite?.space == FavouriteSpace.PRIVATE) {
			R.string.favourites_downloaded_sort_private
		} else R.string.favourites_downloaded_sort_normal
		VirtualSort.ALL -> if (favourite?.space == FavouriteSpace.PRIVATE) {
			R.string.favourites_all_sort_private
		} else R.string.favourites_all_sort_normal
		null -> null
	}

	val types = if (favourite != null) ListSortOrder.FAVORITES else ListSortOrder.HISTORY

	val sortOrder = MutableStateFlow(
		when {
			favourite == null -> settings.historySortOrder
			virtualSort == VirtualSort.DOWNLOADED -> navigation.downloadedOrder(favourite.space).value
			else -> navigation.allOrder(favourite.space)
		},
	)

	init {
		// Real categories keep their sort in the database. Virtual shelves use preferences and
		// must never be mistaken for database category ids (Private progress shelves included).
		val categoryId = favourite?.categoryId
		if (categoryId != null && virtualSort == null) {
			launchJob(Dispatchers.Default) {
				runCatchingCancellable {
					favouritesRepository.getCategory(categoryId).order
				}.onSuccess { sortOrder.value = it }
			}
		}
	}

	/** Mihon's rule: tapping the active column flips the direction, tapping another one keeps it. */
	fun onTypeClick(type: ListSortOrder.Type) {
		val current = sortOrder.value
		val isAscending = if (current.type == type) !current.isAscending else current.isAscending
		val value = type.toSortOrder(isAscending)
		sortOrder.value = value
		when {
			favourite == null -> settings.historySortOrder = value
			virtualSort == VirtualSort.ALL -> navigation.setAllOrder(favourite.space, value)
			virtualSort == VirtualSort.DOWNLOADED -> navigation.setDownloadedOrder(favourite.space, value)
			else -> launchJob(Dispatchers.Default) {
				favouritesRepository.setCategoryOrder(favourite.categoryId, value)
			}
		}
	}

	private enum class VirtualSort { ALL, DOWNLOADED }
}
