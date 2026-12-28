package org.koitharu.kotatsu.favourites.ui.list

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember
import java.io.File

class FavouritesPaginationRegressionTest {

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
		val projection = source.substringAfter("overridevalcontent=combine(").substringBefore(".distinctUntilChanged()")
		assertTrue(projection.contains("queryWindow==databaseWindow.value"))
		assertTrue(projection.contains("isPaginationReady.set(offerMore||visible.size==display.limit)"))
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
		assertEquals(320, nextGroupWindow(window, 64, 64))
		assertEquals(384, nextGroupWindow(window, 128, 64))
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
