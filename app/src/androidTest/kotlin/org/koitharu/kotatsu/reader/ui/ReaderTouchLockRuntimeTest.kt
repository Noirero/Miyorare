package org.koitharu.kotatsu.reader.ui

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.reader.domain.TapGridArea
import org.koitharu.kotatsu.reader.ui.pager.webtoon.WebtoonScalingFrame
import org.koitharu.kotatsu.reader.ui.tapgrid.TapGridDispatcher

/** Focused reader gesture checks invoked by the existing reader runtime suite. */
internal object ReaderTouchLockRuntimeChecks {

    fun webtoonScale() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val themed = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_Kotatsu)
            val frame = LayoutInflater.from(themed)
                .inflate(R.layout.fragment_reader_webtoon, null) as WebtoonScalingFrame
            frame.measure(
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            )
            frame.layout(0, 0, 480, 800)
            frame.isZoomEnable = true
            frame.zoom = 0.8f
            frame.isTouchLocked = true
            assertEquals(0.8f, frame.zoom, 0.001f)
            val detector = ScaleGestureDetector(themed, frame)
            assertFalse(frame.onScaleBegin(detector))
            assertFalse(frame.onScale(detector))
            assertEquals(0.8f, frame.zoom, 0.001f)
            frame.isTouchLocked = false
            assertTrue(frame.onScaleBegin(detector))
            assertEquals(0.8f, frame.zoom, 0.001f)
        }
    }

    fun tapCancellation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = View(instrumentation.targetContext)
            view.layout(0, 0, 300, 300)
            var taps = 0
            var longPresses = 0
            val dispatcher = TapGridDispatcher(view, object : TapGridDispatcher.OnGridTouchListener {
                override fun onGridTouch(area: TapGridArea, horizontalFraction: Float): Boolean {
                    taps++
                    return true
                }
                override fun onGridLongTouch(area: TapGridArea): Boolean {
                    longPresses++
                    return true
                }
                override fun onProcessTouch(rawX: Int, rawY: Int) = true
            })
            val now = android.os.SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 150f, 150f, 0)
            try {
                dispatcher.dispatchTouchEvent(down)
                dispatcher.cancelPendingGestures()
                dispatcher.onSingleTapConfirmed(down)
                dispatcher.onLongPress(down)
                assertEquals(0, taps)
                assertEquals(0, longPresses)
                dispatcher.dispatchTouchEvent(down)
                dispatcher.onSingleTapConfirmed(down)
                assertEquals(1, taps)
                dispatcher.cancelPendingGestures()
            } finally {
                down.recycle()
            }
        }
    }
}
