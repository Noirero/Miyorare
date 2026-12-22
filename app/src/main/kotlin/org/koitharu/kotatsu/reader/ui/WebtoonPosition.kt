package org.koitharu.kotatsu.reader.ui

internal fun ReaderState.atWebtoonPage(chapter: Long, index: Int, offset: Int?): ReaderState =
	ReaderState(chapter, index, offset ?: if (chapterId == chapter && page == index) scroll else 0)

internal class PendingWebtoonScroll {
	private var target: ReaderState? = null
	private var imageId: Long? = null

	fun bind(id: Long, chapter: Long, index: Int) {
		if (imageId != id || target?.chapterId != chapter || target?.page != index) clear()
	}

	fun request(id: Long, state: ReaderState) {
		imageId = id
		target = state
	}

	// Lifecycle snapshots can repeat before the image becomes ready. Only rendering consumes the request.
	fun snapshot(id: Long, chapter: Long, index: Int, measured: Int?): ReaderState? {
		if (measured != null) return ReaderState(chapter, index, measured)
		return target?.takeIf { imageId == id && it.chapterId == chapter && it.page == index }
	}

	fun clear() {
		imageId = null
		target = null
	}

	fun take(): Int? = target?.scroll.also { clear() }
}

// Use the same chapter-relative coordinates as ReaderIntent.Builder.bookmark.
internal class WebtoonBookmark(val imageId: Long, val state: ReaderState) {
	fun matches(id: Long, chapter: Long, index: Int) =
		imageId == id && state.chapterId == chapter && state.page == index

	fun navigate(currentChapter: Long?, openLoaded: (WebtoonBookmark) -> Boolean, jump: (ReaderState) -> Unit) {
		// A preloaded neighbouring chapter still needs the chapter progress / Peek decision.
		if (requiresBookmarkGuard(true, currentChapter, state.chapterId) || !openLoaded(this)) {
			jump(state)
		}
	}
}
