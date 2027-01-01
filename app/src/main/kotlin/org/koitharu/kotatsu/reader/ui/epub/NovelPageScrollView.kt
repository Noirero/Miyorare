package org.koitharu.kotatsu.reader.ui.epub

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.ScrollView
import org.koitharu.kotatsu.core.ui.readableActionText
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import kotlin.math.abs

/** Vertical overflow belongs to this page; ViewPager2 still handles both horizontal directions. */
internal class NovelPageScrollView(context: Context) : ScrollView(context) {
	private val slop = ViewConfiguration.get(context).scaledTouchSlop
	private val density = resources.displayMetrics.density
	private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		strokeWidth = 2f * density
		strokeCap = Paint.Cap.ROUND
	}
	private var downX = 0f
	private var downY = 0f
	private var deciding = false
	private var horizontal = false
	private var vertical = false
	var onReaderScroll: (() -> Unit)? = null
	private var tracking = false

	init {
		isFillViewport = true
		overScrollMode = OVER_SCROLL_NEVER
		isVerticalScrollBarEnabled = false
		isFocusable = false
	}

	fun applyColors(foreground: Int, background: Int) {
		setBackgroundColor(background)
		val primary = context.getThemeColor(androidx.appcompat.R.attr.colorPrimary, foreground)
		hint.color = readableActionText(primary, foreground, background)
		invalidate()
	}

	fun restoreScroll(y: Int) {
		tracking = false
		scrollTo(0, y)
	}

	override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
		super.onScrollChanged(l, t, oldl, oldt)
		if (tracking && t != oldt) onReaderScroll?.invoke()
	}

	override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
		when (ev.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				tracking = true
				downX = ev.x
				downY = ev.y
				horizontal = false
				vertical = false
				deciding = canScrollVertically(1) || canScrollVertically(-1)
				if (deciding) parent?.requestDisallowInterceptTouchEvent(true)
			}
			MotionEvent.ACTION_POINTER_DOWN -> {
				deciding = false
				vertical = false
				parent?.requestDisallowInterceptTouchEvent(false)
			}
			MotionEvent.ACTION_MOVE -> if (deciding) {
				val dx = abs(ev.x - downX)
				val dy = abs(ev.y - downY)
				if (maxOf(dx, dy) > slop) {
					deciding = false
					horizontal = dx > dy
					vertical = !horizontal
					if (horizontal) parent?.requestDisallowInterceptTouchEvent(false)
				}
			}
		}
		val handled = super.dispatchTouchEvent(ev)
		// The selectable child's CANCEL releases its own interception lock.
		if (vertical && ev.actionMasked == MotionEvent.ACTION_MOVE) parent?.requestDisallowInterceptTouchEvent(true)
		return handled
	}

	override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
		!horizontal && super.onInterceptTouchEvent(ev)

	override fun dispatchDraw(canvas: Canvas) {
		super.dispatchDraw(canvas)
		if (!canScrollVertically(1)) return
		val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) 10f * density else width - 10f * density
		val y = scrollY + height - paddingBottom - 10f * density
		canvas.drawLine(x - 4f * density, y, x, y + 4f * density, hint)
		canvas.drawLine(x, y + 4f * density, x + 4f * density, y, hint)
	}
}
