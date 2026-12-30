package org.koitharu.kotatsu.core.ui

import kotlin.math.roundToInt

/** Reference motion for the system splash. Exported offline by app/src/test/mekar/render.py. */
internal class MekarBloom {
	var scale = 0f
		private set
	var rotation = 0f
		private set
	var alpha = 0
		private set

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
		// The settled artwork spans x = [10, 502) on the 512 px canvas.
		// Leave room for the bounce in unusually short split-screen windows.
		fun scaleForWindow(width: Int, height: Int): Float =
			minOf(width * .32f, height * .85f) / 492f

		val x = intArrayOf(309, 344, 203, 10, 97, 196, 266, 259, 97, 10)
		val y = intArrayOf(44, 260, 351, 260, 44, 0, 150, 262, 264, 150)
		private val delays = intArrayOf(144, 170, 206, 188, 158, 0, 28, 64, 84, 43)

		@JvmStatic fun main(args: Array<String>) {
			val bloom = MekarBloom()
			for (ms in 0..954) for (i in x.indices) {
				bloom.sample(i, ms)
				println("$ms,$i,${x[i]},${y[i]},${bloom.scale},${bloom.rotation},${bloom.alpha}")
			}
		}
	}
}
