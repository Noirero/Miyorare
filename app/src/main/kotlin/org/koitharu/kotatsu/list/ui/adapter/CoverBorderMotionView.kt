package org.koitharu.kotatsu.list.ui.adapter

import android.animation.ValueAnimator
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle as Border

/** Only this transparent layer is invalidated on a tick. It never handles taps or accessibility. */
internal class CoverBorderMotionView(
	private val cover: View,
	val style: Border,
	private val colors: BorderColors,
) : View(cover.context), ViewTreeObserver.OnPreDrawListener, DefaultLifecycleObserver {
	private var rim: AnimatedCoverRim? = null
	private var lifecycle: Lifecycle? = null
	private val clip = Rect()
	internal var subscribed = false
		private set
	private var windowFocused = false
	private var frameMs: Long? = null

	init {
		importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
	}

	// The image is measured first. A MATCH_PARENT child in a wrap-content FrameLayout
	// must not expand the row to the height of the parent viewport.
	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		setMeasuredDimension(cover.measuredWidth, cover.measuredHeight)
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		rim = if (w > 0 && h > 0) AnimatedCoverRim(style, colors, resources.displayMetrics.density, w, h) else null
	}

	override fun onDraw(canvas: Canvas) {
		rim?.draw(canvas, frameMs)
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		windowFocused = hasWindowFocus()
		lifecycle = findViewTreeLifecycleOwner()?.lifecycle
		lifecycle?.addObserver(this)
		viewTreeObserver.addOnPreDrawListener(this)
	}

	override fun onDetachedFromWindow() {
		subscribe(false)
		viewTreeObserver.removeOnPreDrawListener(this)
		lifecycle?.removeObserver(this)
		lifecycle = null
		super.onDetachedFromWindow()
	}

	override fun onPause(owner: LifecycleOwner) = subscribe(false)
	override fun onResume(owner: LifecycleOwner) = invalidate()

	override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
		super.onWindowFocusChanged(hasWindowFocus)
		windowFocused = hasWindowFocus
		if (hasWindowFocus) invalidate() else subscribe(false)
	}

	override fun onVisibilityAggregated(isVisible: Boolean) {
		super.onVisibilityAggregated(isVisible)
		if (!isVisible) subscribe(false)
	}

	override fun onPreDraw(): Boolean {
		// Attached RecyclerView children and prefetched picker items can be entirely clipped.
		val foreground = lifecycle?.currentState == Lifecycle.State.RESUMED && windowFocused
		subscribe(foreground && windowVisibility == VISIBLE && isShown && alpha > 0f &&
			getGlobalVisibleRect(clip) && !clip.isEmpty)
		return true
	}

	private fun subscribe(active: Boolean) {
		if (active == subscribed) return
		subscribed = active
		if (active) CoverBorderClock.add(this) else CoverBorderClock.remove(this)
	}

	fun showFrame(timeMs: Long?) {
		if (timeMs == frameMs) return
		frameMs = timeMs
		invalidate()
	}
}

/** One main-thread frame source across every visible book and picker preview. */
private object CoverBorderClock : Choreographer.FrameCallback {
	private val views = ArrayList<CoverBorderMotionView>()
	private val choreographer = Choreographer.getInstance()
	private val motionObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
		override fun onChange(selfChange: Boolean) = updateMotion()
	}
	private var running = false

	fun add(view: CoverBorderMotionView) {
		views.add(view)
		if (views.size == 1) {
			view.context.contentResolver.registerContentObserver(
				Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionObserver,
			)
			updateMotion()
		}
		if (!running) view.showFrame(null)
	}

	fun remove(view: CoverBorderMotionView) {
		views.remove(view)
		if (views.isEmpty()) {
			view.context.contentResolver.unregisterContentObserver(motionObserver)
			choreographer.removeFrameCallback(this)
			running = false
		}
	}

	private fun updateMotion() {
		val first = views.firstOrNull() ?: return
		val enabled = first.context.isAnimationsEnabled && ValueAnimator.areAnimatorsEnabled()
		if (enabled == running) return
		running = enabled
		if (enabled) {
			choreographer.postFrameCallback(this)
		} else {
			choreographer.removeFrameCallback(this)
			for (view in views) view.showFrame(null)
		}
	}

	override fun doFrame(frameTimeNanos: Long) {
		if (!running) return
		if (!ValueAnimator.areAnimatorsEnabled()) {
			updateMotion()
			return
		}
		val timeMs: Long? = frameTimeNanos / 1_000_000L
		for (i in views.indices) views[i].showFrame(timeMs)
		// Cap refresh work for slow accents. Phase always follows time, independent of frame rate.
		choreographer.postFrameCallbackDelayed(this, 24L)
	}
}
