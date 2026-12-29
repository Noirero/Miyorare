package org.koitharu.kotatsu.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MekarBloomTest {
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
