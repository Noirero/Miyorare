package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonBookmarkTest {
	private val saved = ReaderState(10L, 7, 3500)
	private val bookmark = WebtoonBookmark(5L, saved)

	@Test
	fun loadedBookmarkRestoresItsOwnPageEvenWhenTheImageIsSlow() {
		val pending = PendingWebtoonScroll()
		bookmark.navigate(10L, { target ->
			assertFalse(target.matches(6L, 10L, 7))
			assertFalse(target.matches(5L, 11L, 7))
			assertFalse(target.matches(5L, 10L, 8))
			assertTrue(target.matches(5L, 10L, 7))
			pending.request(target.imageId, target.state)
			true
		}) { error("Unexpected chapter jump") }
		assertEquals(saved, pending.snapshot(5L, 10L, 7, null))
		assertEquals(3500, pending.take())
	}

	@Test
	fun preloadedOtherChapterAndUnknownOriginCannotBypassPeekGuard() {
		for (origin in listOf(11L, null)) {
			val jumps = mutableListOf<ReaderState>()
			bookmark.navigate(origin, { error("Unexpected direct jump") }) { jumps.add(it) }
			assertEquals(listOf(saved), jumps)
		}
	}

	@Test
	fun missingPageForwardsSavedOffsetIncludingZeroToChapterJump() {
		for (scroll in listOf(3500, 0)) {
			val state = saved.copy(scroll = scroll)
			val jumps = mutableListOf<ReaderState>()
			WebtoonBookmark(5L, state).navigate(10L, { false }) { jumps.add(it) }
			assertEquals(listOf(state), jumps)
		}
	}

	@Test
	fun retryNeverAppliesStoredOffsetToAReplacementImage() {
		val request = ChapterRetry(1L, 11L, 10L, 7, 3500, false, true, bookmark.imageId)
		assertEquals(3500, request.bookmarkScroll(5L))
		assertEquals(0, request.bookmarkScroll(6L))
		assertEquals(0, request.bookmarkScroll(null))
		assertEquals(3500, request.copy(bookmarkImageId = null).bookmarkScroll(null))
	}
}
