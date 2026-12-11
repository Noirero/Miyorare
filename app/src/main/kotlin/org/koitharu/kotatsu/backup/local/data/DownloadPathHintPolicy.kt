package org.koitharu.kotatsu.backup.local.data

import org.koitharu.kotatsu.backup.local.domain.BackupSection
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

/**
 * Which favourite spaces may carry download path hints, on write and on
 * restore. Normal hints follow the Favourites section; private hints follow
 * the private-favourites payload. A hint for a manga that is not part of the
 * exported favourites is never written.
 */
internal object DownloadPathHintPolicy {

	fun spacesToWrite(sections: Set<BackupSection>, privateFavouritesIncluded: Boolean): Set<FavouriteSpace> =
		spaces(BackupSection.FAVOURITES in sections, privateFavouritesIncluded)

	fun spacesToRestore(sections: Set<BackupSection>, privateFavouritesRestored: Boolean): Set<FavouriteSpace> =
		spaces(BackupSection.FAVOURITES in sections, privateFavouritesRestored)

	fun isHintAllowed(
		space: FavouriteSpace,
		allowedSpaces: Set<FavouriteSpace>,
		mangaId: Long,
		exportedMangaIdsBySpace: Map<FavouriteSpace, Set<Long>>,
	): Boolean = space in allowedSpaces && mangaId in exportedMangaIdsBySpace[space].orEmpty()

	private fun spaces(normalIncluded: Boolean, privateIncluded: Boolean): Set<FavouriteSpace> = buildSet {
		if (normalIncluded) add(FavouriteSpace.NORMAL)
		if (privateIncluded) add(FavouriteSpace.PRIVATE)
	}
}
