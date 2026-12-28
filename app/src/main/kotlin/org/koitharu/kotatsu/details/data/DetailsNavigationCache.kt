package org.koitharu.kotatsu.details.data

import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject
import javax.inject.Singleton

internal fun FavouriteSpace.canShowNavigation(privateUnlocked: Boolean) =
	this == FavouriteSpace.NORMAL || privateUnlocked

/**
 * Small process-local handoff cache for Details navigation.
 *
 * Remote chapter snapshots deliberately live in Room now. Keeping chapter-bearing remote Manga
 * objects here duplicated Room/ViewModel state and forced Favourites to materialize chapter lists
 * before the user tapped anything. Only Local content keeps a chapter-bearing snapshot because
 * opening a Local container otherwise requires parsing the filesystem on demand.
 *
 * Reading history is kept in a separate tiny LRU. Remote-list history churn therefore cannot evict
 * an expensive Local snapshot that was prefetched specifically to keep Local Details responsive.
 */
@Singleton
class DetailsNavigationCache @Inject constructor() {

	private data class LocalCopy(val space: FavouriteSpace, val id: Long, val url: String)

	// A process-wide prefetch must never outlive a Private unlock. Private opens use the loader.
	private fun key(item: Manga?, space: FavouriteSpace): LocalCopy? {
		if (space != FavouriteSpace.NORMAL || item == null || !item.isLocal || !item.url.startsWith("file:///")) return null
		return LocalCopy(space, item.id, item.url)
	}

	private val localSnapshots = object : LinkedHashMap<LocalCopy, Manga>(MAX_LOCAL_ENTRIES, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalCopy, Manga>?): Boolean =
			size > MAX_LOCAL_ENTRIES
	}

	private val histories = object : LinkedHashMap<Long, Pair<FavouriteSpace, MangaHistory>>(MAX_HISTORY_ENTRIES, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Pair<FavouriteSpace, MangaHistory>>?): Boolean =
			size > MAX_HISTORY_ENTRIES
	}

	@Synchronized
	internal fun getLocalManga(item: Manga?, space: FavouriteSpace): Manga? =
		key(item, space)?.let { localSnapshots[it] }

	internal suspend fun checkedSnapshot(
		item: Manga?,
		space: FavouriteSpace,
		canOpen: suspend (Manga, FavouriteSpace) -> Boolean,
	): Manga? = getLocalManga(item, space)?.takeIf { canOpen(it, space) }

	@Synchronized
	fun getHistory(mangaId: Long, space: FavouriteSpace = FavouriteSpace.NORMAL): MangaHistory? =
		histories[mangaId]?.takeIf { it.first == space }?.second

	@Synchronized
	fun updateHistory(mangaIds: Collection<Long>, space: FavouriteSpace = FavouriteSpace.NORMAL, history: (Long) -> MangaHistory?) {
		for (mangaId in mangaIds) {
			val value = history(mangaId)
			if (value == null) {
				histories.remove(mangaId)
			} else {
				histories[mangaId] = space to value
			}
		}
	}

	@Synchronized
	fun putLocalAll(manga: Collection<Manga>, space: FavouriteSpace) {
		for (item in manga) {
			if (item.chapters.isNullOrEmpty()) continue
			val copy = key(item, space) ?: continue
			localSnapshots[copy] = item
		}
	}

	@Synchronized
	fun clear() {
		localSnapshots.clear()
		histories.clear()
	}

	private companion object {
		const val MAX_LOCAL_ENTRIES = 24
		const val MAX_HISTORY_ENTRIES = 24
	}
}
