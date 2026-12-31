package org.koitharu.kotatsu.tracker.domain.model

import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import java.time.Instant

data class MangaTracking(
	val manga: Manga,
	val lastChapterId: Long,
	val lastCheck: Instant?,
	val lastChapterDate: Instant?,
	val newChapters: Int,
	val selection: TrackSelection? = null,
) {

	fun isEmpty(): Boolean {
		return lastChapterId == 0L
	}
}

data class TrackSelection(val space: FavouriteSpace, val reason: Int, val manual: Boolean, val memberships: String)
