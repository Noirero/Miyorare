package org.koitharu.kotatsu.core.ui

import kotlin.math.roundToInt

/** Shared centre and crop offsets on the original 512 px flower, back petals first. */
internal class MekarBloom {
	var scale = 0f
		private set
	var rotation = 0f
		private set
	var alpha = 0
		private set

	// Fold the open Android icon into the bloom without an empty first frame.
	fun sampleLaunch(index: Int, elapsed: Int) {
		sample(index, elapsed)
		if (elapsed < 220) {
			val fold = smooth(elapsed / 220f)
			scale = 1f + (scale - 1f) * fold
			rotation *= fold
			alpha = 255 - ((255 - alpha) * fold).roundToInt()
		}
	}

	fun sample(index: Int, elapsed: Int) {
		val age = elapsed - delays[index]
		val back = index < 5
		val opening = if (back) 485 else 515
		val open = smooth(age / opening.toFloat())
		val settle = smooth((age - opening) / 263f)
		val start = if (back) .12f else .23f
		scale = start + (1f - start) * open + .035f * (open - settle)
		rotation = (if (back) -18f else 15f) * (1f - open) - 1.6f * (open - settle)
		alpha = (255f * smooth(age / (if (back) 196f else 142f))).roundToInt()
	}

	private fun smooth(value: Float): Float {
		val t = value.coerceIn(0f, 1f)
		return t * t * (3f - 2f * t)
	}

	companion object {
		// Keep the flower opaque through the bounce, then reveal the app.
		fun opacity(progress: Float): Float = ((1f - progress) / .24f).coerceIn(0f, 1f)

		// The settled artwork spans x = [10, 502) on the 512 px canvas.
		// Leave room for the bounce in unusually short split-screen windows.
		fun scaleForWindow(width: Int, height: Int): Float =
			minOf(width * .32f, height * .85f) / 492f

		val x = intArrayOf(309, 344, 203, 10, 97, 196, 266, 259, 97, 10)
		val y = intArrayOf(44, 260, 351, 260, 44, 0, 150, 262, 264, 150)
		private val delays = intArrayOf(144, 170, 206, 188, 158, 0, 28, 64, 84, 43)
	}
}
