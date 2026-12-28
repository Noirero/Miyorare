package org.koitharu.kotatsu.favourites.ui.list

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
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
					rows.last() == ButtonFooter(R.string.try_again) -> {
						assertEquals(1, attempts)
						failed = true
						append.retry()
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
