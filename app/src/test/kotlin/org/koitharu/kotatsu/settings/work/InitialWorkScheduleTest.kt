package org.koitharu.kotatsu.settings.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InitialWorkScheduleTest {
	@Test fun freshInstallWaitsForVerifiedCompletionAndSchedulesOnceForBothKeys() {
		var calls = 0
		val work = InitialWorkSchedule { calls++ }
		work.initialize(freshInstall = true) { false }
		work.onboardingChanged(false)
		assertFalse(work.started)
		assertEquals(0, calls)
		work.onboardingChanged(true)
		work.onboardingChanged(true)
		work.initialize(freshInstall = true) { true }
		assertTrue(work.started)
		assertEquals(1, calls)
	}

	@Test fun completedFreshInstallStartsImmediatelyOnNextProcessLaunch() {
		var calls = 0
		InitialWorkSchedule { calls++ }.initialize(freshInstall = true) { true }
		assertEquals(1, calls)
	}

	@Test fun upgradesKeepExistingStartupEvenWithoutAnOnboardingFlag() {
		var calls = 0
		val work = InitialWorkSchedule { calls++ }
		work.initialize(freshInstall = false) { error("Upgrades do not depend on onboarding") }
		work.onboardingChanged(true)
		assertEquals(1, calls)
	}
}
