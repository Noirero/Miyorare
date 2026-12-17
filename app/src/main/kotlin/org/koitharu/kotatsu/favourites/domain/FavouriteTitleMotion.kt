package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import kotlin.math.PI
import kotlin.math.sin

/** Stored IDs are independent of display order. Absence and an unsupported ID are distinct. */
internal enum class FavouriteTitleMotion(val id: String, val durationMs: Long) {
	SHINE_HEART("01", 800L),
	SHINE_GLITCH("02", 640L),
	HEART_TRACE("03", 870L),
	UNDERLINE("04", 970L),
	CURTAIN("05", 790L),
	WAVE("06", 800L),
	RIPPLE("07", 870L),
	PAGE_TURN("08", 1080L),
	INK("09", 1100L),
	RIBBON("10", 850L),
	OFF("off", 0L);

	val keepsUnderline: Boolean get() = this == UNDERLINE

	fun canPlay(animationsEnabled: Boolean) = animationsEnabled && this != OFF

	companion object {
		const val KEY = "favourites_title_animation"
		const val REPEAT_KEY = "favourites_title_repeat"
		val default = SHINE_HEART

		fun resolve(id: String?): FavouriteTitleMotion =
			if (id == null) default else entries.firstOrNull { it.id == id } ?: OFF
	}
}

/** Only the main navigation commit (including initial selection) can start a visit. */
internal class FavouriteTitleVisit {
	private var active = false
	private var pending = false

	fun commit(favourites: Boolean, restored: Boolean = false): Boolean {
		val entering = favourites && !active && !restored
		if (!favourites || entering) pending = entering
		active = favourites
		return entering
	}

	fun consume(space: FavouriteSpace, modern: Boolean, visible: Boolean): Boolean {
		if (!pending) return false
		pending = false
		return space == FavouriteSpace.NORMAL && modern && visible
	}
}

/** One job owns both the current animation and the quiet interval after its actual end. */
internal class FavouriteTitleLoop(
	private val scope: CoroutineScope,
	private val eligible: () -> Boolean,
	private val playOnce: suspend () -> Boolean,
) {
	private var job: Job? = null

	fun sync() {
		if (!eligible()) {
			stop()
		} else if (job?.isActive != true) {
			job = scope.launch {
				while (eligible() && playOnce()) delay(5_000L)
			}
		}
	}

	fun stop() {
		job?.cancel()
		job = null
	}

	companion object {
		fun requested(enabled: Boolean, space: FavouriteSpace, modern: Boolean) =
			enabled && space == FavouriteSpace.NORMAL && modern
	}
}

/** Both curves sample the same linear clock. No per-frame objects or extra system time scaling. */
internal object ShineHeart {
	fun sweep(ms: Float) = (ms / 600f).coerceIn(0f, 1f)

	fun pulse(ms: Float): Float {
		if (ms <= 420f || ms >= 800f) return 0f
		return sin(PI * (ms - 420f) / 380.0).toFloat()
	}

	fun scale(pulse: Float) = 1f + 0.31f * pulse
}

/** Milliseconds at normal speed. Phase endpoints clamp so the final frame is deterministic. */
internal object TitleTiming {
	fun phase(ms: Float, start: Int, end: Int) = ((ms - start) / (end - start)).coerceIn(0f, 1f)
	fun easeOut(p: Float) = p * (2f - p)
	fun smooth(p: Float) = p * p * (3f - 2f * p)
	fun arch(p: Float) = if (p <= 0f || p >= 1f) 0f else sin(PI * p).toFloat()

	fun glitch(ms: Float): Float {
		val p = phase(ms, 470, 640)
		return 0.04f * sin(5 * PI * p).toFloat() * arch(p)
	}

	fun trace(ms: Float) = phase(ms, 30, 680)
	fun traceLift(ms: Float) = 0.22f * arch(phase(ms, 30, 730))
	fun traceGlow(ms: Float) = 1f - phase(ms, 680, 870)

	fun approach(ms: Float) = smooth(phase(ms, 0, 170))
	fun line(ms: Float) = easeOut(phase(ms, 170, 710))
	fun home(ms: Float) = smooth(phase(ms, 710, 970))
	fun underlineScale(ms: Float) = 1f - 0.59f * (approach(ms) - home(ms))
	fun underlineOffset(ms: Float) = 0.04f * line(ms) * (1f - home(ms))

	fun curtain(ms: Float) = phase(ms, 65, 765)
	fun curtainOpacity(ms: Float) = phase(ms, 0, 65) * (1f - phase(ms, 765, 790))

	// Ten 45 ms beats fit before 800 ms. Longer translations share beats between
	// adjacent visual clusters, retaining the 360 ms duration of each lift.
	fun wave(ms: Float, index: Int, count: Int): Float {
		val beat = if (count <= 10) index else index * 9 / (count - 1)
		val start = 35 + 45 * beat
		return 0.23f * arch(phase(ms, start, start + 360))
	}

	fun ripple(ms: Float) = arch(phase(ms, 35, 290)) + 0.82f * arch(phase(ms, 340, 595))
	fun ring(ms: Float, start: Int) = phase(ms, start, start + 530)
	fun ringRadius(progress: Float) = 0.48f + 0.93f * progress

	fun paperIn(ms: Float) = phase(ms, 10, 240)
	fun turn(ms: Float) = smooth(phase(ms, 290, 1080))
	fun ink(ms: Float) = easeOut(phase(ms, 20, 580))
	fun inkOpacity(ms: Float) = 1f - phase(ms, 630, 1100)

	fun drop(ms: Float) = easeOut(phase(ms, 25, 355))
	fun morph(ms: Float) = smooth(phase(ms, 420, 850))
	fun tilt(ms: Float) = 2.7f * arch(phase(ms, 205, 535)) - 2.05f * arch(phase(ms, 465, 850))
}
