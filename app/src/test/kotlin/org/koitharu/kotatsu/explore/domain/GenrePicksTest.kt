@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, org.koitharu.kotatsu.parsers.InternalParsersApi::class)

package org.koitharu.kotatsu.explore.domain

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.db.dao.PicksMembership
import org.koitharu.kotatsu.core.parser.EmptyMangaRepository
import org.koitharu.kotatsu.mihon.MihonFilterMapper
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GenrePicksTest {
	private fun source(key: String) = object : MangaSource { override val name = key }
	private val sites = (1..12).map { source(it.toString()) }
	private fun book(id: Long, title: String = "Book $id", site: MangaSource = sites.first()) = Manga(
		id = id, title = title, altTitles = emptySet(), url = "/$id", publicUrl = "https://fixture.invalid/$id",
		rating = 0f, contentRating = null, coverUrl = null, tags = emptySet(), state = null, authors = emptySet(),
		source = site,
	)
	private val local = (101L..120L).map { book(it) }

	@Test
	fun previewNeverFetchesAndFirstPassConsumesOnlyFiveNewSourcesPerScroll() = runTest {
		val calls = mutableListOf<Pair<Int, Int>>()
		val shelf = GenrePicks(sites, { testScheduler.currentTime }) { site, offset ->
			val n = site.name.toInt()
			calls += n to offset
			PickResult(if (offset == 0) listOf(book(n.toLong())) else emptyList())
		}
		val preview = shelf.state.value.preview(local)
		repeat(20) { assertEquals(local.take(8), shelf.state.value.preview(local)) }
		assertEquals(preview, shelf.state.value.items(preview, local))
		assertTrue(calls.isEmpty())
		for (size in listOf(5, 10, 12)) {
			shelf.load(PickAction.NEXT)
			val state = shelf.state.value
			assertEquals(size, state.asked)
			assertEquals((1..size).map { it to 0 }, calls)
			assertEquals(preview, state.items(preview, local).take(8))
			assertFalse(state.finished)
		}
		val cached = shelf.state.value
		assertEquals((1L..8L).toList(), cached.preview(local).map { it.id })
		assertEquals(cached.books, cached.items(cached.preview(local), local))
		assertEquals(12, calls.size)
		repeat(3) { shelf.load(PickAction.NEXT) }
		assertTrue(shelf.state.value.finished)
		assertEquals((1..12).map { it to 1 }, calls.drop(12))
		shelf.load(PickAction.NEXT)
		assertEquals(24, calls.size)
	}

	@Test
	fun sourceOrderIsPinThenReadingSessionsThenPreferredLanguageThenStableName() {
		val list = listOf(
			PickSource(source("z"), false, 3, "id"),
			PickSource(source("b"), false, 3, "en"),
			PickSource(source("a"), false, 3, "en"),
			PickSource(source("hot"), false, 33, "en"),
			PickSource(source("pin"), true, 0, "en"),
			PickSource(source("pin-id"), true, 0, "id"),
			PickSource(source("pin-hot"), true, 1, "en"),
		)
		assertEquals(listOf("pin-hot", "pin-id", "pin", "hot", "z", "a", "b"), rankPickSources(list, "id").map { it.name })
		assertEquals(listOf("pin-hot", "pin", "pin-id", "hot", "a", "b", "z"), rankPickSources(list.reversed(), null).map { it.name })
	}

	@Test
	fun popularRanksAreInterleavedAndDuplicateWinnerDoesNotDependOnArrivalTime() = runTest {
		val shelf = GenrePicks(sites.take(2), { testScheduler.currentTime }) { site, _ ->
			if (site == sites.first()) {
				delay(700)
				PickResult(listOf(book(1, "Ｓame   Story"), book(2), book(3, "other")))
			} else {
				PickResult(listOf(book(4, "Other"), book(5, " same story "), book(6)))
			}
		}
		shelf.load(PickAction.NEXT)
		assertEquals(listOf(1L, 4L, 2L, 6L), shelf.state.value.books.map { it.id })
	}

	@Test
	fun slowExtensionTimesOutAtTenSecondsWithoutHidingEarlySuccessAndManualRetryResumesItAlone() = runTest {
		var attempt = 0
		val calls = mutableListOf<String>()
		val shelf = GenrePicks(sites.take(2), { testScheduler.currentTime }) { site, offset ->
			calls += site.name
			if (site == sites.first() && attempt++ == 0) delay(11_000)
			PickResult(if (offset == 0) listOf(book(site.name.toLong())) else emptyList())
		}
		val request = launch { shelf.load(PickAction.NEXT) }
		advanceTimeBy(9_999)
		assertTrue(request.isActive)
		assertEquals(listOf(2L), shelf.state.value.books.map { it.id })
		assertFalse(shelf.state.value.finished)
		advanceTimeBy(1)
		runCurrent()
		assertTrue(request.isCompleted)
		assertTrue(shelf.state.value.retry)
		assertFalse(shelf.state.value.finished)
		shelf.load(PickAction.RETRY)
		assertEquals(listOf("1", "2", "1"), calls)
		assertEquals(listOf(1L, 2L), shelf.state.value.books.map { it.id })
		assertFalse(shelf.state.value.retry)
		shelf.load(PickAction.NEXT)
		assertTrue(shelf.state.value.finished)
	}

	@Test
	fun refreshHonoursCountdownAndKeepsCachedTitlesAndRetryOnFailure() = runTest {
		var calls = 0
		val shelf = GenrePicks(sites.take(1), { testScheduler.currentTime }) { _, offset ->
			assertEquals(0, offset)
			calls++
			if (calls == 2) error("offline")
			PickResult(listOf(book(calls.toLong())))
		}
		shelf.load(PickAction.NEXT)
		val cached = shelf.state.value
		assertEquals(30, cached.minutesLeft(0))
		advanceTimeBy(360_000)
		assertEquals(24, cached.minutesLeft(testScheduler.currentTime))
		advanceTimeBy(1_439_999)
		assertEquals(1, cached.minutesLeft(testScheduler.currentTime))
		shelf.load(PickAction.REFRESH)
		assertEquals(1, calls)
		advanceTimeBy(1)
		assertEquals(0, cached.minutesLeft(testScheduler.currentTime))
		shelf.load(PickAction.REFRESH)
		assertEquals(2, calls)
		assertEquals(cached.books, shelf.state.value.books)
		assertTrue(shelf.state.value.retry)
		assertFalse(shelf.state.value.finished)
		assertEquals(0, shelf.state.value.minutesLeft(testScheduler.currentTime))
		shelf.load(PickAction.REFRESH)
		assertEquals(listOf(3L), shelf.state.value.books.map { it.id })
		assertEquals(30, shelf.state.value.minutesLeft(testScheduler.currentTime))
		assertFalse(shelf.state.value.retry)
	}

	@Test
	fun emptyUnsupportedAndFailedSourcesRetainLocalListAndOnlyDisruptedSourcesNeedRetry() = runTest {
		for (size in 0..2) {
			val shelf = GenrePicks(sites.take(size), { 0L }) { site, _ ->
				if (site == sites[1]) error("unavailable")
				PickResult(emptyList())
			}
			shelf.load(PickAction.NEXT)
			val state = shelf.state.value
			assertEquals(local, state.items(state.preview(local), local))
			assertEquals(size == 2, state.retry)
			assertEquals(size != 2, state.finished)
		}
	}

	@Test
	fun closingTheListCancelsInFlightCallsRetainingOnlyCompletedResults() = runTest {
		var canceled = 0
		var fast = 0
		val shelf = GenrePicks(sites.take(5), { 0L }) { site, _ ->
			if (site == sites.first()) {
				fast++
				PickResult(listOf(book(1)))
			} else if (canceled < 4) {
				try { awaitCancellation() } finally { canceled++ }
			} else PickResult(emptyList())
		}
		val request = launch { shelf.load(PickAction.NEXT) }
		runCurrent()
		request.cancelAndJoin()
		assertEquals(4, canceled)
		assertFalse(shelf.state.value.loading)
		assertFalse(shelf.state.value.retry)
		assertEquals(listOf(1L), shelf.state.value.books.map { it.id })
		shelf.load(PickAction.NEXT)
		assertEquals(1, fast)
	}

	@Test
	fun blockingAdapterCannotPublishAfterTimeoutOrExitEvenWhenItReturnsAfterANewerAnswer() = runTest {
		for (exit in listOf(false, true)) {
			val entered = CountDownLatch(1)
			val release = CountDownLatch(1)
			val finished = CountDownLatch(1)
			var attempts = 0
			val shelf = GenrePicks(sites.take(1), { testScheduler.currentTime }) { _, _ ->
				if (++attempts == 1) pickSourceRequest {
					currentCoroutineContext().job.invokeOnCompletion { finished.countDown() }
					entered.countDown()
					// Deliberately synchronous. Cancelling the coroutine cannot release this latch.
					release.await()
					PickResult(listOf(book(1)))
				} else PickResult(listOf(book(2)))
			}
			try {
				val screen = launch { shelf.load(PickAction.NEXT) }
				runCurrent()
				assertTrue(entered.await(10, TimeUnit.SECONDS))
				if (exit) screen.cancel() else advanceTimeBy(10_000)
				runCurrent()
				assertTrue(screen.isCompleted)
				assertFalse(shelf.state.value.loading)
				assertTrue(shelf.state.value.books.isEmpty())
				assertEquals(!exit, shelf.state.value.retry)
				assertEquals(1L, finished.count)
				shelf.load(if (exit) PickAction.NEXT else PickAction.RETRY)
				assertEquals(listOf(2L), shelf.state.value.books.map { it.id })
			} finally {
				release.countDown()
			}
			assertTrue(finished.await(10, TimeUnit.SECONDS))
			runCurrent()
			assertEquals(listOf(2L), shelf.state.value.books.map { it.id })
			assertFalse(shelf.state.value.retry)
		}
	}

	@Test
	fun privateMembershipExcludesMatchingIdsAndNormalizedTitlesEvenFromOtherSources() {
		val hidden = PrivatePicks(listOf(PicksMembership(1L, "Private Story")))
		assertTrue(book(1, "Renamed") in hidden)
		assertTrue(book(2, "PRIVATE  story ", sites.last()) in hidden)
		assertFalse(book(3, "Story") in hidden)
	}

	@Test
	fun repositoryMustReallyOfferBothPopularityAndTheRequestedGenre() = runTest {
		val calls = mutableListOf<Int>()
		val repo = object : EmptyMangaRepository(sites.first()) {
			var popular = false
			var tag = "Drama"
			override suspend fun resolveCatalogSortOrders() = if (popular) setOf(SortOrder.POPULARITY) else emptySet()
			override suspend fun getFilterOptions() = MangaListFilterOptions(
				availableTags = setOf(MangaTag(title = tag, key = "site-key", source = source)),
			)
			override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?): List<Manga> {
				assertEquals(SortOrder.POPULARITY, order)
				assertEquals("site-key", requireNotNull(filter).tags.single().key)
				calls += offset
				return local
			}
		}
		assertTrue(repo.popularGenre(ShowcaseGenre.DRAMA, 0).isEmpty())
		repo.popular = true
		assertTrue(repo.popularGenre(ShowcaseGenre.HORROR, 0).isEmpty())
		assertTrue(calls.isEmpty())
		repo.tag = "Horor"
		assertEquals(local, repo.popularGenre(ShowcaseGenre.HORROR, 12))
		assertEquals(listOf(12), calls)
	}

	private class Order : Filter.Sort("Sort", arrayOf("Latest", "Popularity"), null)
	private class Tag : Filter.TriState("Drama", Filter.TriState.STATE_IGNORE)
	private class Genres(val option: Tag = Tag()) : Filter.Group<Tag>("Genres", listOf(option))

	@Test
	fun dynamicFiltersRequireACombinedPopularityAndGenreRequest() {
		fun form() = FilterList(Order(), Genres())
		val site = sites.first()
		assertTrue(popularFilterTags(site, ShowcaseGenre.HORROR, form(), form()).isEmpty())
		assertTrue(popularFilterTags(site, ShowcaseGenre.DRAMA, FilterList(Genres()), FilterList(Genres())).isEmpty())
		val encoded = popularFilterTags(site, ShowcaseGenre.DRAMA, form(), form())
		val order = Order()
		val genres = Genres()
		MihonFilterMapper.decode(FilterList(order, genres), MangaListFilter(tags = encoded))
		assertEquals(Filter.Sort.Selection(1, false), order.state)
		assertEquals(Filter.TriState.STATE_INCLUDE, genres.option.state)
	}
}
