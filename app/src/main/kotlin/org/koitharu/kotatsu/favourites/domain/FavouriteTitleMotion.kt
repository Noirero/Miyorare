package org.koitharu.kotatsu.favourites.domain

import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import kotlin.math.PI
import kotlin.math.sin

/** Stored IDs are independent of display order. Absence and an unsupported ID are distinct. */
internal enum class FavouriteTitleMotion(val id: String, val durationMs: Long) {
	SHINE_HEART("01", 800L),
	OFF("off", 0L);

	fun canPlay(animationsEnabled: Boolean) = animationsEnabled && this != OFF

	companion object {
		const val KEY = "favourites_title_animation"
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

/** Both curves sample the same linear clock. No per-frame objects or extra system time scaling. */
internal object ShineHeart {
	fun sweep(ms: Float) = (ms / 600f).coerceIn(0f, 1f)

	fun pulse(ms: Float): Float {
		if (ms <= 420f || ms >= 800f) return 0f
		return sin(PI * (ms - 420f) / 380.0).toFloat()
	}

	fun scale(pulse: Float) = 1f + 0.31f * pulse
}
