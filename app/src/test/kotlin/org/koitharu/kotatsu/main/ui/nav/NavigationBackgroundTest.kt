package org.koitharu.kotatsu.main.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationBackgroundTest {

	@Test fun transparentModePreservesExistingSurfaceAndGlass() {
		val base = 0x80345678.toInt()
		assertEquals(base, navigationBackgroundColor(base, hasGlass = false, solidBackground = false))
		assertEquals(0x00000000, navigationBackgroundColor(base, hasGlass = true, solidBackground = false))
	}

	@Test fun solidModePreservesThemeRgbAndBlocksBackdropInBothRenderers() {
		for (base in listOf(0x80345678.toInt(), 0x90F0E0D0.toInt(), 0xFF000000.toInt())) {
			val opaque = base or 0xFF000000.toInt()
			assertEquals(opaque, navigationBackgroundColor(base, hasGlass = false, solidBackground = true))
			assertEquals(opaque, navigationBackgroundColor(base, hasGlass = true, solidBackground = true))
		}
	}
}
