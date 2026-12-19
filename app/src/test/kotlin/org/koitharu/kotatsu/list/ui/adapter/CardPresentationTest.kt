package org.koitharu.kotatsu.list.ui.adapter

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle as Border

class CardPresentationTest {
	@Test fun opacityIsAnIndependentBoundedPercent() {
		assertEquals("miyorare_favourites_card_border_style", MiyorareAppearance.KEY_FAVOURITES_CARD_BORDER_STYLE)
		assertEquals("miyorare_favourites_title_background_opacity", MiyorareAppearance.KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY)
		assertEquals(50, MiyorareAppearance.DEFAULT_TITLE_OPACITY)
		assertEquals(0, MiyorareAppearance.titleOpacity(Int.MIN_VALUE))
		assertEquals(100, MiyorareAppearance.titleOpacity(Int.MAX_VALUE))
		for (value in 0..100) assertEquals(value, MiyorareAppearance.titleOpacity(value))
	}

	@Test fun onlyFourEffectsKeepTheirOwnReducedPose() {
		val effects = Border.animatedStyles.filter(CoverSpectrum::keepsColour)
		assertEquals(listOf(Border.ROTATING_GRADIENT, Border.PULSE, Border.BREATHING_GRADIENT, Border.COLOR_WAVE), effects)
		assertEquals(6, Border.animatedStyles.count { !CoverSpectrum.keepsColour(it) })
		assertFalse(Border.GRADIENT.animated)
		assertFalse(CoverSpectrum.pastel().contentEquals(CoverSpectrum.vivid()))
		for (spectrum in listOf(CoverSpectrum.pastel(), CoverSpectrum.vivid())) {
			assertEquals(spectrum.first(), spectrum.last())
			assertTrue(spectrum.distinct().size >= 6)
		}
	}

	@Test fun auraCacheSeparatesBooksAndCoverReplacementsAndEvictsByAccess() {
		val cache = ShadowboxAura.Cache()
		val first = ShadowboxAura.Key(1, "original")
		val second = ShadowboxAura.Key(2, "original")
		val replacement = first.copy(url = "replaced")
		cache[first] = 1
		cache[second] = 2
		cache[replacement] = 3
		assertEquals(3, cache.size)
		repeat(125) { cache[ShadowboxAura.Key(it + 3L, "original")] = 4 }
		assertEquals(1, cache.getOrPut(first.copy()) { error("The same cover must reuse its sample") })
		cache[ShadowboxAura.Key(999, "other")] = 5
		assertEquals(128, cache.size)
		assertFalse(cache.containsKey(second))
		assertEquals(1, cache[first])
		assertEquals(3, cache[replacement])
	}
}
