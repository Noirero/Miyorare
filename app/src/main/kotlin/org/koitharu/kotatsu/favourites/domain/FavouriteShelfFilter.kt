package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

/** Both keeps the existing two tabs. Local is a mixed filesystem list, so it also filters rows. */
internal enum class FavouriteShelfFilter(val fixedType: FavouriteContentType?) {
	BOTH(null),
	MANGA(FavouriteContentType.MANGA),
	NOVEL(FavouriteContentType.NOVEL);

	fun includes(isNovel: Boolean): Boolean = fixedType?.includes(isNovel) ?: true

	inline fun <T> filterLocal(items: List<T>, isNovel: (T) -> Boolean): List<T> =
		if (this == BOTH) items else items.filter { includes(isNovel(it)) }

	companion object {
		fun restore(name: String?) = entries.firstOrNull { it.name == name } ?: BOTH
	}
}

/** Resolve persistence against the owning space, even if another activity has focus. */
internal class FavouriteShelves(
	loadTab: (FavouriteSpace) -> FavouriteContentType,
	loadFilter: (FavouriteSpace) -> String?,
	private val saveFilter: (FavouriteSpace, String) -> Boolean,
) {
	private val shelves = FavouriteSpace.entries.associateWith { space ->
		FavouriteShelfState(loadTab(space), FavouriteShelfFilter.restore(loadFilter(space)))
	}

	operator fun get(space: FavouriteSpace) = shelves.getValue(space)

	fun setFilter(space: FavouriteSpace, value: FavouriteShelfFilter) {
		val state = this[space]
		if (state.filter.value != value && saveFilter(space, value.name)) state.applyFilter(value)
	}
}

/** One instance per library. Restricting the shelf never overwrites the last tab used in Both. */
internal class FavouriteShelfState(initialTab: FavouriteContentType, initialFilter: FavouriteShelfFilter) {
	private var tab = initialTab
	private val mutableType = MutableStateFlow(initialFilter.fixedType ?: tab)
	private val mutableFilter = MutableStateFlow(initialFilter)
	val type = mutableType.asStateFlow()
	val filter = mutableFilter.asStateFlow()

	fun selectTab(value: FavouriteContentType): Boolean {
		if (filter.value != FavouriteShelfFilter.BOTH || tab == value) return false
		tab = value
		mutableType.value = value
		return true
	}

	fun applyFilter(value: FavouriteShelfFilter) {
		mutableFilter.value = value
		mutableType.value = value.fixedType ?: tab
	}
}

/** Background pages must never use another library's search text for counts or restored state. */
internal class FavouriteShelfQueries {
	private val queries = FavouriteSpace.entries.associateWith { MutableStateFlow("") }
	fun forSpace(space: FavouriteSpace) = queries.getValue(space)
}
