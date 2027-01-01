package org.koitharu.kotatsu.list.ui.config

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.require
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteCategoryNavigationMode
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouriteDisplayPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteNavigationPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter
import javax.inject.Inject

@HiltViewModel
class ListConfigViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val settings: AppSettings,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val favouriteDisplayPreferences: FavouriteDisplayPreferences,
	private val navigation: FavouriteNavigationPreferences,
) : BaseViewModel() {

	val section = savedStateHandle.require<ListConfigSection>(AppRouter.KEY_LIST_SECTION)
	val isFavouriteSection: Boolean
		get() = section is ListConfigSection.Favorites

	val isLocalFavouritesSection: Boolean
		get() = section == ListConfigSection.LocalFavourites || section == ListConfigSection.PrivateLocalFavourites

	internal val usesFavouriteCoverOptions: Boolean
		get() = isFavouriteSection || isLocalFavouritesSection

	internal val space = when (section) {
		is ListConfigSection.Favorites -> section.space
		ListConfigSection.LocalFavourites -> FavouriteSpace.NORMAL
		ListConfigSection.PrivateLocalFavourites -> FavouriteSpace.PRIVATE
		else -> null
	}
	internal val shelfFilter = space?.let(contentTypeStore::shelfFilter)
	internal val selectedType = space?.let(contentTypeStore::selectedType)

	internal fun setShelfFilter(value: FavouriteShelfFilter) {
		space?.let { contentTypeStore.setShelfFilter(it, value) }
	}

	internal val favouriteType: FavouriteContentType
		get() = shelfFilter?.value?.fixedType ?: (section as? ListConfigSection.Favorites)?.searchType
			?: selectedType?.value ?: FavouriteContentType.MANGA

	private fun favouriteOptions() = favouriteDisplayPreferences.current(favouriteType, space ?: FavouriteSpace.NORMAL)

	var listMode: ListMode
		get() = when (section) {
			is ListConfigSection.Favorites -> favouriteOptions().listMode
			ListConfigSection.LocalFavourites, ListConfigSection.PrivateLocalFavourites -> favouriteOptions().localListMode
			ListConfigSection.History -> settings.historyListMode
			ListConfigSection.Suggestions -> settings.suggestionsListMode
			ListConfigSection.General,
			ListConfigSection.Updated -> settings.listMode
		}
		set(value) {
			when (section) {
				is ListConfigSection.Favorites -> favouriteDisplayPreferences.setListMode(favouriteType, value, section.space)
				ListConfigSection.LocalFavourites, ListConfigSection.PrivateLocalFavourites ->
					favouriteDisplayPreferences.setLocalListMode(favouriteType, value, requireNotNull(space))
				ListConfigSection.History -> settings.historyListMode = value
				ListConfigSection.Suggestions -> settings.suggestionsListMode = value
				ListConfigSection.Updated,
				ListConfigSection.General -> settings.listMode = value
			}
		}

	var gridColumns: Int?
		get() = if (isLocalFavouritesSection) favouriteOptions().localGridColumns else favouriteOptions().gridColumns
		set(value) {
			if (isLocalFavouritesSection) {
				favouriteDisplayPreferences.setLocalGridColumns(favouriteType, value, requireNotNull(space))
			} else {
				favouriteDisplayPreferences.setGridColumns(favouriteType, requireNotNull(value), requireNotNull(space))
			}
		}

	var gridSize: Int
		get() = when {
			isLocalFavouritesSection -> favouriteOptions().localGridSize
			isFavouriteSection -> favouriteOptions().gridSize
			else -> settings.gridSize
		}
		set(value) {
			when {
				isLocalFavouritesSection -> favouriteDisplayPreferences.setLocalGridSize(favouriteType, value, requireNotNull(space))
				isFavouriteSection -> favouriteDisplayPreferences.setGridSize(favouriteType, value, requireNotNull(space))
				else -> settings.gridSize = value
			}
		}

	var isTitleOverCover: Boolean
		get() = if (usesFavouriteCoverOptions) favouriteOptions().titleOverCover else settings.isTitleOverCover
		set(value) {
			if (usesFavouriteCoverOptions) {
				favouriteDisplayPreferences.setTitleOverCover(favouriteType, value, requireNotNull(space))
			} else {
				settings.isTitleOverCover = value
			}
		}

	var isGridSpacingIncreased: Boolean
		get() = if (usesFavouriteCoverOptions) favouriteOptions().gridSpacingIncreased else settings.isGridSpacingIncreased
		set(value) {
			if (usesFavouriteCoverOptions) {
				favouriteDisplayPreferences.setGridSpacingIncreased(favouriteType, value, requireNotNull(space))
			} else {
				settings.isGridSpacingIncreased = value
			}
		}

	var showDownloaded: Boolean
		get() = favouriteOptions().showDownloaded
		set(value) = favouriteDisplayPreferences.setShowDownloaded(favouriteType, value, requireNotNull(space))

	var showUnread: Boolean
		get() = favouriteOptions().showUnread
		set(value) = favouriteDisplayPreferences.setShowUnread(favouriteType, value, requireNotNull(space))

	var showLocalSource: Boolean
		get() = favouriteOptions().showLocalSource
		set(value) = favouriteDisplayPreferences.setShowLocalSource(favouriteType, value, requireNotNull(space))

	var showLanguage: Boolean
		get() = favouriteOptions().showLanguage
		set(value) = favouriteDisplayPreferences.setShowLanguage(favouriteType, value, requireNotNull(space))

	var showContinueReading: Boolean
		get() = favouriteOptions().showContinueReading
		set(value) = favouriteDisplayPreferences.setShowContinueReading(favouriteType, value, requireNotNull(space))

	var showCategoryTabs: Boolean
		get() = favouriteOptions().showCategoryTabs
		set(value) = favouriteDisplayPreferences.setShowCategoryTabs(favouriteType, value, requireNotNull(space))

	var showCategoryCounts: Boolean
		get() = favouriteOptions().showCategoryCounts
		set(value) = favouriteDisplayPreferences.setShowCategoryCounts(favouriteType, value, requireNotNull(space))

	val categoryNavigationMode = space?.let(navigation::mode)

	fun setCategoryNavigationMode(value: FavouriteCategoryNavigationMode) {
		navigation.setMode(requireNotNull(space), value)
	}

	val isGroupingSupported: Boolean
		get() = section == ListConfigSection.History || section == ListConfigSection.Updated

	val isGroupingAvailable: Boolean
		get() = when (section) {
			ListConfigSection.History -> settings.historySortOrder.isGroupingSupported()
			ListConfigSection.Updated -> true
			else -> false
		}

	var isGroupingEnabled: Boolean
		get() = when (section) {
			ListConfigSection.History -> settings.isHistoryGroupingEnabled
			ListConfigSection.Updated -> settings.isUpdatedGroupingEnabled
			else -> false
		}
		set(value) = when (section) {
			ListConfigSection.History -> settings.isHistoryGroupingEnabled = value
			ListConfigSection.Updated -> settings.isUpdatedGroupingEnabled = value
			else -> Unit
		}
}
