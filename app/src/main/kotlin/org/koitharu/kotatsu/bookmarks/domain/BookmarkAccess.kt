package org.koitharu.kotatsu.bookmarks.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession

/** Capture once when the screen opens. A later unlock cannot authorize its pending writes. */
class BookmarkAccess private constructor(
	val space: FavouriteSpace,
	private val token: PrivateFavouritesSession.Access?,
) {
	val id get() = space.dbValue
	fun valid() = space == FavouriteSpace.NORMAL || token?.isValid() == true
	internal fun validForRating() = space == FavouriteSpace.NORMAL || token?.isValidForRating() == true

	fun checkActive() {
		if (!valid()) throw CancellationException("Bookmark access expired")
	}

	internal fun checkRatingActive() {
		if (!validForRating()) throw CancellationException("Rating access expired")
	}

	internal fun <T> observe(source: Flow<T>, empty: T): Flow<T> {
		val access = token ?: return source
		return channelFlow {
			val reader = launch {
				if (access.isValid()) source.collect { if (access.isValid()) send(it) }
			}
			access.awaitRevocation()
			reader.cancel()
			reader.join()
			send(empty)
		}
	}

	internal fun <T> observeRatings(source: Flow<T>, empty: T): Flow<T> {
		val access = token ?: return source
		return channelFlow {
			val reader = launch {
				if (access.isValidForRating()) source.collect { if (access.isValidForRating()) send(it) }
			}
			access.awaitRatingRevocation()
			reader.cancel()
			reader.join()
			send(empty)
		}
	}

	companion object {
		val normal = BookmarkAccess(FavouriteSpace.NORMAL, null)

		fun open(space: FavouriteSpace, session: PrivateFavouritesSession) = when (space) {
			FavouriteSpace.NORMAL -> normal
			FavouriteSpace.PRIVATE -> BookmarkAccess(space, session.Access())
		}
	}
}
