package org.koitharu.kotatsu.favourites.domain

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.favourites.ui.container.BadgeGroup
import org.koitharu.kotatsu.favourites.ui.container.visibleCardCount
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.favourites.ui.list.FavouriteEmptyReason
import org.koitharu.kotatsu.favourites.ui.list.emptyShelfMessage
import org.koitharu.kotatsu.favourites.ui.list.forShelf
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

class FavouriteShelfFilterTest {

	@Test fun countsMatchSearchGroupsAfterSourceAndSafetyFiltering() {
		val group = BadgeGroup(19L, "Moon stories", listOf(11L, 12L), setOf(5L))
		val groups = listOf(group)
		val visible = setOf(11L, 12L, 13L)
		assertEquals(2, visible.visibleCardCount(null, null, groups, "", true))
		assertEquals(1, visible.visibleCardCount(5L, emptySet(), groups, "MOON", true))
		assertEquals(0, visible.visibleCardCount(6L, emptySet(), groups, "Moon", true))
		assertEquals(1, visible.visibleCardCount(5L, setOf(11L, 12L), groups, "Moon", false))
		assertEquals(0, setOf(13L).visibleCardCount(5L, emptySet(), groups, "Moon", false))
		assertEquals(1, emptySet<Long>().visibleCardCount(5L, emptySet(), groups, "Moon", true))
		assertEquals(0, emptySet<Long>().visibleCardCount(null, emptySet(), groups, "Moon", true))
		assertEquals(1, visible.visibleCardCount(null, setOf(13L), emptyList(), "title", true))
	}

	@Test fun filterAndSearchCannotCrossSpacesOrPersistATitle() {
		val normal = FavouriteSpace.NORMAL
		val private = FavouriteSpace.PRIVATE
		val saved = mutableMapOf<FavouriteSpace, String>()
		fun open() = FavouriteShelves({ FavouriteContentType.MANGA }, saved::get) { space, name ->
			saved[space] = name
			true
		}
		val shelves = open()
		val queries = FavouriteShelfQueries()
		queries.forSpace(normal).value = "normal query"
		queries.forSpace(private).value = "private title"
		shelves.setFilter(private, FavouriteShelfFilter.NOVEL)
		assertEquals(FavouriteShelfFilter.BOTH, shelves[normal].filter.value)
		assertEquals("normal query", queries.forSpace(normal).value)
		shelves.setFilter(normal, FavouriteShelfFilter.MANGA)
		assertEquals("private title", queries.forSpace(private).value)
		assertEquals(mapOf(normal to "MANGA", private to "NOVEL"), saved)
		val reopened = open()
		assertEquals(FavouriteContentType.NOVEL, reopened[private].type.value)
		assertEquals(FavouriteShelfFilter.MANGA, reopened[normal].filter.value)
		reopened.setFilter(private, FavouriteShelfFilter.BOTH)
		assertEquals(FavouriteShelfFilter.MANGA, open()[normal].filter.value)
		assertEquals("", FavouriteShelfQueries().forSpace(normal).value)
	}

	@Test fun failedSaveLeavesTheVisibleShelfAndFilterUnchanged() {
		val shelves = FavouriteShelves({ FavouriteContentType.MANGA }, { null }) { _, _ -> false }
		shelves.setFilter(FavouriteSpace.PRIVATE, FavouriteShelfFilter.NOVEL)
		assertEquals(FavouriteShelfFilter.BOTH, shelves[FavouriteSpace.PRIVATE].filter.value)
		assertEquals(FavouriteContentType.MANGA, shelves[FavouriteSpace.PRIVATE].type.value)
	}

	@Test fun absentOrUnknownPreferencePreservesBothTabsAndTheLastSelection() {
		for (stored in listOf(null, "", "UNKNOWN")) {
			val shelf = FavouriteShelfState(FavouriteContentType.NOVEL, FavouriteShelfFilter.restore(stored))
			assertEquals(FavouriteShelfFilter.BOTH, shelf.filter.value)
			assertEquals(FavouriteContentType.NOVEL, shelf.type.value)
			assertTrue(shelf.selectTab(FavouriteContentType.MANGA))
			assertEquals(FavouriteContentType.MANGA, shelf.type.value)
		}
	}

	@Test fun restrictingEitherShelfKeepsThePreviousTabForResetAndRestart() {
		for (tab in FavouriteContentType.entries) {
			val shelf = FavouriteShelfState(tab, FavouriteShelfFilter.BOTH)
			for (filter in listOf(FavouriteShelfFilter.MANGA, FavouriteShelfFilter.NOVEL)) {
				shelf.applyFilter(filter)
				assertEquals(filter.fixedType, shelf.type.value)
				assertFalse(shelf.selectTab(FavouriteContentType.entries.first { it != filter.fixedType }))
				val restored = FavouriteShelfState(tab, FavouriteShelfFilter.restore(shelf.filter.value.name))
				assertEquals(filter.fixedType, restored.type.value)
				restored.applyFilter(FavouriteShelfFilter.BOTH)
				assertEquals(tab, restored.type.value)
			}
		}
	}

	@Test fun categoriesCardsGroupsAndMembershipCountsUseTheSameSingleType() {
		val kinds = listOf(false, true, false)
		for (choice in listOf(FavouriteShelfFilter.MANGA, FavouriteShelfFilter.NOVEL)) {
			val active = FavouriteShelfState(FavouriteContentType.NOVEL, choice).type.value
			assertEquals(kinds.filter(choice::includes), kinds.filter(active::includes))
			assertEquals(if (choice == FavouriteShelfFilter.MANGA) 2 else 1, kinds.count(choice::includes))
			assertEquals(choice == FavouriteShelfFilter.MANGA, active.supportsGroups)
		}
	}

	@Test fun filteredEmptyStatesIdentifyTheSelectedShelf() {
		assertEquals(R.string.favourites_shelf_empty_manga, FavouriteShelfFilter.MANGA.emptyShelfMessage())
		assertEquals(R.string.favourites_shelf_empty_novel, FavouriteShelfFilter.NOVEL.emptyShelfMessage())
	}

	@Test fun onlyAnOrdinaryEmptyShelfUsesTheMangaOrNovelHint() {
		val plain = FavouriteEmptyReason.SHELF.row(R.string.you_have_not_favourites_yet)
		assertSame(plain, plain.forShelf(FavouriteShelfFilter.BOTH))
		for (filter in listOf(FavouriteShelfFilter.MANGA, FavouriteShelfFilter.NOVEL)) {
			assertEquals(filter.emptyShelfMessage(), plain.forShelf(filter).textSecondary)
			for ((row, label) in listOf(
				FavouriteEmptyReason.SEARCH.row() to 0,
				FavouriteEmptyReason.FILTERED.row() to R.string.reset_filter,
				FavouriteEmptyReason.FILTERED.row(R.string.favorites_no_groups) to R.string.reset_filter,
				FavouriteEmptyReason.FILTERED.row(R.string.favorites_no_novel_groups) to R.string.reset_filter,
				FavouriteEmptyReason.FILTERED.row(R.string.favorites_no_ungrouped) to R.string.reset_filter,
				FavouriteEmptyReason.DOWNLOADS.row() to R.string.favourites_rescan_downloads,
				FavouriteEmptyReason.SIMILAR_TITLES.row() to R.string.library_scan_back_to_favourites,
			)) {
				assertSame(row, row.forShelf(filter))
				assertEquals(label, row.actionStringRes)
			}
		}
	}

	@Test fun localFilteringPreservesOrderAndCountBeforePaging() {
		val items = listOf("novel1", "manga1", "novel2", "manga2", "manga3")
		fun visible(filter: FavouriteShelfFilter) = filter.filterLocal(items) { it.startsWith("novel") }
		assertSame(items, visible(FavouriteShelfFilter.BOTH))
		assertEquals(listOf("novel1", "novel2"), visible(FavouriteShelfFilter.NOVEL))
		assertEquals(listOf("manga1", "manga2", "manga3"), visible(FavouriteShelfFilter.MANGA))
		assertTrue(FavouriteShelfFilter.NOVEL.filterLocal(visible(FavouriteShelfFilter.MANGA)) { false }.isEmpty())
	}
}
