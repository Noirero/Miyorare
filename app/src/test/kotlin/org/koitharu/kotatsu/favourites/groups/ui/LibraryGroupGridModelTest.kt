package org.koitharu.kotatsu.favourites.groups.ui

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import kotlin.math.roundToInt

class LibraryGroupGridModelTest {
	private val item = LibraryGroupGridModel(LibraryGroup(1, "Group", null, emptyList(), 0))

	@Test fun sizeAndSpacingRebindWithoutReplacingTheGroup() {
		for (changed in listOf(item.copy(gridSize = 50), item.copy(increasedSpacing = true),
			item.copy(titleOverCover = false), item.copy(coverOnly = true))) {
			assertTrue(item.areItemsTheSame(changed))
			assertNotEquals(item, changed)
			assertNull(changed.getChangePayload(item))
		}
	}

	@Test fun matchesBookSlotsAcrossSizesAndColumnCounts() {
		for (columns in 2..6) for (percent in 50..150) for (wide in listOf(false, true)) {
			val group = item.copy(gridSize = percent, increasedSpacing = wide)
			val margin = if (wide) 6f else 4f
			assertEquals(margin, group.marginDp, 0f)
			val width = 808 / columns - 2 * (margin * 2).roundToInt()
			assertEquals((width / (0.845f / (percent / 100f))).roundToInt(), (width / group.coverRatio).roundToInt())
		}
	}
}
