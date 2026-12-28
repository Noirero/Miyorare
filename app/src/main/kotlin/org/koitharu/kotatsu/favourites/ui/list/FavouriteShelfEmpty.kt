package org.koitharu.kotatsu.favourites.ui.list

import androidx.annotation.StringRes
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter

@StringRes
internal fun FavouriteShelfFilter.emptyShelfMessage(): Int = when (this) {
	FavouriteShelfFilter.MANGA -> R.string.favourites_shelf_empty_manga
	FavouriteShelfFilter.NOVEL -> R.string.favourites_shelf_empty_novel
	FavouriteShelfFilter.BOTH -> R.string.favourites_category_empty
}
