package org.koitharu.kotatsu.backup.local.data

import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

internal class PrivateNoteExportExpired : IllegalStateException("Private note export access expired")

internal fun BookmarkAccess.requirePrivateNoteExport() {
	if (space != FavouriteSpace.PRIVATE || !valid()) throw PrivateNoteExportExpired()
}
