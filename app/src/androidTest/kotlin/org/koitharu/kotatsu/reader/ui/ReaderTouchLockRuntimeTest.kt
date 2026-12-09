package org.koitharu.kotatsu.reader.ui

import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.reader.domain.TapGridArea
import org.koitharu.kotatsu.reader.ui.epub.EpubReaderFragment
import org.koitharu.kotatsu.reader.ui.epub.EpubZoomFrame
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

    fun epubTextTouchDispatch() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val themed = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_Kotatsu)
            var locked = false
            val text = EpubReaderFragment.EpubSelectableTextView(themed) { locked }.apply {
                setTextIsSelectable(true)
                this.text = "Selectable novel text"
            }
            val originalText = text.text
            val textEvents = mutableListOf<Int>()
            val parentEvents = mutableListOf<Int>()
            text.setOnTouchListener { _, event ->
                textEvents += event.actionMasked
                true
            }
            val parent = object : FrameLayout(themed) {
                override fun onTouchEvent(event: MotionEvent): Boolean {
                    parentEvents += event.actionMasked
                    return true
                }
            }
            parent.addView(text, FrameLayout.LayoutParams(-1, -1))
            measureAndLayout(parent)
            val down = SystemClock.uptimeMillis()
            sendTouch(parent, down, down, MotionEvent.ACTION_DOWN, 300f, 300f)
            sendTouch(parent, down, down + 30, MotionEvent.ACTION_UP, 300f, 300f)
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), textEvents)
            assertTrue(parentEvents.isEmpty())

            locked = true
            text.cancelTouchInteraction()
            textEvents.clear()
            assertSame(originalText, text.text)
            assertTrue(text.isTextSelectable)
            val swipe = down + 100
            sendTouch(parent, swipe, swipe, MotionEvent.ACTION_DOWN, 300f, 300f)
            sendTouch(parent, swipe, swipe + 30, MotionEvent.ACTION_MOVE, 300f, 100f)
            sendTouch(parent, swipe, swipe + 60, MotionEvent.ACTION_UP, 300f, 100f)
            assertTrue(textEvents.isEmpty())
            assertEquals(
                listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP),
                parentEvents,
            )
            locked = false
            parentEvents.clear()
            sendTouch(parent, swipe + 100, swipe + 100, MotionEvent.ACTION_DOWN, 300f, 300f)
            sendTouch(parent, swipe + 100, swipe + 130, MotionEvent.ACTION_UP, 300f, 300f)
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), textEvents)
            assertTrue(parentEvents.isEmpty())
        }
    }

    fun epubLockedScrollAndSwipe() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val themed = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_Kotatsu)
            for (mode in listOf("scroll", "paged_ltr", "paged_rtl")) {
                val vertical = mode == "scroll"
                val frame = EpubZoomFrame(themed).apply {
                    isVerticalReadingMode = vertical
                    isTouchLocked = true
                }
                val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun getItemCount() = 5
                    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                        val text = EpubReaderFragment.EpubSelectableTextView(parent.context) { frame.isTouchLocked }
                        text.setTextIsSelectable(true)
                        text.layoutParams = RecyclerView.LayoutParams(-1, if (vertical) 800 else -1)
                        return object : RecyclerView.ViewHolder(text) {}
                    }
                    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                        (holder.itemView as android.widget.TextView).text = "Chapter $position"
                    }
                }
                val host: View = if (vertical) {
                    RecyclerView(themed).apply {
                        layoutManager = LinearLayoutManager(themed)
                        itemAnimator = null
                        this.adapter = adapter
                    }
                } else {
                    ViewPager2(themed).apply {
                        orientation = ViewPager2.ORIENTATION_HORIZONTAL
                        layoutDirection = if (mode == "paged_rtl") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                        this.adapter = adapter
                    }
                }
                frame.addView(host, FrameLayout.LayoutParams(-1, -1))
                measureAndLayout(frame)
                val recycler = if (vertical) host as RecyclerView else (host as ViewPager2).getChildAt(0) as RecyclerView
                fun offset() = if (vertical) recycler.computeVerticalScrollOffset() else recycler.computeHorizontalScrollOffset()
                val before = offset()
                val down = SystemClock.uptimeMillis()
                val start = if (mode == "paged_rtl") 150f else 650f
                val direction = if (mode == "paged_rtl") 1f else -1f
                val x = if (vertical) 300f else start
                val y = if (vertical) start else 300f
                try {
                    sendTouch(frame, down, down, MotionEvent.ACTION_DOWN, x, y)
                    for (step in 1..3) {
                        val delta = direction * step * 100f
                        sendTouch(frame, down, down + step * 30L, MotionEvent.ACTION_MOVE,
                            x + if (vertical) 0f else delta,
                            y + if (vertical) delta else 0f)
                    }
                    assertTrue("Locked $mode must still scroll or swipe", offset() != before)
                } finally {
                    sendTouch(frame, down, down + 120, MotionEvent.ACTION_CANCEL, x, y)
                }
            }
        }
    }

    fun epubZoomLock() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val themed = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_Kotatsu)
            for (vertical in listOf(true, false)) {
                val frame = EpubZoomFrame(themed).apply { isVerticalReadingMode = vertical }
                val page = View(themed)
                frame.addView(page, FrameLayout.LayoutParams(-1, -1))
                measureAndLayout(frame)
                pinch(frame)
                assertTrue("Unlocked pinch must zoom", page.scaleX > 1f)
                val scale = page.scaleX
                val x = page.translationX
                val y = page.translationY
                frame.isTouchLocked = true
                pinch(frame)
                frame.zoomIn()
                frame.zoomOut()
                assertEquals(scale, page.scaleX, 0.001f)
                assertEquals(scale, page.scaleY, 0.001f)
                assertEquals(x, page.translationX, 0.001f)
                assertEquals(y, page.translationY, 0.001f)
                frame.isTouchLocked = false
                assertEquals(scale, page.scaleX, 0.001f)
                pinch(frame)
                assertTrue("Pinch must be restored on unlock", page.scaleX > scale)
            }
        }
    }

    private fun measureAndLayout(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1000, 1000)
    }

    private fun sendTouch(view: View, down: Long, time: Long, action: Int, x: Float, y: Float) {
        MotionEvent.obtain(down, time, action, x, y, 0).also {
            try { view.dispatchTouchEvent(it) } finally { it.recycle() }
        }
    }

    private fun pinch(frame: EpubZoomFrame) {
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, time: Long, left: Float, right: Float) {
            val props = Array(2) { index ->
                MotionEvent.PointerProperties().apply {
                    id = index
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = arrayOf(left, right).map { x ->
                MotionEvent.PointerCoords().apply { this.x = x; y = 500f; pressure = 1f; size = 1f }
            }.toTypedArray()
            MotionEvent.obtain(down, time, action, 2, props, coords, 0, 0, 1f, 1f, 0, 0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN, 0).also {
                try { frame.dispatchTouchEvent(it) } finally { it.recycle() }
            }
        }
        sendTouch(frame, down, down, MotionEvent.ACTION_DOWN, 300f, 500f)
        event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), down + 16, 300f, 700f)
        event(MotionEvent.ACTION_MOVE, down + 32, 250f, 750f)
        event(MotionEvent.ACTION_MOVE, down + 48, 100f, 900f)
        event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), down + 64, 100f, 900f)
        sendTouch(frame, down, down + 80, MotionEvent.ACTION_UP, 100f, 500f)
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
