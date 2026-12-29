package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnEnd
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R

internal const val EXTRA_MEKAR_LAUNCH = "org.koitharu.kotatsu.extra.MEKAR_LAUNCH"

/** The first visible activity owns the animation, independent of the system splash callback. */
internal fun FragmentActivity.installMekarSplash() {
	val content = findViewById<ViewGroup>(android.R.id.content) ?: return
	val flower = MekarView(this)
	flower.setBackgroundResource(R.drawable.miyorare_splash_window)
	content.addView(flower, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
	val durationMs = resources.getInteger(R.integer.launcher_bloom_duration)
	val animator = ValueAnimator.ofInt(0, durationMs)
	animator.duration = durationMs.toLong()
	animator.interpolator = LinearInterpolator()
	animator.addUpdateListener {
		flower.elapsed = it.animatedValue as Int
		flower.alpha = MekarBloom.opacity(it.animatedFraction)
		flower.invalidate()
	}
	val loading = lifecycleScope.launch(start = CoroutineStart.LAZY) {
		val images = withContext(Dispatchers.Default) { decodeMekarPetals(resources) }
		if (images == null || isFinishing || isDestroyed || !ValueAnimator.areAnimatorsEnabled()) {
			animator.end()
			return@launch
		}
		flower.setBackgroundColor(getColor(R.color.miyorare_splash_background))
		flower.petals = images
		flower.invalidate()
	}
	val observer = object : DefaultLifecycleObserver {
		override fun onPause(owner: LifecycleOwner) = animator.end()
		override fun onDestroy(owner: LifecycleOwner) = animator.end()
	}
	lifecycle.addObserver(observer)
	flower.setOnClickListener { animator.end() }
	// Fail open if a stalled decoder or a window without focus never produces a frame.
	val timeout = Runnable { animator.end() }
	flower.postDelayed(timeout, 2000L)
	flower.onFirstVisibleFrame = {
		flower.removeCallbacks(timeout)
		animator.start()
	}
	animator.doOnEnd {
		lifecycle.removeObserver(observer)
		loading.cancel()
		flower.removeCallbacks(timeout)
		flower.onFirstVisibleFrame = null
		content.removeView(flower)
	}
	loading.start()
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

internal class MekarView(context: Context) : View(context) {
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
	private val bloom = MekarBloom()
	var petals: List<Bitmap> = emptyList()
	var onFirstVisibleFrame: (() -> Unit)? = null
	var elapsed = 0

	override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
		super.onWindowFocusChanged(hasWindowFocus)
		if (hasWindowFocus && onFirstVisibleFrame != null) invalidate()
	}

	override fun onDraw(canvas: Canvas) {
		if (petals.isEmpty()) return
		if (onFirstVisibleFrame != null && hasWindowFocus() && isShown) {
			postOnAnimation {
				if (isAttachedToWindow && hasWindowFocus() && isShown) {
					onFirstVisibleFrame?.invoke()
					onFirstVisibleFrame = null
				}
			}
		}
		val unit = MekarBloom.scaleForWindow(width, height)
		canvas.save()
		canvas.translate(width * .5f, height * .5f)
		for (i in petals.indices) {
			bloom.sampleLaunch(i, elapsed)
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
