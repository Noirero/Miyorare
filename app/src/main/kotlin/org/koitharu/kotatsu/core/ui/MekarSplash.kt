package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.core.animation.doOnEnd
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.isNightMode
import kotlin.math.ceil
import com.google.android.material.R as materialR

internal const val EXTRA_MEKAR_LAUNCH = "org.koitharu.kotatsu.extra.MEKAR_LAUNCH"

// Keep the empty first sample and the flower on a dark surface in either app mode.
internal fun mekarBackgroundAttr(night: Boolean) =
	if (night) android.R.attr.colorBackground else materialR.attr.colorSurfaceInverse

// One clock keeps the handoff ordered even if a busy frame skips the crossover.
internal object MekarExit {
	const val DURATION_MS = 150L
	private const val CROSSOVER = .4f

	fun flowerAlpha(progress: Float) = (1f - progress / CROSSOVER).coerceAtLeast(0f)
	fun overlayAlpha(progress: Float) = ((1f - progress) / (1f - CROSSOVER)).coerceAtMost(1f)

	fun applyFrame(progress: Float, overlay: FrameLayout, still: ImageView) {
		still.alpha = flowerAlpha(progress)
		overlay.alpha = overlayAlpha(progress)
	}
}

internal fun ComponentActivity.installMekarSplash(handoff: MekarHandoff? = null) {
	// Keep the surface outside android.R.id.content: AppCompat replaces its children
	// when the launcher installs the main layout after the first traversal.
	val content = window.decorView as? ViewGroup ?: return
	val color = getThemeColor(mekarBackgroundAttr(resources.isNightMode), getColor(R.color.miyorare_splash_background))
	val overlay = FrameLayout(this)
	overlay.setBackgroundColor(color)
	val flower = MekarSurface(this, color)
	val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
	overlay.addView(flower, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
	val dismiss = object : DefaultLifecycleObserver, Runnable, ViewTreeObserver.OnPreDrawListener {
		val exit = ValueAnimator.ofFloat(0f, 1f)
		val timeout = Runnable { if (!flower.hasFrame) run() }
		var wallpaperExpired = false
		val deadline = Runnable {
			if (handoff?.waiting == true) {
				// Even a stalled surface must not leave a launcher window covering the app.
				if (flower.parent == null) reveal() else run()
			}
		}
		val wallpaperTimeout = Runnable {
			wallpaperExpired = true
			if (handoff?.waiting == true) overlay.invalidate() else reveal()
		}

		fun reveal() {
			if (overlay.parent == null || exit.isStarted) return
			handoff?.cancelWait()
			overlay.removeCallbacks(deadline)
			overlay.removeCallbacks(wallpaperTimeout)
			overlay.viewTreeObserver.removeOnPreDrawListener(this)
			exit.start()
		}

		override fun onPause(owner: LifecycleOwner) = run()
		override fun onDestroy(owner: LifecycleOwner) = run()
		override fun run() {
			if (overlay.parent == null) return
			handoff?.cancelWait()
			overlay.removeCallbacks(timeout)
			overlay.removeCallbacks(deadline)
			overlay.removeCallbacks(wallpaperTimeout)
			overlay.viewTreeObserver.removeOnPreDrawListener(this)
			exit.removeAllListeners()
			exit.cancel()
			lifecycle.removeObserver(this)
			flower.stop()
			content.removeView(overlay)
		}

		fun finish(frame: Bitmap) {
			if (overlay.parent == null) return
			// A separate SurfaceView cannot reliably fade with its parent before Android 14.
			// Submit the exact last buffer underneath it before retiring the surface.
			val still = ImageView(overlay.context).apply {
				scaleType = ImageView.ScaleType.CENTER
				setImageBitmap(frame)
			}
			overlay.addView(still, FrameLayout.LayoutParams(frame.width, frame.height, Gravity.CENTER))
			still.doOnPreDraw {
				overlay.postOnAnimation {
					if (overlay.parent == null) return@postOnAnimation
					flower.stop()
					overlay.removeView(flower)
					// Keep the bitmap's palette background until the page itself shows through.
					exit.duration = MekarExit.DURATION_MS
					exit.addUpdateListener { MekarExit.applyFrame(it.animatedFraction, overlay, still) }
					exit.doOnEnd { run() }
					overlay.viewTreeObserver.addOnPreDrawListener(this)
					overlay.invalidate()
					// Give a late wallpaper at most one exit duration to arrive.
					overlay.postDelayed(wallpaperTimeout, MekarExit.DURATION_MS)
				}
			}
		}

		override fun onPreDraw(): Boolean {
			// Observe existing draws only. Never veto a traversal or delay screen setup.
			val background = content.findViewById<View>(R.id.app_background)
			val ready = wallpaperExpired || background?.isShown != true || background.background != null
			if (!(handoff?.canReveal(SystemClock.uptimeMillis(), ready) ?: ready)) return true
			reveal()
			return true
		}
	}
	flower.dismiss = dismiss
	flower.finish = dismiss::finish
	if (handoff != null) overlay.doOnPreDraw {
		if (handoff.waiting) overlay.postDelayed(dismiss.deadline, handoff.start(SystemClock.uptimeMillis()))
	}
	overlay.setOnClickListener { if (handoff?.waiting != true) dismiss.run() }
	lifecycle.addObserver(dismiss)
	content.addView(overlay, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
	// A window without a drawable surface must not leave an opaque layer over the app.
	overlay.postDelayed(dismiss.timeout, 2000L)
}

internal fun decodeMekarPetals(resources: Resources): List<Bitmap>? {
	val ids = intArrayOf(
		R.drawable.mekar_petal_0, R.drawable.mekar_petal_1, R.drawable.mekar_petal_2,
		R.drawable.mekar_petal_3, R.drawable.mekar_petal_4, R.drawable.mekar_petal_5,
		R.drawable.mekar_petal_6, R.drawable.mekar_petal_7, R.drawable.mekar_petal_8,
		R.drawable.mekar_petal_9,
	)
	return try {
		ids.map { BitmapFactory.decodeResource(resources, it) ?: return null }
	} catch (_: Resources.NotFoundException) {
		null
	}
}

/** Only the flower needs its own buffer. Startup work can block the activity's draw loop. */
internal class MekarSurface(context: Context, private val color: Int) : SurfaceView(context), SurfaceHolder.Callback {
	lateinit var dismiss: Runnable
	lateinit var finish: (Bitmap) -> Unit
	private val playback = MekarPlayback(resources)
	private var started = false
	@Volatile private var unit = 0f
	@Volatile var hasFrame = false
		private set

	init {
		setZOrderOnTop(true)
		holder.setFormat(PixelFormat.TRANSLUCENT)
		holder.addCallback(this)
	}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		unit = MekarBloom.scaleForWindow(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
		// Include the overshoot and rotation beyond the 512 px artboard.
		val side = ceil(unit * 560f).toInt()
		setMeasuredDimension(side, side)
	}

	override fun surfaceCreated(holder: SurfaceHolder) = Unit

	override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
		if (width > 0 && height > 0 && !started) startPlayback()
	}

	override fun surfaceDestroyed(holder: SurfaceHolder) {
		stop()
		post(dismiss)
	}

	// Focus can arrive on the main thread after layout inflation has already begun.
	private fun startPlayback() {
		started = true
		val target = holder
		val duration = resources.getInteger(R.integer.launcher_bloom_duration)
		var lastFrame: Bitmap? = null
		playback.start({ renderer, ms ->
			val canvas = target.lockCanvas() ?: return@start false
			try {
				if (ms == duration) {
					val frame = Bitmap.createBitmap(canvas.width, canvas.height, Bitmap.Config.ARGB_8888)
					frame.density = Bitmap.DENSITY_NONE
					frame.eraseColor(color)
					renderer.draw(Canvas(frame), unit, ms)
					canvas.drawBitmap(frame, 0f, 0f, null)
					lastFrame = frame
				} else {
					canvas.drawColor(color)
					renderer.draw(canvas, unit, ms)
				}
			} finally {
				target.unlockCanvasAndPost(canvas)
			}
			hasFrame = true
			true
		}) {
			val submitted = SystemClock.uptimeMillis()
			postOnAnimation {
				if (BuildConfig.BUILD_TYPE == "debug") {
					Log.d("Mekar", "dismissDelayMs=${SystemClock.uptimeMillis() - submitted}")
				}
				lastFrame?.let(finish) ?: dismiss.run()
			}
		}
	}

	fun stop() {
		holder.removeCallback(this)
		playback.stop()
	}
}

/** Run both the prototype clock and Canvas submission on the same independent Looper. */
internal class MekarPlayback(private val resources: Resources) {
	private val thread = HandlerThread("Mekar").apply { start() }
	private val handler = Handler(thread.looper)
	private var animator: ValueAnimator? = null
	private var prepared: MekarRenderer? = null
	@Volatile private var stopped = false

	init {
		// Decode during activity setup. The clock starts when the surface has a size.
		handler.post { prepared = decodeMekarPetals(resources)?.let(::MekarRenderer) }
	}

	fun start(frame: (MekarRenderer, Int) -> Boolean, finished: () -> Unit) {
		handler.post {
			val renderer = prepared
			if (stopped) return@post
			if (renderer == null || !ValueAnimator.areAnimatorsEnabled()) {
				finished()
				return@post
			}
			val ms = resources.getInteger(R.integer.launcher_bloom_duration)
			val clock = ValueAnimator.ofInt(0, ms)
			animator = clock
			clock.duration = ms.toLong()
			clock.interpolator = LinearInterpolator()
			var last = SystemClock.uptimeMillis()
			var longestGap = 0L
			var frames = 0
			clock.addUpdateListener {
				if (stopped) return@addUpdateListener
				if (!frame(renderer, it.animatedValue as Int)) {
					clock.cancel()
					return@addUpdateListener
				}
				if (BuildConfig.BUILD_TYPE == "debug") {
					val now = SystemClock.uptimeMillis()
					longestGap = maxOf(longestGap, now - last)
					last = now
					frames++
				}
			}
			clock.doOnEnd {
				if (BuildConfig.BUILD_TYPE == "debug") {
					Log.d("Mekar", "frames=$frames maxGapMs=$longestGap stopped=$stopped")
				}
				if (!stopped) finished()
			}
			clock.start()
		}
	}

	fun stop() {
		if (stopped) return
		stopped = true
		handler.post {
			animator?.cancel()
			prepared = null
			thread.quit()
		}
	}
}

internal class MekarRenderer(private val petals: List<Bitmap>) {
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
	private val bloom = MekarBloom()

	fun draw(canvas: Canvas, unit: Float, elapsed: Int) {
		canvas.save()
		canvas.translate(canvas.width * .5f, canvas.height * .5f)
		for (i in petals.indices) {
			bloom.sample(i, elapsed)
			if (bloom.alpha == 0) continue
			canvas.save()
			canvas.rotate(bloom.rotation)
			canvas.scale(unit * bloom.scale, unit * bloom.scale)
			paint.alpha = bloom.alpha
			canvas.drawBitmap(petals[i], MekarBloom.x[i] - 256f, MekarBloom.y[i] - 256f, paint)
			canvas.restore()
		}
		canvas.restore()
	}
}
