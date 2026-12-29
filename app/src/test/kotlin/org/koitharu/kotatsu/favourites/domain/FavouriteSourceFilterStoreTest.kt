package org.koitharu.kotatsu.favourites.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember
import org.koitharu.kotatsu.favourites.ui.container.BadgeGroup
import org.koitharu.kotatsu.favourites.ui.container.visibleCardCount
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.ui.model.ExtensionFilter

class FavouriteSourceFilterStoreTest {

	@Test fun categoryBadgesFollowGroupModePlacementAndSpaceBeforePaging() {
		for (space in FavouriteSpace.entries) {
			val placed = group(1, 11, 12).copy(categoryIds = setOf(101), space = space)
			val elsewhere = group(2, 21, 22).copy(categoryIds = setOf(102), space = space)
			val foreign = group(3, 31, 32).copy(space = FavouriteSpace.entries.single { it != space })
			val hidden = group(4, 41, 42).let { g -> g.copy(space = space, members = g.members.map { it.copy(isNsfw = true) }) }
			val groups = listOf(placed, elsewhere, foreign, hidden)
			val scoped = groups.groupsInScope(space, listOf(101), hideNsfw = true)
			val badges = scoped.map { BadgeGroup(it.id, it.title, it.memberIds, it.categoryIds) }
			val ids = setOf(11L, 12L, 21L, 22L, 31L, 41L)
			val only = ListFilterOption.Group.ONLY
			val ungrouped = ListFilterOption.Group.UNGROUPED
			assertEquals(5, ids.visibleCardCount(null, null, badges, "", true))
			assertEquals(scoped.matchingGroupCards(ids.asSequence(), true, "", emptyList()).size,
				ids.visibleCardCount(null, null, badges, "", true, only))
			assertEquals(1, ids.visibleCardCount(101, null, badges, "", true, ungrouped, groups.groupedIds(space)))
			assertEquals(0, ids.visibleCardCount(101, setOf(21), badges, "Pair 2", true, only))
			assertEquals(1, emptySet<Long>().visibleCardCount(null, null, badges, "", true, only))
			assertEquals(0, emptySet<Long>().visibleCardCount(null, null, badges, "", false, only))
			assertEquals(1, ids.visibleCardCount(null, emptySet(), badges, "PAIR 1", false, only))
			assertEquals(0, ids.visibleCardCount(null, null, emptyList(), "", true, only))
		}
	}

	@Test fun `only matching groups in the current space and set can be pinned or searched`() {
		val placed = group(1, 11, 12).copy(categoryIds = setOf(101))
		val otherSet = group(2, 21, 22).copy(categoryIds = setOf(102))
		val implicit = group(3, 31, 32)
		val privateGroup = group(4, 11, 41).copy(space = FavouriteSpace.PRIVATE)
		val groups = listOf(placed, otherSet, implicit, privateGroup)
		val scoped = groups.groupsInScope(FavouriteSpace.NORMAL, listOf(101), hideNsfw = false)
		val pins = listOf(4L, 2L, 3L)
		assertEquals(listOf(implicit, placed), scoped.matchingGroupCards(sequenceOf(11, 21, 31, 32, 41), false, "", pins))
		assertEquals(listOf(placed), scoped.matchingGroupCards(emptySequence(), true, "PAIR 1", pins))
		assertTrue(scoped.matchingGroupCards(emptySequence(), true, "Pair 2", pins).isEmpty())
		assertTrue(scoped.matchingGroupCards(sequenceOf(21, 41), false, "", pins).isEmpty())
		assertEquals(setOf(11L, 12L, 21L, 22L, 31L, 32L), groups.groupedIds(FavouriteSpace.NORMAL))
		assertEquals(setOf(11L, 41L), groups.groupedIds(FavouriteSpace.PRIVATE))
	}

	@Test fun `hidden groups still count as membership and repeated members do not fill a page`() {
		val large = group(1, *(1L..90L).toList().toLongArray())
		val hidden = group(2, 91, 92).let { it.copy(members = it.members.map { member -> member.copy(isNsfw = true) }) }
		val groups = listOf(large, hidden, group(3, 93, 94))
		val scoped = groups.groupsInScope(FavouriteSpace.NORMAL, listOf(100), hideNsfw = true)
		assertEquals(listOf(1L, 3L), scoped.matchingGroupCards((1L..95L).asSequence(), false, "", emptyList()).map { it.id })
		assertEquals(listOf(95L), (1L..95L).toList() - groups.groupedIds(FavouriteSpace.NORMAL))
	}

	@Test fun `group choices each add one to the filter badge and all adds none`() {
		val all = ExtensionFilter(emptyList(), emptySet(), isAdvanced = true)
		assertEquals(0, all.advancedCount)
		for (option in ListFilterOption.Group.entries) {
			val selected = all.copy(group = option)
			assertTrue(selected.isActive)
			assertEquals(1, selected.advancedCount)
			assertEquals(2, selected.copy(downloadStatus = ListFilterOption.Downloaded).advancedCount)
			assertEquals(1, selected.copy(readingProgress = ListFilterOption.ReadingProgress.IN_PROGRESS).advancedCount)
		}
	}

	private fun group(id: Long, vararg ids: Long) = LibraryGroup(
		id, "Pair $id", null, ids.mapIndexed { position, mangaId ->
			LibraryGroupMember(mangaId, position, "Title $mangaId", null, false, null, "fixture")
		}, 0,
	)

	@Test
	fun `source selection is shared across category pages`() {
		val store = FavouriteSourceFilterStore()
		store.set(FavouriteContentType.MANGA, "MIHON_123", true)

		assertEquals(setOf("MIHON_123"), store.state.value[FavouriteContentType.MANGA])
	}

	@Test
	fun `manga and novel source selections stay independent`() {
		val store = FavouriteSourceFilterStore()
		store.set(FavouriteContentType.MANGA, "MIHON_123", true)
		store.set(FavouriteContentType.NOVEL, "MIHON_456", true)
		store.clear(FavouriteContentType.MANGA)

		assertTrue(store.state.value[FavouriteContentType.MANGA].isNullOrEmpty())
		assertEquals(setOf("MIHON_456"), store.state.value[FavouriteContentType.NOVEL])
	}
}
