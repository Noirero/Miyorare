package org.koitharu.kotatsu.favourites.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.koitharu.kotatsu.favourites.ui.container.normalModernCategoryOverlay

class CategorySelectedOverlayTest {

	@Test
	fun pillFollowsSelectionSwitchesWithoutRecreation() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val fill = Color.rgb(240, 120, 140)
		val overlay = normalModernCategoryOverlay(
			density = 2f,
			selectedFillColor = fill,
			rippleColor = Color.TRANSPARENT,
		)
		overlay.setBounds(0, 0, 200, 96)

		fun centerPixel(): Int {
			val bitmap = Bitmap.createBitmap(200, 96, Bitmap.Config.ARGB_8888)
			overlay.draw(Canvas(bitmap))
			return bitmap.getPixel(100, 48)
		}

		// Unselected: no pill. Selected: pill. Switching back and forth must
		// move the marker immediately, with no drawable recreation.
		overlay.state = intArrayOf()
		assertEquals(Color.TRANSPARENT, centerPixel())
		overlay.state = intArrayOf(android.R.attr.state_selected)
		assertEquals(fill, centerPixel())
		overlay.state = intArrayOf()
		assertEquals(Color.TRANSPARENT, centerPixel())
		overlay.state = intArrayOf(android.R.attr.state_selected)
		assertEquals(fill, centerPixel())
	}

	@Test
	fun pillShowsWhenTabWasSelectedBeforeBackgroundWasAssigned() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val fill = Color.rgb(240, 120, 140)
		val view = View(context)
		view.isSelected = true
		view.background = normalModernCategoryOverlay(
			density = 2f,
			selectedFillColor = fill,
			rippleColor = Color.TRANSPARENT,
		)
		// Same explicit sync the tab configuration performs after assigning
		// the background to an already-selected tab.
		view.background?.state = view.drawableState
		view.layout(0, 0, 200, 96)
		val bitmap = Bitmap.createBitmap(200, 96, Bitmap.Config.ARGB_8888)
		view.draw(Canvas(bitmap))
		assertEquals(fill, bitmap.getPixel(100, 48))

		view.isSelected = false
		view.background?.state = view.drawableState
		val cleared = Bitmap.createBitmap(200, 96, Bitmap.Config.ARGB_8888)
		view.draw(Canvas(cleared))
		assertEquals(Color.TRANSPARENT, cleared.getPixel(100, 48))
	}
}
