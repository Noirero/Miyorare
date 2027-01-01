package org.koitharu.kotatsu.favourites.ui.container

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType

/**
 * Deterministic commit-order coverage for the category restore across Category Sets.
 *
 * The device failure was an ordering race: a late tab list from the Set being left
 * committed after the switch to a Set without the remembered category, consumed the
 * pending restore, and the target Set's fallback page then overwrote the memory.
 * The UI test cannot schedule that interleaving reliably, so the exact commit
 * sequence is injected here instead.
 */
class CategoryRestoreDecisionTest {

	@Test fun launchMustMatchTheCommittedSetTypeAndActivePageButNotCounts() {
		val committed = tabs(setA, 0L, remembered)
		val counted = committed.copy(items = committed.items.map { it.copy(count = 23) })
		assertTrue(committed.matchesLaunchPage(counted, setA, novel, 1, null))
		assertFalse(committed.matchesLaunchPage(null, setA, novel, 1, null))
		assertFalse(committed.matchesLaunchPage(counted, setB, novel, 1, null))
		assertFalse(committed.matchesLaunchPage(tabs(setB, 0L, remembered), setA, novel, 1, null))
		assertFalse(committed.matchesLaunchPage(counted, setA, FavouriteContentType.MANGA, 1, null))
		assertFalse(committed.matchesLaunchPage(tabs(setA, remembered, 0L), setA, novel, 1, null))
		assertFalse(committed.matchesLaunchPage(counted, setA, novel, 2, null))
		val pending = PendingCategoryRestore(novel, setA, remembered)
		assertFalse(committed.matchesLaunchPage(counted, setA, novel, 0, pending))
		val fallback = tabs(setA, 0L)
		assertTrue(fallback.matchesLaunchPage(fallback, setA, novel, 0, pending.copy(targetCommitted = true)))
		assertFalse(fallback.matchesLaunchPage(counted, setA, novel, 0, pending.copy(targetCommitted = true)))
		assertTrue(tabs(setA).matchesLaunchPage(tabs(setA), setA, novel, 0, null))
	}

	@Test fun temporaryLocalUndoIsBoundToTheOriginalVisitAndType() {
		for (type in FavouriteContentType.entries) {
			val other = FavouriteContentType.entries.single { it != type }
			val visit = LocalShortcut(type)
			val shortcut = MutableStateFlow<LocalShortcut?>(visit)
			val selected = MutableStateFlow(other)
			assertEquals(null, shortcut.hideShortcut(selected))
			selected.value = type
			val undo = checkNotNull(shortcut.hideShortcut(selected))
			assertFalse(checkNotNull(shortcut.value).visible)
			undo()
			assertTrue(shortcut.value === visit)
			val late = checkNotNull(shortcut.hideShortcut(selected))
			undo()
			assertFalse(checkNotNull(shortcut.value).visible)
			shortcut.value = null
			late()
			assertEquals(null, shortcut.value)
			shortcut.value = LocalShortcut(type)
			checkNotNull(shortcut.hideShortcut(selected))
			late()
			assertFalse(checkNotNull(shortcut.value).visible)
		}
	}

	@Test fun undoWhileViewingTheOtherTypeCannotRevealLocalOnReturn() {
		for (type in FavouriteContentType.entries) {
			val selected = MutableStateFlow(type)
			val shortcut = MutableStateFlow<LocalShortcut?>(LocalShortcut(type))
			val undo = checkNotNull(shortcut.hideShortcut(selected))
			selected.value = FavouriteContentType.entries.single { it != type }
			undo()
			selected.value = type
			assertFalse(checkNotNull(shortcut.value).visible)
		}
	}

	@Test fun localShortcutRestoresOnNovelAfterDelayedTabs() {
		val local = org.koitharu.kotatsu.favourites.domain.LOCAL_FAVOURITES_CATEGORY_ID
		val pending = PendingCategoryRestore(novel, setA, local)
		val delayed = resolveCategoryRestore(pending, tabs(setA, 1L))
		assertTrue(delayed is CategoryRestoreDecision.KeepPendingOnFallback)
		assertEquals(
			CategoryRestoreDecision.Restore(1),
			resolveCategoryRestore((delayed as CategoryRestoreDecision.KeepPendingOnFallback).pending, tabs(setA, 1L, local)),
		)
	}


	private val novel = FavouriteContentType.NOVEL
	private val setA = 1L
	private val setB = 2L
	private val remembered = 42L

	private fun tabs(setId: Long, vararg categoryIds: Long) = FavouriteTabs(
		type = novel,
		setId = setId,
		items = categoryIds.map { FavouriteTabModel(id = it, title = null, count = 1) },
	)

	@Test
	fun `stale tabs from the previous Set do not consume the restore`() {
		// Novel category 42 is open in Set A; the user switches to Set B, which has
		// only the system shelves (0 = All favourites, negative ids = shelves).
		var memory = remembered
		var pending: PendingCategoryRestore? = PendingCategoryRestore(novel, setB, memory)

		// A late count emission from Set A commits first and contains category 42.
		// It must not complete the restore: Set B has not committed yet.
		assertEquals(
			CategoryRestoreDecision.KeepPending,
			resolveCategoryRestore(pending, tabs(setA, 0L, -1L, -2L, remembered)),
		)

		// Set B commits without category 42: fall back visually, keep both the
		// pending restore and the remembered category.
		val fallback = resolveCategoryRestore(pending, tabs(setB, 0L, -1L, -2L))
		assertTrue(fallback is CategoryRestoreDecision.KeepPendingOnFallback)
		pending = (fallback as CategoryRestoreDecision.KeepPendingOnFallback).pending
		assertEquals(remembered, pending.categoryId)
		assertEquals(remembered, memory)

		// Returning to Set A starts a fresh restore from the preserved memory and
		// lands back on category 42.
		pending = PendingCategoryRestore(novel, setA, memory)
		assertEquals(
			CategoryRestoreDecision.Restore(3),
			resolveCategoryRestore(pending, tabs(setA, 0L, -1L, -2L, remembered)),
		)
		memory = remembered
		assertEquals(remembered, memory)
	}

	@Test
	fun `intermediate tabs with the new type and previous Set keep the restore pending`() {
		// Type and Set change together: the intermediate list already has the new
		// type but still belongs to the previous Set and lacks the category.
		val pending = PendingCategoryRestore(novel, setB, remembered)
		assertEquals(
			CategoryRestoreDecision.KeepPending,
			resolveCategoryRestore(pending, tabs(setA, 0L, -1L, -2L)),
		)
		assertEquals(
			CategoryRestoreDecision.Restore(3),
			resolveCategoryRestore(pending, tabs(setB, 0L, -1L, -2L, remembered)),
		)
	}

	@Test
	fun `pending bound to the previous Set follows the active Set change`() {
		// Combined content-type and Set change: the type observer binds the
		// restore to the previous Set before the active-Set selection
		// propagates, and the previous Set's tabs commit without the category.
		val boundToPrevious = PendingCategoryRestore(novel, setA, remembered)
		val fallback = resolveCategoryRestore(boundToPrevious, tabs(setA, 0L, -1L, -2L))
		assertTrue(fallback is CategoryRestoreDecision.KeepPendingOnFallback)
		val retained = (fallback as CategoryRestoreDecision.KeepPendingOnFallback).pending
		assertTrue(retained.targetCommitted)
		// The target Set's tabs commit while the restore is still bound to the
		// previous Set: without following the active Set they are rejected
		// forever, leaving the pager on All favourites with the memory intact.
		assertEquals(
			CategoryRestoreDecision.KeepPending,
			resolveCategoryRestore(retained, tabs(setB, 0L, -1L, -2L, remembered)),
		)
		// The active Set changes to the target: the restore follows it, the
		// fallback marker resets, and the already-committed target tabs (or
		// their next emission) restore the remembered category.
		val retargeted = retained.retargetedTo(setB)
		assertEquals(setB, retargeted.setId)
		assertFalse(retargeted.targetCommitted)
		assertEquals(remembered, retargeted.categoryId)
		assertEquals(
			CategoryRestoreDecision.Restore(3),
			resolveCategoryRestore(retargeted, tabs(setB, 0L, -1L, -2L, remembered)),
		)
		// A restore already bound to its target is untouched by retargeting,
		// so late tabs from the Set being left still cannot consume it.
		val bound = PendingCategoryRestore(novel, setB, remembered, targetCommitted = true)
		assertEquals(bound, bound.retargetedTo(setB))
		assertEquals(
			CategoryRestoreDecision.KeepPending,
			resolveCategoryRestore(bound, tabs(setA, 0L, -1L, -2L, remembered)),
		)
	}

	@Test
	fun `manual selection on the fallback page cancels the retained restore`() {
		val retained = PendingCategoryRestore(novel, setB, remembered, targetCommitted = true)
		assertTrue(retained.isCancelledByPageSelection(programmatic = false))
		// Restore, clamp and removed-category fallback selections never cancel.
		assertFalse(retained.isCancelledByPageSelection(programmatic = true))
		// Selections before the target Set commits are part of the switch itself.
		assertFalse(
			PendingCategoryRestore(novel, setB, remembered)
				.isCancelledByPageSelection(programmatic = false),
		)
		assertFalse((null as PendingCategoryRestore?).isCancelledByPageSelection(programmatic = false))
	}

	@Test
	fun `without a pending restore the current category is remembered`() {
		assertEquals(
			CategoryRestoreDecision.RememberCurrent,
			resolveCategoryRestore(null, tabs(setA, 0L, remembered)),
		)
	}
}
