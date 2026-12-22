package org.koitharu.kotatsu.explore.ui

/** Progress is measured against thumb travel, independently of the translated page and velocity. */
internal class ShowcaseDrag(private val returning: Boolean, private val travel: Float) {
	init {
		require(travel > 0f)
	}

	fun fraction(deltaX: Float): Float {
		val directed = if (returning) -deltaX else deltaX
		return (directed / travel).coerceIn(0f, 1f)
	}

	fun position(deltaX: Float): Float = if (returning) 1f - fraction(deltaX) else fraction(deltaX)

	fun destination(deltaX: Float, cancelled: Boolean): Boolean =
		if (!cancelled && fraction(deltaX) == 1f) !returning else returning
}
