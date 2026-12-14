package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebtoonPositionTest {
	private val original = ReaderState(10L, 7, 1200)
	private val pending = PendingWebtoonScroll()

	@Test
	fun pageJumpUsesTheDestinationIndexAndMeasuredOffset() {
		val destination = original.atWebtoonPage(10L, 19, 43)
		assertEquals(ReaderState(10L, 19, 43), destination)
		assertEquals(ReaderState(10L, 7, 1200), original)
	}

	@Test
	fun onlyTheSamePageCanInheritAnOffsetWhileLoading() {
		assertEquals(original, original.atWebtoonPage(10L, 7, null))
		assertEquals(0, original.atWebtoonPage(11L, 7, null).scroll)
		assertEquals(0, original.atWebtoonPage(10L, 8, null).scroll)
		assertEquals(0, original.atWebtoonPage(10L, 7, 0).scroll)
	}

	@Test
	fun pendingOffsetIsConsumedOnceEvenWhenZero() {
		for (offset in listOf(0, 1200)) {
			pending.request(5L, original.copy(scroll = offset))
			pending.bind(5L, 10L, 7)
			assertEquals(offset, pending.take())
			assertNull(pending.take())
		}
	}

	@Test
	fun rebindAndRecycleInvalidatePendingScroll() {
		pending.request(5L, original)
		pending.bind(6L, 10L, 7)
		assertNull(pending.take())
		pending.request(5L, original)
		pending.bind(5L, 11L, 7)
		assertNull(pending.take())
		pending.request(5L, original)
		pending.bind(5L, 10L, 8)
		assertNull(pending.take())
		pending.request(5L, original)
		pending.clear()
		assertNull(pending.take())
	}

	@Test
	fun leavingBeforeDecodeKeepsTheRestoreForPauseDestroyAndRendering() {
		pending.request(5L, original)
		repeat(2) {
			assertEquals(original, pending.snapshot(5L, 10L, 7, null))
		}
		assertEquals(1200, pending.take())
		assertEquals(original.copy(scroll = 450), pending.snapshot(5L, 10L, 7, 450))
		assertEquals(original.copy(scroll = 0), pending.snapshot(5L, 10L, 7, 0))
	}

	@Test
	fun snapshotRejectsOtherImagesChaptersAndPagesAndPrefersMeasuredZero() {
		pending.request(5L, original)
		assertNull(pending.snapshot(6L, 10L, 7, null))
		assertNull(pending.snapshot(5L, 11L, 7, null))
		assertNull(pending.snapshot(5L, 10L, 8, null))
		assertEquals(original.copy(scroll = 0), pending.snapshot(5L, 10L, 7, 0))
		pending.clear()
		assertNull(pending.snapshot(5L, 10L, 7, null))
	}
}
