package org.koitharu.kotatsu.list.ui.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.list.ui.ListModelDiffCallback
import org.koitharu.kotatsu.parsers.model.Manga

class ModernCoverReadingStateTest {

	@Test
	fun `only reading and download changes qualify for a metadata refresh`() {
		val manga = Manga(
			id = 1L, title = "Book", altTitles = emptySet(), url = "/1", publicUrl = "/1",
			rating = 0f, contentRating = null, coverUrl = "/cover", tags = emptySet(),
			state = null, authors = emptySet(), source = UnknownMangaSource,
		)
		val pending = MangaGridModel(manga, null, 0, null, true, false, readingMetadataPending = true)
		val read = pending.copy(
			readingMetadataPending = false, unreadCount = 2, counter = 2, showContinueReading = true,
			isSaved = true, downloadVerification = DownloadVerification.VERIFIED_DOWNLOADED,
		)
		assertEquals(GridMetadataChange.STATUS, read.getChangePayload(pending))
		assertEquals(GridMetadataChange.STATUS, pending.getChangePayload(read))
		val advanced = read.copy(progress = progress(0.5f))
		assertEquals(GridMetadataChange.PROGRESS, advanced.getChangePayload(pending))
		assertEquals(GridMetadataChange.PROGRESS, pending.getChangePayload(advanced))
		for (combined in listOf(
			advanced.copy(override = MangaOverride("/other", null, null)),
			advanced.copy(localDisplayTitle = "Renamed"),
			advanced.copy(isTitleHidden = true),
			advanced.copy(isGridSpacingIncreased = true),
			advanced.copy(isPinned = true),
		)) {
			assertEquals(ListModelDiffCallback.PAYLOAD_PROGRESS_CHANGED, combined.getChangePayload(pending))
		}
		assertNull(advanced.copy(manga = manga.copy(id = 2L)).getChangePayload(pending))
		assertNull(advanced.copy(manga = manga.copy(coverUrl = "/other")).getChangePayload(pending))
		assertFalse(read.copy(isTitleOverCover = false).getChangePayload(pending) is GridMetadataChange)
	}

	@Test
	fun `completed progress with zero unread is caught up`() {
		assertEquals(
			ModernCoverReadingState.CAUGHT_UP,
			resolveModernCoverReadingState(0, progress(1f)),
		)
	}

	@Test
	fun `partial progress with unread chapters is orange in progress state`() {
		assertEquals(
			ModernCoverReadingState.IN_PROGRESS,
			resolveModernCoverReadingState(3, progress(0.8f)),
		)
	}

	@Test
	fun `started history at zero percent with unread chapters is still in progress`() {
		assertEquals(
			ModernCoverReadingState.IN_PROGRESS,
			resolveModernCoverReadingState(3, progress(0f)),
		)
	}

	@Test
	fun `unread without reading progress stays unread`() {
		assertEquals(
			ModernCoverReadingState.UNREAD,
			resolveModernCoverReadingState(3, null),
		)
	}

	@Test
	fun `pending reading metadata is distinct from confirmed no activity`() {
		assertEquals(ModernCoverReadingState.PENDING, resolveModernCoverReadingState(null, null, pending = true))
		assertEquals(ModernCoverReadingState.NONE, resolveModernCoverReadingState(null, null))
	}

	@Test
	fun `completed refresh replaces pending with authoritative unread and progress`() {
		assertEquals(ModernCoverReadingState.PENDING, resolveModernCoverReadingState(null, progress(1f), pending = true))
		assertEquals(ModernCoverReadingState.CAUGHT_UP, resolveModernCoverReadingState(0, progress(1f)))
	}

	@Test
	fun `missing unread projection never becomes caught up`() {
		assertEquals(
			ModernCoverReadingState.NONE,
			resolveModernCoverReadingState(null, progress(1f)),
		)
	}

	@Test
	fun `completed progress without unread authority never becomes caught up`() {
		assertEquals(
			ModernCoverReadingState.NONE,
			resolveModernCoverReadingState(0, progress(1f, hasUnreadAuthority = false)),
		)
	}

	@Test
	fun `new unread chapters beat an old completed progress snapshot`() {
		assertEquals(
			ModernCoverReadingState.IN_PROGRESS,
			resolveModernCoverReadingState(2, progress(1f)),
		)
	}

	private fun progress(percent: Float, hasUnreadAuthority: Boolean = true) = ReadingProgress(
		percent = percent,
		totalChapters = 10,
		mode = ProgressIndicatorMode.PERCENT_READ,
		hasUnreadAuthority = hasUnreadAuthority,
	)
}
