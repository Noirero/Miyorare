package org.koitharu.kotatsu.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MekarBloomTest {
	@Test fun petalsOnlyGrowUntilTheirBounceAndNeverFadeOut() {
		val bloom = MekarBloom()
		for (i in 0 until 10) {
			var alpha = 0
			var scale = 0f
			for (ms in 0..954) {
				bloom.sample(i, ms)
				assertTrue(bloom.alpha >= alpha)
				assertTrue(bloom.scale >= minOf(1f, scale))
				assertTrue(bloom.scale <= 1.036f)
				alpha = bloom.alpha
				scale = bloom.scale
			}
		}
	}

	@Test fun visibleFlowerSpans32PercentOfWindowWidth() {
		for ((width, height) in listOf(896 to 2000, 1080 to 2400, 1600 to 2560, 2400 to 1080)) {
			val scale = MekarBloom.scaleForWindow(width, height)
			assertEquals(width * .32f, 492f * scale, .01f)
		}
	}

	@Test fun shortWindowsHaveRoomForThePetalBounce() {
		val scale = MekarBloom.scaleForWindow(1800, 400)
		assertTrue(scale > 0f && 512f * scale * 1.035f < 400f)
	}

	@Test fun frontPetalsOpenFirstAndAllPetalsSettleAtTheOriginalSize() {
		val bloom = MekarBloom()
		for (i in 0 until 10) {
			bloom.sample(i, 0)
			assertEquals(0, bloom.alpha)
			bloom.sample(i, 108)
			assertEquals(i >= 5, bloom.alpha > 0)
			bloom.sample(i, 594)
			assertEquals(255, bloom.alpha)
			if (i >= 5) assertTrue(bloom.scale > 1f)
			bloom.sample(i, 954)
			assertEquals(1f, bloom.scale, .0001f)
			assertEquals(0f, bloom.rotation, .0001f)
			assertEquals(255, bloom.alpha)
		}
	}
}
