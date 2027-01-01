package org.koitharu.kotatsu.favourites.ui.list

import androidx.annotation.StringRes
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter
import org.koitharu.kotatsu.list.ui.model.EmptyState

internal enum class FavouriteEmptyReason(
	@StringRes private val title: Int,
	@StringRes private val message: Int,
	@get:StringRes override val actionStringRes: Int = 0,
) : EmptyState.Reason {
	SHELF(R.string.text_empty_holder_primary, R.string.favourites_category_empty),
	SEARCH(R.string.nothing_found, R.string.smart_local_search_empty),
	FILTERED(R.string.nothing_found, R.string.favorites_no_filter_matches, R.string.reset_filter),
	DOWNLOADS(R.string.text_empty_holder_primary, R.string.favourites_downloaded_empty_message, R.string.favourites_rescan_downloads),
	SIMILAR_TITLES(R.string.library_scan_none_title, R.string.library_scan_none_message, R.string.library_scan_back_to_favourites);

	fun row(@StringRes detail: Int = message) = EmptyState(R.drawable.ic_empty_favourites, title, detail, this)
}

internal fun EmptyState.forShelf(filter: FavouriteShelfFilter): EmptyState =
	if (reason == FavouriteEmptyReason.SHELF && filter != FavouriteShelfFilter.BOTH) {
		copy(textSecondary = filter.emptyShelfMessage())
	} else this

@StringRes
internal fun FavouriteShelfFilter.emptyShelfMessage(): Int = when (this) {
	FavouriteShelfFilter.MANGA -> R.string.favourites_shelf_empty_manga
	FavouriteShelfFilter.NOVEL -> R.string.favourites_shelf_empty_novel
	FavouriteShelfFilter.BOTH -> R.string.favourites_category_empty
}
