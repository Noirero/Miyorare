package org.koitharu.kotatsu.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailsEntryTimingTest {
	@Test fun onlyConfirmedPublicMatchingContentCanPublish() {
		fun canExport(normal: Boolean = true, classified: Boolean = true, matching: Boolean = true,
			safe: Boolean = true, incognito: Boolean = false, secure: Boolean = false) =
			DetailsEntryTiming.canExport(normal, classified, matching, safe, incognito, secure)
		assertTrue(canExport())
		assertFalse(canExport(normal = false))
		assertFalse(canExport(classified = false))
		assertFalse(canExport(matching = false))
		assertFalse(canExport(safe = false))
		assertFalse(canExport(incognito = true))
		assertFalse(canExport(secure = true))
	}

	@Test fun distinguishesGateFromCompositionAndProtectedDrawWithoutPublishingEarly() {
		var now = 20_000_000L
		val timing = DetailsEntryTiming("recording", 0L) { now }
		now = 50_000_000L
		timing.activityReady()
		now = 70_000_000L
		timing.composition(true, false, false, false)
		now = 71_000_000L
		val query = requireNotNull(timing.beginMembershipLookup(42L))
		now = 85_000_000L
		assertNull(timing.preDraw(false))
		now = 120_000_000L
		timing.composition(true, true, false, false)
		now = 125_000_000L
		timing.finishMembershipLookup(query)
		now = 130_000_000L
		assertNull(timing.preDraw(false, subject = 42L, sourceReady = true))
		now = 180_000_000L
		timing.composition(true, true, true, true, detailsLoaded = true)
		now = 200_000_000L
		assertNull(timing.preDraw(false))
		now = 230_000_000L
		val sample = requireNotNull(timing.preDraw(true, subject = 42L))
		assertEquals(DetailsEntryTiming.Sample(20, 50, 70, 70, 180, 120, 180, 70, 180,
			85, 200, 230, -1, 130, 85, 130, 130, 71, 125, 1), sample)
		assertEquals("v=2 act=20 ready=50 cmp=70 data=70 loaded=180 style=120 mem=180 gate=70 " +
			"content=180 draw=85 cdraw=200 pdraw=230 dwait=-1 gwait=130 swait=85 mwait=130 " +
			"rwait=130 qstart=71 qend=125 qcount=1", sample.fields())
		assertNull(timing.preDraw(true))
		assertNull(timing.beginMembershipLookup(42L))
	}

	@Test fun noContentOrExpiredEntryCannotPublish() {
		var now = 0L
		val timing = DetailsEntryTiming("recording", 0L) { now }
		timing.composition(false, true, false, false)
		assertNull(timing.preDraw(true))
		now = 10_001_000_000L
		timing.composition(true, true, true, true)
		assertTrue(timing.expired())
		assertNull(timing.preDraw(true))
		assertNull(timing.beginMembershipLookup(42L))
	}

	@Test fun distinguishesDataWaitFromGateThatNeverReachesPreDraw() {
		var now = 0L
		val timing = DetailsEntryTiming("recording", 0L) { now }
		timing.composition(false, true, false, false)
		now = 40_000_000L
		assertNull(timing.preDraw(false))
		now = 50_000_000L
		timing.composition(true, true, false, false, detailsLoaded = true)
		now = 55_000_000L
		timing.composition(true, true, true, true, detailsLoaded = true)
		now = 60_000_000L
		val sample = requireNotNull(timing.preDraw(true))
		assertEquals(40L, sample.dataWaitDrawMs)
		assertEquals(50L, sample.gateMs)
		assertEquals(-1L, sample.gateWaitDrawMs)
		assertEquals(-1L, sample.membershipWaitDrawMs)
		assertEquals(50L, sample.loadedMs)
		assertEquals(60L, sample.contentDrawMs)
	}

	@Test fun separatesStyleOnlyAndMembershipOnlyWaits() {
		var now = 0L
		val timing = DetailsEntryTiming("recording", 0L) { now }
		timing.composition(true, false, true, false)
		now = 10_000_000L
		assertNull(timing.preDraw(false))
		now = 20_000_000L
		timing.composition(true, true, false, false)
		now = 30_000_000L
		assertNull(timing.preDraw(false))
		now = 40_000_000L
		timing.composition(true, true, true, true)
		val sample = requireNotNull(timing.preDraw(true))
		assertEquals(10L, sample.styleWaitDrawMs)
		assertEquals(30L, sample.membershipWaitDrawMs)
		assertEquals(30L, sample.gateWaitDrawMs)
		assertEquals(-1L, sample.readyWaitDrawMs)
	}

	@Test fun latestMatchingLookupOnlyAndRetiredCompletionCannotOverwriteIt() {
		var now = 0L
		val timing = DetailsEntryTiming("recording", 0L) { now }
		val first = requireNotNull(timing.beginMembershipLookup(42L))
		now = 10_000_000L
		val second = requireNotNull(timing.beginMembershipLookup(42L))
		now = 20_000_000L
		timing.finishMembershipLookup(second)
		now = 30_000_000L
		timing.finishMembershipLookup(first)
		timing.composition(true, true, true, true)
		val sample = requireNotNull(timing.preDraw(true, subject = 42L))
		assertEquals(2, sample.lookupCount)
		assertEquals(10L, sample.lookupStartMs)
		assertEquals(20L, sample.lookupEndMs)

		val other = DetailsEntryTiming("recording", 0L) { now }
		val old = requireNotNull(other.beginMembershipLookup(41L))
		val latest = requireNotNull(other.beginMembershipLookup(42L))
		other.finishMembershipLookup(latest)
		other.finishMembershipLookup(old)
		other.composition(true, true, true, true)
		val mismatched = requireNotNull(other.preDraw(true, subject = 41L))
		assertEquals(0, mismatched.lookupCount)
		assertEquals(-1L, mismatched.lookupStartMs)
		assertEquals(-1L, mismatched.lookupEndMs)
	}

	@Test fun closingEntryDiscardsLookupAndPreventsLatePublication() {
		val timing = DetailsEntryTiming("recording", 0L) { 1_000_000L }
		val query = requireNotNull(timing.beginMembershipLookup(42L))
		timing.close()
		Thread { timing.finishMembershipLookup(query) }.apply { start(); join() }
		timing.composition(true, true, true, true)
		assertNull(timing.beginMembershipLookup(42L))
		assertNull(timing.preDraw(true, subject = 42L))
	}

	@Test fun pendingLookupAndMaximumSampleFitExistingExportLimit() {
		val timing = DetailsEntryTiming("recording", 0L) { 10_000_000_000L }
		repeat(10_001) { assertTrue(timing.beginMembershipLookup(42L) != null) }
		timing.composition(true, true, true, true)
		val pending = requireNotNull(timing.preDraw(true, subject = 42L))
		assertEquals(9_999, pending.lookupCount)
		assertEquals(10_000L, pending.lookupStartMs)
		assertEquals(-1L, pending.lookupEndMs)

		val max = DetailsEntryTiming.Sample(10_000, 10_000, 10_000, 10_000, 10_000, 10_000,
			10_000, 10_000, 10_000, 10_000, 10_000, 10_000, 10_000, 10_000, 10_000,
			10_000, 10_000, 10_000, 10_000, 9_999)
		assertTrue(max.fields().length <= 240)
		assertEquals(21, max.fields().split(' ').size)
		assertTrue(max.fields().split(' ').all { it.substringAfter('=').toLongOrNull() != null })
	}
}
