package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import androidx.core.animation.doOnEnd
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import kotlin.math.ceil

internal const val EXTRA_MEKAR_LAUNCH = "org.koitharu.kotatsu.extra.MEKAR_LAUNCH"

internal fun FragmentActivity.installMekarSplash() {
	val content = findViewById<ViewGroup>(android.R.id.content) ?: return
	val overlay = FrameLayout(this)
	overlay.setBackgroundResource(R.color.miyorare_splash_background)
	val flower = MekarSurface(this)
	val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
	overlay.addView(flower, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
	val dismiss = object : DefaultLifecycleObserver, Runnable {
		val timeout = Runnable { if (!flower.hasFrame) run() }
		override fun onPause(owner: LifecycleOwner) = run()
		override fun onDestroy(owner: LifecycleOwner) = run()
		override fun run() {
			overlay.removeCallbacks(timeout)
			lifecycle.removeObserver(this)
			flower.stop()
			content.removeView(overlay)
		}
	}
	flower.dismiss = dismiss
	overlay.setOnClickListener { dismiss.run() }
	lifecycle.addObserver(dismiss)
	content.addView(overlay, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
	// A window that never gains focus must not leave an opaque layer over the app.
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
private class MekarSurface(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
	lateinit var dismiss: Runnable
	private var playback: MekarPlayback? = null
	private var ready = false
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
		ready = width > 0 && height > 0
		startIfReady()
	}

	override fun surfaceDestroyed(holder: SurfaceHolder) {
		stop()
		post(dismiss)
	}

	override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
		super.onWindowFocusChanged(hasWindowFocus)
		if (hasWindowFocus) startIfReady()
	}

	private fun startIfReady() {
		if (!ready || !hasWindowFocus() || playback != null) return
		val target = holder
		val player = MekarPlayback(resources)
		playback = player
		player.start({ renderer, ms ->
			val canvas = target.lockCanvas() ?: return@start false
			try {
				canvas.drawColor(0, PorterDuff.Mode.CLEAR)
				renderer.draw(canvas, unit, ms)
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
				dismiss.run()
			}
		}
	}

	fun stop() {
		ready = false
		holder.removeCallback(this)
		playback?.stop()
		playback = null
	}
}

/** Run both the prototype clock and Canvas submission on the same independent Looper. */
internal class MekarPlayback(private val resources: Resources) {
	private val thread = HandlerThread("Mekar").apply { start() }
	private val handler = Handler(thread.looper)
	private var animator: ValueAnimator? = null
	@Volatile private var stopped = false

	fun start(frame: (MekarRenderer, Int) -> Boolean, finished: () -> Unit) {
		handler.post {
			val petals = decodeMekarPetals(resources)
			if (stopped) return@post
			if (petals == null || !ValueAnimator.areAnimatorsEnabled()) {
				finished()
				return@post
			}
			val renderer = MekarRenderer(petals)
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
		stopped = true
		handler.post {
			animator?.cancel()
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
