package org.koitharu.kotatsu.core.prefs

import org.koitharu.kotatsu.favourites.data.FavouriteSpace

internal const val CHAPTER_READ_PREFIX = "chapter_read_overrides_"

// The unsuffixed format has no provenance. Keep it exclusively Normal, including on old backups.
internal fun chapterReadKey(mangaId: Long, space: FavouriteSpace): String = when (space) {
	FavouriteSpace.NORMAL -> "$CHAPTER_READ_PREFIX$mangaId"
	FavouriteSpace.PRIVATE -> "$CHAPTER_READ_PREFIX${mangaId}_${space.dbValue}"
}

internal fun String.isNormalChapterReadKey(): Boolean {
	if (!startsWith(CHAPTER_READ_PREFIX)) return false
	val id = removePrefix(CHAPTER_READ_PREFIX).toLongOrNull() ?: return false
	return this == chapterReadKey(id, FavouriteSpace.NORMAL)
}
