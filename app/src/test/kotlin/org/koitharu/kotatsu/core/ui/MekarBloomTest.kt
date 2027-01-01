package org.koitharu.kotatsu.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MekarBloomTest {
	@Test fun warmLaunchRedirectsAndOtherInitialTabsHaveNoWait() {
		assertEquals(null, MekarHandoff.forLaunch(false, true, true))
		assertEquals(null, MekarHandoff.forLaunch(true, false, true))
		assertEquals(null, MekarHandoff.forLaunch(true, true, false))
		assertTrue(checkNotNull(MekarHandoff.forLaunch(true, true, true)).waiting)
	}

	@Test fun earlyPageStillWaitsForTheWallpaperAfterBloom() {
		val gate = MekarHandoff()
		gate.start(100L)
		gate.bind { true }
		assertFalse(gate.canReveal(1_054L, wallpaperReady = false))
		assertTrue(gate.canReveal(1_055L, wallpaperReady = true))
	}

	@Test fun onlyTheInitialDestinationCanReleaseTheWait() {
		val gate = MekarHandoff()
		var ready = false
		gate.start(400L)
		assertFalse(gate.canReveal(1_500L, true))
		gate.bind { ready }
		gate.bind { true }
		assertFalse(gate.canReveal(1_600L, true))
		ready = true
		assertTrue(gate.canReveal(3_399L, true))
	}

	@Test fun deadlineIncludesTheBloomAndDoesNotRestartOnLaterFrames() {
		val gate = MekarHandoff()
		assertEquals(3_000L, gate.start(800L))
		assertEquals(2_046L, gate.start(1_754L))
		gate.bind { false }
		assertFalse(gate.canReveal(3_799L, true))
		assertTrue(gate.canReveal(3_800L, false))
	}

	@Test fun cancellationCannotArmAnotherPageOrARecreatedWindow() {
		val first = MekarHandoff()
		first.bind { error("stale page") }
		first.cancelWait()
		first.cancelWait()
		first.bind { false }
		assertFalse(first.waiting)
		assertFalse(first.canReveal(4_000L, false))
		assertTrue(first.canReveal(4_000L, true))
		val recreated = MekarHandoff()
		recreated.start(5_000L)
		assertFalse(recreated.canReveal(5_900L, true))
		recreated.bind { error("view destroyed") }
		assertTrue(recreated.canReveal(6_000L, true))
	}

	@Test fun flowerDisappearsBeforeThePageShowsThrough() {
		var lastFlower = 1f
		var lastOverlay = 1f
		for (step in 0..1000) {
			val progress = step / 1000f
			val flower = MekarExit.flowerAlpha(progress)
			val overlay = MekarExit.overlayAlpha(progress)
			assertTrue(flower in 0f..lastFlower)
			assertTrue(overlay in 0f..lastOverlay)
			assertTrue("Overlap at $progress", flower == 0f || overlay == 1f)
			lastFlower = flower
			lastOverlay = overlay
		}
		assertEquals(1f, MekarExit.flowerAlpha(0f), 0f)
		assertEquals(0f, lastOverlay, 0f)
		assertEquals(.5f, MekarExit.flowerAlpha(.2f), .001f)
		assertEquals(.5f, MekarExit.overlayAlpha(.7f), .001f)
	}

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
