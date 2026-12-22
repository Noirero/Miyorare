package org.koitharu.kotatsu.list.ui.adapter

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle as Border

class CardPresentationTest {
	@Test fun animatedStrokeTouchesAllFourSidesAndFollowsTheCoverRadius() {
		for ((width, height) in listOf(288 to 344, 100 to 119, 389 to 460, 110 to 83, 41 to 60)) {
			for (density in listOf(1f, 1.125f, 2f, 2.625f, 3f)) {
				val rim = AnimatedRimGeometry(width, height, density)
				val half = rim.strokeWidth / 2f
				val label = "${width}x$height density=$density"
				assertEquals(label, 2f * minOf(density, minOf(width, height) / 72f), rim.strokeWidth, 0f)
				assertEquals("left $label", 0f, rim.inset - half, 0.0001f)
				assertEquals("top $label", 0f, rim.inset - half, 0.0001f)
				assertEquals("right $label", width.toFloat(), rim.right + half, 0.0001f)
				assertEquals("bottom $label", height.toFloat(), rim.bottom + half, 0.0001f)
				val radius = minOf(14f * density, minOf(width, height) / 2f)
				assertEquals("outer arc $label", radius, rim.radius + half, 0.0001f)
				assertEquals("corner centre $label", radius, rim.inset + rim.radius, 0.0001f)
			}
		}
	}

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
