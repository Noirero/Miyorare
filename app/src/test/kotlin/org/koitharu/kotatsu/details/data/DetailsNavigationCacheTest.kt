package org.koitharu.kotatsu.details.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import java.time.Instant

class DetailsNavigationCacheTest {

	private val normal = FavouriteSpace.NORMAL

	@Test
	fun `opening a copy checks its path and ownership and never replays Private after relock`() = runBlocking {
		val cache = DetailsNavigationCache()
		val first = manga(1L, LocalMangaSource, listOf(chapter(1L, LocalMangaSource)))
		val second = first.copy(url = "file:///other/book", chapters = listOf(chapter(2L, LocalMangaSource)))
		val privateSpace = FavouriteSpace.PRIVATE
		cache.putLocalAll(listOf(second), privateSpace)
		cache.putLocalAll(listOf(first), normal)
		assertNull(cache.getLocalManga(second, normal))
		assertNull(cache.getLocalManga(first, privateSpace))
		cache.putLocalAll(listOf(second), normal)
		var unlocked = true
		assertTrue(privateSpace.canShowNavigation(unlocked))
		suspend fun open(item: Manga?, space: FavouriteSpace) =
			cache.checkedSnapshot(item?.copy(chapters = null), space) { _, _ -> unlocked }
		assertSame(first, open(first, normal))
		assertSame(second, open(second, normal))
		assertNull(open(null, normal))
		assertNull(open(second, privateSpace))
		unlocked = false
		assertFalse(privateSpace.canShowNavigation(unlocked))
		assertTrue(normal.canShowNavigation(unlocked))
		assertNull(open(second, privateSpace))
		assertNull(open(first, normal))
		unlocked = true
		assertNull(open(second, privateSpace))
		assertSame(first, open(first, normal))
	}

	@Test
	fun `remote history hint does not retain chapter-bearing manga`() {
		val cache = DetailsNavigationCache()
		val history = history(chapterId = 2L)

		cache.updateHistory(listOf(1L)) { history }

		assertSame(history, cache.getHistory(1L))
		assertNull(cache.getHistory(1L, FavouriteSpace.PRIVATE))
		cache.updateHistory(listOf(1L), FavouriteSpace.PRIVATE) { history }
		assertNull(cache.getHistory(1L))
		assertSame(history, cache.getHistory(1L, FavouriteSpace.PRIVATE))
		assertNull(cache.getLocalManga(null, normal))
	}

	@Test
	fun `remote chapter-bearing manga is rejected from Local snapshot storage`() {
		val cache = DetailsNavigationCache()
		val remote = manga(
			id = 5L,
			source = MangaSource("MIHON_1"),
			chapters = listOf(chapter(id = 6L)),
		)

		cache.putLocalAll(listOf(remote), normal)

		assertNull(cache.getLocalManga(remote, normal))
	}

	@Test
	fun `local snapshot keeps chapter-bearing manga and history independently`() {
		val cache = DetailsNavigationCache()
		val local = manga(
			id = 10L,
			source = LocalMangaSource,
			chapters = listOf(chapter(id = 11L, source = LocalMangaSource)),
		)
		val history = history(chapterId = 11L)

		cache.putLocalAll(listOf(local), normal)
		cache.updateHistory(listOf(local.id)) { history }

		assertSame(local, cache.getLocalManga(local, normal))
		assertSame(history, cache.getHistory(local.id))

		cache.updateHistory(listOf(local.id)) { null }

		assertSame(local, cache.getLocalManga(local, normal))
		assertNull(cache.getHistory(local.id))
	}

	@Test
	fun `remote history churn does not evict prefetched Local manga`() {
		val cache = DetailsNavigationCache()
		val local = manga(
			id = 30L,
			source = LocalMangaSource,
			chapters = listOf(chapter(id = 31L, source = LocalMangaSource)),
		)
		cache.putLocalAll(listOf(local), normal)

		cache.updateHistory((100L..140L).toList()) { mangaId -> history(chapterId = mangaId) }

		assertSame(local, cache.getLocalManga(local, normal))
	}

	@Test
	fun `chapterless local item is not retained as a heavy navigation snapshot`() {
		val cache = DetailsNavigationCache()
		val local = manga(
			id = 20L,
			source = LocalMangaSource,
			chapters = null,
		)

		cache.putLocalAll(listOf(local), normal)

		assertNull(cache.getLocalManga(local, normal))
	}

	private fun history(chapterId: Long) = MangaHistory(
		createdAt = Instant.EPOCH,
		updatedAt = Instant.EPOCH,
		chapterId = chapterId,
		page = 0,
		scroll = 0,
		percent = 0f,
		chaptersCount = 1,
	)

	private fun manga(
		id: Long,
		source: org.koitharu.kotatsu.parsers.model.MangaSource,
		chapters: List<MangaChapter>?,
	) = Manga(
		id = id,
		title = "Cache test",
		altTitles = emptySet(),
		state = null,
		rating = 0f,
		contentRating = null,
		url = "file:///manga-$id",
		publicUrl = "https://example.invalid/manga-$id",
		coverUrl = null,
		largeCoverUrl = null,
		authors = emptySet(),
		description = null,
		source = source,
		tags = emptySet(),
		chapters = chapters,
	)

	private fun chapter(
		id: Long,
		source: org.koitharu.kotatsu.parsers.model.MangaSource = MangaSource("MIHON_1"),
	) = MangaChapter(
		id = id,
		title = "Chapter 1",
		number = 1f,
		volume = 0,
		url = "/chapter-$id",
		scanlator = null,
		uploadDate = 0L,
		branch = null,
		source = source,
	)
}
