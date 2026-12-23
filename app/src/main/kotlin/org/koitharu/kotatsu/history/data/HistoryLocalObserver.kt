package org.koitharu.kotatsu.history.data

import dagger.Reusable
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.history.domain.model.MangaWithHistory
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.DownloadedContentClassifier
import javax.inject.Inject

@Reusable
class HistoryLocalObserver @Inject constructor(
	private val downloads: DownloadedContentClassifier,
	private val db: MangaDatabase,
) {
	fun downloadedPredicate(space: FavouriteSpace, filters: Set<ListFilterOption>): String? = when {
		ListFilterOption.Downloaded in filters -> downloads.getDownloadedCondition(space, "history.manga_id")
		ListFilterOption.NOT_DOWNLOADED in filters -> "NOT(${downloads.getDownloadedCondition(space, "history.manga_id")})"
		else -> null
	}

	fun observeAll(
		order: ListSortOrder,
		filterOptions: Set<ListFilterOption>,
		limit: Int,
		minUpdatedAt: Long = 0L,
		contentPredicate: String? = null,
		maxUpdatedAtExclusive: Long? = null,
	) = db.getHistoryDao().observeAll(order, filterOptions, limit, minUpdatedAt, contentPredicate, maxUpdatedAtExclusive)
		.map { rows ->
			// Keep the history identity. The global index may point to the other space's copy.
			rows.map { MangaWithHistory(it.manga.toManga(it.tags.toMangaTags(), null), it.history.toMangaHistory()) }
		}
}
