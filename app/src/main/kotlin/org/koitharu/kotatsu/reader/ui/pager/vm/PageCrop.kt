package org.koitharu.kotatsu.reader.ui.pager.vm

data class PageCrop(val enabled: Boolean, val left: Int = 0, val top: Int = 0) {
	fun needsUpdate(requested: Boolean, animated: Boolean) = !animated && requested != enabled

	// Translate coordinates through the original image, before clipping to the new bounds.
	fun translateX(x: Float, next: PageCrop) = x + left - next.left
	fun translateY(y: Float, next: PageCrop) = y + top - next.top

	fun scrollAfterCrop(scroll: Int, oldScale: Float, newScale: Float, next: PageCrop): Int {
		if (oldScale <= 0f || newScale <= 0f) return scroll
		return (translateY(scroll / oldScale, next) * newScale).toInt().coerceAtLeast(0)
	}
}
