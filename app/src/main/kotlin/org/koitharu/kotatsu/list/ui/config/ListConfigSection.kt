package org.koitharu.kotatsu.list.ui.config

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType

sealed interface ListConfigSection : Parcelable {

	@Parcelize
	data object History : ListConfigSection

	@Parcelize
	data object General : ListConfigSection

	@Parcelize
	data class Favorites(
		val categoryId: Long,
		val space: FavouriteSpace = FavouriteSpace.NORMAL,
		val searchType: FavouriteContentType? = null,
	) : ListConfigSection

	@Parcelize
	data object LocalFavourites : ListConfigSection

	@Parcelize
	data object PrivateLocalFavourites : ListConfigSection

	@Parcelize
	data object Suggestions : ListConfigSection

	@Parcelize
	data object Updated : ListConfigSection
}
