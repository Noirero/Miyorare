package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

class FavouriteTitleMotionTest {
	@Test
	fun onlyEnteringFromAnotherCommittedTabRearmsTheTitle() {
		val visit = FavouriteTitleVisit()
		fun play() = visit.consume(FavouriteSpace.NORMAL, modern = true, visible = true)
		check(!play()) // a drag preview never commits
		check(visit.commit(favourites = true)) // cold start in Favourites
		check(!visit.commit(favourites = true)) // duplicate before first draw
		check(play())
		check(!play())
		check(!visit.commit(favourites = true)) // selection sync or repeated tap
		check(!play())
		check(!visit.commit(favourites = false))
		check(!play())
		check(visit.commit(favourites = true))
		check(play())
		check(!play())
	}

	@Test
	fun rotationInterruptedEntryAndHiddenHeadingCannotReplay() {
		val visit = FavouriteTitleVisit()
		check(!visit.commit(favourites = true, restored = true))
		check(!visit.consume(FavouriteSpace.NORMAL, true, true))
		visit.commit(false)
		visit.commit(true)
		visit.commit(false) // left before the transition settled
		check(!visit.consume(FavouriteSpace.NORMAL, true, true))
		visit.commit(true)
		check(!visit.consume(FavouriteSpace.NORMAL, modern = true, visible = false))
		check(!visit.consume(FavouriteSpace.NORMAL, modern = true, visible = true))
	}

	@Test
	fun privateAndClassicCannotStartAnEffect() {
		for (space in FavouriteSpace.entries) {
			for (modern in listOf(false, true)) {
				val visit = FavouriteTitleVisit()
				check(visit.commit(true))
				check(visit.consume(space, modern, visible = true) == (space == FavouriteSpace.NORMAL && modern))
				check(!visit.consume(FavouriteSpace.NORMAL, true, true))
			}
		}
	}

	@Test
	fun missingPreferenceDefaultsToShineButOffUnknownAndReducedMotionStayStill() {
		val shine = FavouriteTitleMotion.SHINE_HEART
		check(FavouriteTitleMotion.resolve(null) == shine)
		check(FavouriteTitleMotion.resolve("01") == shine)
		check(shine.canPlay(animationsEnabled = true))
		check(!shine.canPlay(animationsEnabled = false))
		for (id in listOf("off", "", "unknown")) {
			val option = FavouriteTitleMotion.resolve(id)
			check(option == FavouriteTitleMotion.OFF)
			check(!option.canPlay(true))
			check(!option.canPlay(false))
		}
	}

	@Test
	fun repeatIsOptInAndNeverReplacesPrivateOrClassic() {
		for (space in FavouriteSpace.entries) {
			for (modern in listOf(false, true)) {
				check(!FavouriteTitleLoop.requested(false, space, modern))
				check(FavouriteTitleLoop.requested(true, space, modern) == (space == FavouriteSpace.NORMAL && modern))
			}
		}
		val visit = FavouriteTitleVisit()
		repeat(2) {
			check(visit.commit(true))
			check(visit.consume(FavouriteSpace.NORMAL, true, true))
			check(!visit.consume(FavouriteSpace.NORMAL, true, true))
			visit.commit(false)
		}
	}

	@Test
	fun repeatWaitsFiveSecondsAfterEachActualCompletion() = runTest {
		val starts = mutableListOf<Long>()
		val loop = FavouriteTitleLoop(this, { true }) {
			starts += testScheduler.currentTime
			delay(if (starts.size == 1) 1_300L else 640L)
			true
		}
		repeat(20) { loop.sync() }
		advanceTimeBy(6_299)
		runCurrent()
		check(starts == listOf(0L))
		advanceTimeBy(1)
		runCurrent()
		check(starts == listOf(0L, 6_300L))
		advanceTimeBy(5_640)
		runCurrent()
		check(starts == listOf(0L, 6_300L, 11_940L))
		loop.stop()
	}

	@Test
	fun hiddenTitleOrInactiveTabCancelsBothPlaybackAndWaitWithoutBacklog() = runTest {
		var active = true
		var visible = true
		var playing = false
		var starts = 0
		val loop = FavouriteTitleLoop(this, { active && visible }) {
			check(!playing)
			starts++
			playing = true
			try {
				delay(800)
				true
			} finally {
				playing = false
			}
		}
		fun draw() {
			repeat(4) { loop.sync() }
			runCurrent()
		}
		draw()
		check(playing && starts == 1)
		advanceTimeBy(400)
		visible = false
		draw()
		check(!playing)
		advanceTimeBy(20_000)
		visible = true
		draw()
		check(playing && starts == 2)
		advanceTimeBy(1_000)
		check(!playing)
		active = false
		draw()
		advanceTimeBy(20_000)
		check(starts == 2)
		active = true
		draw()
		check(playing && starts == 3)
		advanceTimeBy(5_799)
		draw()
		check(!playing && starts == 3)
		loop.stop()
		advanceTimeBy(10_000)
		check(starts == 3)
	}

	@Test
	fun offAndReducedMotionCannotStartOrResumeAWaitingLoop() = runTest {
		var motion = FavouriteTitleMotion.OFF
		var animationsEnabled = true
		var starts = 0
		val loop = FavouriteTitleLoop(this, { motion.canPlay(animationsEnabled) }) {
			starts++
			true
		}
		loop.sync()
		advanceTimeBy(10_000)
		motion = FavouriteTitleMotion.SHINE_HEART
		animationsEnabled = false
		loop.sync()
		advanceTimeBy(10_000)
		check(starts == 0)
		animationsEnabled = true
		loop.sync()
		runCurrent()
		check(starts == 1)
		animationsEnabled = false // also recheck when the delay expires without a redraw
		advanceTimeBy(10_000)
		check(starts == 1)
		loop.stop()
	}

	@Test
	fun singlePulseOverlapsTheSweepAndEndsAtRest() {
		check(FavouriteTitleMotion.SHINE_HEART.durationMs == 800L)
		check(ShineHeart.sweep(0f) == 0f)
		check(ShineHeart.sweep(300f) == 0.5f)
		check(ShineHeart.sweep(599f) < 1f)
		check(ShineHeart.sweep(600f) == 1f)
		check(ShineHeart.sweep(800f) == 1f)
		fun scale(ms: Int) = ShineHeart.scale(ShineHeart.pulse(ms.toFloat()))
		check((0..420).all { scale(it) == 1f })
		check((421..610).all { scale(it) > scale(it - 1) })
		check(kotlin.math.abs(scale(610) - 1.31f) < 0.0001f)
		check((611..800).all { scale(it) < scale(it - 1) })
		check(scale(800) == 1f && scale(801) == 1f)
	}

	@Test
	fun everyChoiceHasStableStorageAndRespectsReducedMotion() {
		val ids = listOf("01", "02", "03", "04", "05", "06", "07", "08", "09", "10", "off")
		val times = listOf(800L, 640L, 870L, 970L, 790L, 800L, 870L, 1080L, 1100L, 850L, 0L)
		check(FavouriteTitleMotion.entries.map { it.id } == ids)
		for ((i, choice) in FavouriteTitleMotion.entries.withIndex()) {
			check(FavouriteTitleMotion.resolve(ids[i]) == choice)
			check(choice.durationMs == times[i])
			check(!choice.canPlay(false))
			check(choice.canPlay(true) == (i != ids.lastIndex))
			check(choice.keepsUnderline == (choice.id == "04"))
		}
	}

	@Test
	fun underlineKeepsItsEndpointWhileTheHeartAndTitleReturnTogether() = with(TitleTiming) {
		check(approach(0f) == 0f && approach(170f) == 1f)
		check(line(170f) == 0f && line(440f) == 0.75f && line(710f) == 1f)
		check(kotlin.math.abs(underlineScale(170f) - 0.41f) < 0.0001f)
		check(underlineScale(170f) == underlineScale(710f))
		check(underlineOffset(440f) == 0.03f && underlineOffset(710f) == 0.04f)
		check(home(840f) == 0.5f && underlineOffset(840f) == 0.02f)
		check(line(970f) == 1f && underlineOffset(970f) == 0f && underlineScale(970f) == 1f)
	}

	@Test
	fun twoPulsesAndRingsHaveIndependentEndsAndTheRibbonRebounds() = with(TitleTiming) {
		check(ripple(35f) == 0f && ripple(162.5f) == 1f && ripple(290f) == 0f)
		check(ripple(340f) == 0f && ripple(467.5f) == 0.82f && ripple(595f) == 0f)
		check(ring(35f, 35) == 0f && ring(565f, 35) == 1f)
		check(ring(595f, 340) in 0.48f..0.49f && ring(870f, 340) == 1f)
		check(ringRadius(0f) == 0.48f && kotlin.math.abs(ringRadius(1f) - 1.41f) < 0.0001f)
		check(drop(25f) == 0f && drop(355f) == 1f)
		check(tilt(205f) == 0f && tilt(370f) == 2.7f && tilt(657.5f) == -2.05f)
		check(morph(420f) == 0f && morph(850f) == 1f && tilt(850f) == 0f)
	}

	@Test
	fun wavePreservesVisualOrderAndFinishesForShortAndLongTitles() = with(TitleTiming) {
		check(wave(35f, 0, 10) == 0f && wave(215f, 0, 10) == 0.23f)
		check(wave(80f, 1, 10) == 0f && wave(260f, 1, 10) == 0.23f)
		check(wave(440f, 9, 10) == 0f && wave(620f, 9, 10) == 0.23f)
		for (count in listOf(1, 7, 10, 12, 20)) {
			val starts = (0 until count).map { i ->
				check(wave(800f, i, count) == 0f)
				(0..800).first { wave(it.toFloat(), i, count) > 0f }
			}
			check(starts == starts.sorted())
		}
	}

	@Test
	fun glitchTraceCurtainPaperAndInkRespectPhaseLimits() = with(TitleTiming) {
		check(glitch(470f) == 0f && glitch(555f) == 0.04f && glitch(640f) == 0f)
		check(trace(30f) == 0f && trace(680f) == 1f && traceGlow(870f) == 0f)
		check(traceLift(380f) == 0.22f && traceLift(730f) == 0f)
		check(curtainOpacity(0f) == 0f && curtainOpacity(65f) == 1f && curtainOpacity(790f) == 0f)
		check(curtain(65f) == 0f && curtain(765f) == 1f)
		check(paperIn(10f) == 0f && paperIn(240f) == 1f)
		check(turn(290f) == 0f && turn(685f) == 0.5f && turn(1080f) == 1f)
		check(ink(20f) == 0f && ink(580f) == 1f)
		check(inkOpacity(630f) == 1f && inkOpacity(1100f) == 0f)
	}
}
