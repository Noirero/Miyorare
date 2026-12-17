package org.koitharu.kotatsu.favourites.domain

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
}
