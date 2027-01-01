package org.koitharu.kotatsu.core.ui

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.compose.runtime.mutableLongStateOf
import coil3.transition.CrossfadeDrawable
import org.koitharu.kotatsu.R

/**
 * One observer for both navigation shapes. Only the current normal page can supply
 * images. Never draw a View or request, decode or copy a bitmap for the backdrop.
 */
internal class NavigationArtwork(
	private val host: View,
	private val source: () -> ViewGroup?,
) : ViewTreeObserver.OnPreDrawListener {
	private val revision = mutableLongStateOf(0L)
	private val location = IntArray(2)
	private val strip = Rect()
	private val panel = Rect()
	val frame get() = revision.longValue

	override fun onPreDraw(): Boolean {
		host.getLocationInWindow(location)
		strip.set(location[0], location[1], location[0] + host.width, location[1] + host.height)
		// Read by the draw phase only. An idle list must not start a redraw loop.
		revision.longValue = visit(strip, null)
		return true
	}

	fun draw(canvas: Canvas, origin: IntArray, bounds: Rect) {
		panel.set(bounds)
		panel.offset(origin[0], origin[1])
		visit(panel, canvas)
	}

	private fun visit(area: Rect, canvas: Canvas?): Long {
		val list = source()?.takeIf { it.isShown && it.windowToken == host.windowToken } ?: return 0L
		var key = System.identityHashCode(list).toLong()
		for (i in 0 until list.childCount) {
			val cell = list.getChildAt(i)
			cell.getLocationInWindow(location)
			if (location[1] >= area.bottom || location[1] + cell.height <= area.top) continue
			val image = cell.findViewById<View>(R.id.imageView_cover) as? ImageView ?: continue
			if (!image.isShown) continue
			val drawable = image.drawable
			val cover = ((drawable as? CrossfadeDrawable)?.end ?: drawable) as? BitmapDrawable ?: continue
			if (cover.bounds.isEmpty || cover.bitmap.isRecycled) continue
			image.getLocationInWindow(location)
			val x = location[0] - area.left
			val y = location[1] - area.top
			if (x >= area.width() || y >= area.height() || x + image.width <= 0 || y + image.height <= 0) continue
			key = ((key * 31 + System.identityHashCode(cover)) * 31 + x) * 31 + y
			key = (key * 31 + image.width) * 31 + image.height
			if (canvas == null) continue
			val save = canvas.save()
			try {
				canvas.translate(x.toFloat(), y.toFloat())
				canvas.clipRect(0, 0, image.width, image.height)
				canvas.translate(image.paddingLeft.toFloat(), image.paddingTop.toFloat())
				canvas.concat(image.imageMatrix)
				cover.draw(canvas)
			} finally {
				canvas.restoreToCount(save)
			}
		}
		return key
	}
}
