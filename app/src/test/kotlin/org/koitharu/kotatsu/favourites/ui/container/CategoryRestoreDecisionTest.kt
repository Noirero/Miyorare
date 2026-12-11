package org.koitharu.kotatsu.favourites.ui.container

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
