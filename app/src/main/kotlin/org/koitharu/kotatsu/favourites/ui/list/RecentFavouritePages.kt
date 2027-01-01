package org.koitharu.kotatsu.favourites.ui.list

import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteDisplayPreferences
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel

/** Owned by one pager view. Keep only the last few published rows, never fragments or bitmaps. */
internal class RecentFavouritePages {
	data class Key(
		val space: FavouriteSpace,
		val category: Long,
		val set: Long,
		val type: FavouriteContentType,
		val options: FavouriteDisplayPreferences.Options,
		val filters: Set<ListFilterOption>,
		val visibility: PrivateFavouritesIsolation.SearchRevision = PrivateFavouritesIsolation.searchRevision.value,
		val edits: PrivateFavouritesIsolation.SearchRevision = PrivateFavouritesIsolation.normalEdits.value,
	) {
		fun isCurrent() = space == FavouriteSpace.NORMAL && category >= 0 &&
			visibility.mutations == 0 && visibility == PrivateFavouritesIsolation.searchRevision.value &&
			edits.mutations == 0 && edits == PrivateFavouritesIsolation.normalEdits.value
	}

	private val pages = LinkedHashMap<Key, List<ListModel>>(4, 0.75f, true)

	fun save(key: Key, rows: List<ListModel>) {
		if (!key.isCurrent()) return
		pages.remove(key)
		val preview = rows.take(128)
		if (preview.none { it is MangaListModel }) return
		pages[key] = preview
		if (pages.size > 4) pages.remove(pages.keys.first())
	}

	fun read(key: Key): List<ListModel>? = if (key.isCurrent()) pages[key] else null

	fun clear() = pages.clear()
}
