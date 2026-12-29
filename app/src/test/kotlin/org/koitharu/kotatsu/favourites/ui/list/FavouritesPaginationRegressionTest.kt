package org.koitharu.kotatsu.favourites.ui.list

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.groupsInScope
import org.koitharu.kotatsu.favourites.domain.matchingGroupCards
import org.koitharu.kotatsu.favourites.groups.ui.GroupScrollMemory
import org.koitharu.kotatsu.favourites.groups.ui.ScrollScope
import org.koitharu.kotatsu.favourites.groups.ui.ScrollAnchor
import org.koitharu.kotatsu.favourites.groups.ui.loadMemberPage
import org.koitharu.kotatsu.favourites.groups.ui.memberPageEnd
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.R

class FavouritesPaginationRegressionTest {

	@Test fun failedMemberReadRetriesFromLastCompleteBatch() = runBlocking {
		val source = (1..643).toList()
		var rows = loadMemberPage(source, 0) { it }
		val failure = runCatching {
			rows = rows + loadMemberPage(source, rows.size) {
				check(it != 510)
				it
			}
		}
		assertTrue(failure.isFailure)
		assertEquals(source.take(320), rows)
		rows = rows + loadMemberPage(source, rows.size) { it }
		assertEquals(source.take(640), rows)
		rows = rows + loadMemberPage(source, rows.size) { it }
		assertEquals(source, rows)
	}

	@Test
	fun `database window refresh cannot consume pagination permit`() {
		val source = source("org/koitharu/kotatsu/favourites/ui/list/FavouritesListViewModel.kt")
		val observeBlock = source
			.substringAfter("privatefunobserveFavorites()=combine(")
			.substringBefore("privatefunseparateLocalFromFavourites")

		assertFalse(
			"observeFavorites must not lock pagination because identical visible results can be suppressed",
			observeBlock.contains("isPaginationReady.set(false)"),
		)
		assertTrue(
			source.contains("if(!isPaginationReady.compareAndSet(true,false))return"),
		)
		val projection = source.substringAfter("overridevalcontent", missingDelimiterValue = "")
			.substringAfter("combine(observeFavorites(),", missingDelimiterValue = "")
			.substringBefore(".distinctUntilChanged()")
		assertTrue(projection.contains("queryWindow==databaseWindow.value"))
		assertTrue(projection.contains("isPaginationReady.set(visible.size==display.limit)"))
	}

	@Test fun twoScreenRunwayUsesTheMeasuredViewport() {
		assertFalse(nearPageEnd(289, 298, 320))
		assertTrue(nearPageEnd(290, 299, 320))
		assertTrue(nearPageEnd(230, 259, 320))
		assertFalse(nearPageEnd(-1, -1, 320))
		assertEquals(2, memberPageEnd(0, 2))
		assertEquals(319, memberPageEnd(0, 319))
		assertEquals(320, memberPageEnd(0, 321))
		assertEquals(640, memberPageEnd(320, 700))
		assertEquals(700, memberPageEnd(640, 700))
	}

	@Test fun scrollReturnsToTheSameGroupAndSpaceOnly() {
		val memory = GroupScrollMemory()
		val key = ScrollScope(FavouriteSpace.NORMAL, 7)
		val anchor = ScrollAnchor(400, 19)
		memory.save(key, anchor)
		assertEquals(anchor, memory.read(key.copy()))
		assertEquals(null, memory.read(key.copy(space = FavouriteSpace.PRIVATE)))
		assertEquals(null, memory.read(key.copy(id = 8)))
		assertEquals(null, memory.read(key.copy(shelf = "MANGA/ONLY")))
		memory.save(key, ScrollAnchor(0, 0))
		assertEquals(null, memory.read(key))
	}

	@Test fun appendKeepsRowsAndRetriesOnlyOnRequest() = runBlocking {
		val append = PageAppend()
		val row = ButtonFooter(R.string.retry)
		var attempts = 0
		val source = flow<List<ListModel>> {
			emit(listOf(row))
			if (++attempts == 1) {
				while (!append.pending) kotlinx.coroutines.yield()
				throw java.io.IOException()
			}
			append.finish()
			emit(listOf(row, row))
		}
		var failed = false
		var loading = false
		withTimeout(5_000) {
			append.observe(source).first { rows ->
				assertEquals(row, rows.first())
				when {
					rows.last() is LoadingFooter -> loading = true
					(rows.last() as? ButtonFooter)?.textResId == R.string.try_again -> {
						assertEquals(1, attempts)
						failed = true
						append.retry(rows.last() as ButtonFooter)
					}
					rows.size == 1 && !failed -> append.start()
					else -> Unit
				}
				rows == listOf(row, row)
			}
		}
		assertTrue(loading && failed)
		assertEquals(2, attempts)
	}

	@Test fun failedAppendReleasesEachNewContextAndIgnoresOldRetry() = runBlocking {
		for (change in listOf("search", "filter", "type", "sort", "scan")) {
			val context = MutableStateFlow("original")
			val append = PageAppend()
			val old = ButtonFooter(R.string.retry)
			val next = ButtonFooter(R.string.more)
			val attempts = mutableListOf<String>()
			val source = flow<List<ListModel>> {
				val key = context.value
				attempts += key
				if (attempts.size == 3) {
					append.finish()
					emit(listOf(next, next))
				} else {
					emit(listOf(if (key == "original") old else next))
					while (!append.pending) kotlinx.coroutines.yield()
					throw java.io.IOException()
				}
			}
			lateinit var stale: ButtonFooter
			withTimeout(5_000) {
				append.observe(source, context).first { rows ->
					val button = rows.last() as? ButtonFooter
					when {
						rows.size == 1 -> append.start()
						button?.textResId != R.string.try_again -> Unit
						rows.first() == old -> {
							stale = button
							context.value = change
						}
						else -> {
							assertEquals(listOf("original", change), attempts)
							assertFalse(append.retry(stale))
							assertTrue(append.retry(button))
						}
					}
					rows == listOf(next, next)
				}
			}
			assertEquals(listOf("original", change, change), attempts)
		}
	}

	@Test fun collectingAgainDoesNotRetryTheFailedWindow() = runBlocking {
		val append = PageAppend()
		val context = MutableStateFlow("original")
		var attempts = 0
		val rows = append.observe(flow {
			attempts++
			append.start()
			throw java.io.IOException()
		}, context)
		withTimeout(5_000) {
			val footer = rows.first().last() as ButtonFooter
			assertEquals(footer, rows.first().last())
			assertEquals(1, attempts)
			context.value = "changed"
			val replacement = rows.first().last() as ButtonFooter
			assertEquals(2, attempts)
			assertFalse(append.retry(footer))
			assertTrue(append.retry(replacement))
		}
		Unit
	}

	@Test fun bottomKeepsTheLastGroupsAcrossWindowGrowthInBothSpaces() {
		for (space in FavouriteSpace.entries) {
			val groups = (1L..500L).map { id ->
				val pair = listOf(id * 2 - 1, id * 2).mapIndexed { i, book ->
					LibraryGroupMember(book, i, "$book", null, false, null, "test")
				}
				LibraryGroup(id, "Pair $id", null, pair, 0, space = space)
			}
			val index = groups.groupsByMember()
			val descending = (1000L downTo 1L).toList()
			for (window in listOf(64, 192, 320)) {
				val rows = descending.take(window)
				val expected = (if (window == 64) 469L else 437L)..500L
				assertEquals(expected.toList(), rows.takeGroupPage(64, index, true) { it }.map { index.getValue(it).id })
				assertEquals(expected.toList(), groups.matchingGroupCards(
					rows.asSequence(), false, "", emptyList(), fromBottom = true, limit = 64,
				).map { it.id })
			}
			val placed = groups.first().copy(categoryIds = setOf(8L))
			assertEquals(listOf(499L, 500L), groups.matchingGroupCards(
				descending.asSequence(), false, "", listOf(1L, 2L), fromBottom = true, limit = 2,
			).map { it.id })
			val outside = groups[1].copy(categoryIds = setOf(9L))
			val scoped = listOf(placed, outside, groups.last()).groupsInScope(space, listOf(8L), false)
			assertEquals(listOf(placed, groups.last()), scoped.matchingGroupCards(
				sequenceOf(1000L, 999L), true, "pAIR", listOf(2L, 1L), fromBottom = true, limit = 2,
			))
			val distant = listOf(1000L, 811L, 650L, 999L, 2L)
			assertEquals(listOf(650L, 811L, 1000L), distant.takeGroupPage(3, index, true) { it })
			assertEquals(listOf(811L, 1000L), distant.takeGroupPage(2, emptyMap(), true) { it })
		}
	}

	@Test fun groupsOnlyKeepsPlacementOnlyCardsAtTheEndWhenPagingFromBottom() {
		for (space in FavouriteSpace.entries) {
			val groups = (1L..66L).map { id ->
				val members = listOf(id * 2 - 1, id * 2).mapIndexed { i, book ->
					LibraryGroupMember(book, i, "$book", null, false, null, "test")
				}
				// Group 10 also has matching members and must keep its position.
				val placement = if (id == 10L || id >= 65L) setOf(8L) else emptySet()
				LibraryGroup(id, "Pair $id", null, members, 0, space = space, categoryIds = placement)
			}
			fun page(count: Int, limit: Int, pins: List<Long>, bottom: Boolean = true) =
				groups.take(count).matchingGroupCards(
					(if (bottom) 128L downTo 1L else 1L..128L).asSequence(), true, "pAIR", pins, bottom, limit,
				).map { it.id }
			for (count in 65..66) {
				val all = (1L..count.toLong()).toList()
				assertEquals(all, page(count, 128, emptyList(), bottom = false))
				for (limit in listOf(64, 128, 1)) {
					val tail = all.takeLast(limit)
					assertEquals(tail, page(count, limit, emptyList()))
					val pins = listOf(50L, 1L)
					assertEquals(pins.filter { it in tail } + (tail - pins.toSet()), page(count, limit, pins))
				}
			}
		}
	}

	@Test fun threeIdenticalPagesDoNotHideTheNextTitle() {
		val rows = (1L..10_000L).toList()
		val members = rows.take(192).mapIndexed { i, id -> LibraryGroupMember(id, i, "$id", null, false, null, "test") }
		val index = listOf(LibraryGroup(193L, "Group", null, members, 0)).groupsByMember()
		var window = 64
		assertEquals(listOf(1L), rows.take(window).takeGroupPage(64, index) { it })
		window = nextGroupWindow(window, 64, 64)
		assertEquals(192, window)
		assertEquals(listOf(1L), rows.take(window).takeGroupPage(64, index) { it })
		window = nextGroupWindow(window, 64, 64)
		assertEquals(listOf(1L) + (193L..255L), rows.take(window).takeGroupPage(64, index) { it })
		assertEquals(640, nextGroupWindow(window, 64, 64))
		assertEquals(448, nextGroupWindow(window, 128, 64))
		assertEquals(rows.take(64), rows.takeGroupPage(64, emptyMap()) { it })
		assertEquals(listOf(120L, 193L), listOf(120L, 193L, 8L).takeGroupPage(64, index) { it })
	}

	@Test
	fun `fast scroll rechecks pagination bounds after settling`() {
		val source = source("org/koitharu/kotatsu/list/ui/MangaListFragment.kt")
		val stopBlock = source
			.substringAfter("overridefunonFastScrollStop(fastScroller:FastScroller){")
			.substringBefore("privatefuncollectSelectedItems()")

		assertTrue(stopBlock.contains("paginationListener?.postInvalidate(it)"))
	}

	private fun source(relativePath: String): String {
		return (
			sequenceOf(
				File("src/main/kotlin", relativePath),
				File("app/src/main/kotlin", relativePath),
			).firstOrNull(File::isFile)?.readText()
				?: error("Cannot find production source: $relativePath")
			)
			.replace(Regex("""//[^\r\n]*"""), "")
			.replace(Regex("""\s+"""), "")
	}
}
