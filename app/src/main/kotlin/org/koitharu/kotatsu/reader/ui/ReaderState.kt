package org.koitharu.kotatsu.reader.ui

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.bookmarks.domain.epubHighlight
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.parsers.model.Manga

@Parcelize
data class ReaderState(
	val chapterId: Long,
	val page: Int,
	val scroll: Int,
) : Parcelable {

	constructor(history: MangaHistory) : this(
		chapterId = history.chapterId,
		page = history.page,
		scroll = history.scroll,
	)

	constructor(manga: Manga, branch: String?) : this(
		chapterId = manga.chapters?.let {
			it.firstOrNull { x -> x.branch == branch } ?: it.firstOrNull()
		}?.id ?: error("Cannot find first chapter"),
		page = 0,
		scroll = 0,
	)

	companion object {

		fun fromBookmark(bookmark: Bookmark): ReaderState {
			// Highlights store the exact character in page; ordinary EPUB marks encode it in scroll.
			val highlight = bookmark.epubHighlight
			return if (highlight != null) ReaderState(bookmark.chapterId, 0, encodeEpubOffset(highlight.start))
			else ReaderState(bookmark.chapterId, bookmark.page, bookmark.scroll)
		}

		// EPUB progress: scroll >= 0 is a legacy 0..1000 permille value, negative values
		// encode an exact character offset within the chapter (lossless restore)
		fun encodeEpubOffset(offset: Int): Int = -offset - 1

		fun decodeEpubOffset(scroll: Int): Int? = if (scroll < 0) -scroll - 1 else null
	}
}
