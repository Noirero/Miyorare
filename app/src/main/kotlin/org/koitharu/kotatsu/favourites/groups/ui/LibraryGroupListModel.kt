package org.koitharu.kotatsu.favourites.groups.ui

import org.koitharu.kotatsu.core.model.MangaSource as resolveMangaSource
import org.koitharu.kotatsu.core.ui.MiyorareFavouritesVisualSpec
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.parsers.model.MangaSource

interface LibraryGroupUiModel : ListModel {
	val group: LibraryGroup
	val isPinned: Boolean

	val id: Long
		get() = group.id

	val title: String
		get() = group.title

	val memberCount: Int
		get() = group.members.size

	val coverUrl: String?
		get() = group.coverUrl ?: group.members.firstOrNull()?.displayCoverUrl

	val fallbackCoverSource: MangaSource
		get() = resolveMangaSource(group.members.first().source)
}

data class LibraryGroupListModel(
	override val group: LibraryGroup,
	override val isPinned: Boolean = false,
) : LibraryGroupUiModel {

	override fun areItemsTheSame(other: ListModel): Boolean =
		other is LibraryGroupListModel && other.group.id == group.id
}

data class LibraryGroupGridModel(
	override val group: LibraryGroup,
	override val isPinned: Boolean = false,
	val gridSize: Int = 100,
	val increasedSpacing: Boolean = false,
	val titleOverCover: Boolean = true,
	val coverOnly: Boolean = false,
) : LibraryGroupUiModel {

	internal val coverRatio: Float
		get() = MiyorareFavouritesVisualSpec.MANGA_CARD_ASPECT_RATIO / (gridSize / 100f)

	internal val marginDp: Float
		get() = if (increasedSpacing) MiyorareFavouritesVisualSpec.GRID_ITEM_MARGIN_INCREASED_DP
		else MiyorareFavouritesVisualSpec.GRID_ITEM_MARGIN_DP

	override fun areItemsTheSame(other: ListModel): Boolean =
		other is LibraryGroupGridModel && other.group.id == group.id
}
