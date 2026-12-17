package org.koitharu.kotatsu.core.ui.widgets

import android.content.Context
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R

@RunWith(AndroidJUnit4::class)
class SlidingBottomNavigationViewTest {

	@Test
	fun hideWhileDetachedDoesNotForceMeasurement() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		instrumentation.runOnMainSync {
			val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_Kotatsu)
			val view = ThrowOnMeasureBottomNavigationView(context)

			assertFalse(view.isAttachedToWindow)

			// SearchView can request a hide before MainActivity's hierarchy is attached.
			view.hide()
			assertFalse(view.isAttachedToWindow)
		}
	}

	private class ThrowOnMeasureBottomNavigationView(context: Context) : SlidingBottomNavigationView(context) {
		override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
			throw AssertionError("Detached hide must not force child measurement")
		}
	}
}
