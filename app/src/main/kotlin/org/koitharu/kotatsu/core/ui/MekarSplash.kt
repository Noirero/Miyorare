package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R

/** Animate only a real platform splash. Never wait for decoding or hold the first draw. */
@RequiresApi(Build.VERSION_CODES.S)
internal fun FragmentActivity.installMekarSplash(): () -> Boolean {
	var obscured = false
	var petals: List<Bitmap>? = null
	val loading = lifecycleScope.launch {
		petals = withContext(Dispatchers.Default) { decodeMekarPetals(resources) }
	}
	val durationMs = resources.getInteger(R.integer.launcher_bloom_duration)
	val animator = ValueAnimator.ofInt(0, durationMs)
	val platform = splashScreen
	platform.setOnExitAnimationListener { splash ->
		platform.clearOnExitAnimationListener()
		val icon = splash.iconView
		val images = petals
		petals = null
		loading.cancel()
		if (images == null || icon == null || icon.width == 0 || icon.height == 0 ||
			isFinishing || isDestroyed || !ValueAnimator.areAnimatorsEnabled()
		) {
			splash.remove()
			return@setOnExitAnimationListener
		}

		val flower = MekarView(this, images)
		flower.layout(icon.left, icon.top, icon.right, icon.bottom)
		splash.overlay.add(flower)
		animator.duration = durationMs.toLong()
		animator.interpolator = LinearInterpolator()
		animator.addUpdateListener {
			val ms = it.animatedValue as Int
			flower.elapsed = ms
			flower.invalidate()
			// Crossfade the compact starting icon into the five leading petals.
			icon.alpha = 1f - (ms / 245f).coerceAtMost(1f)
			val t = it.animatedFraction
			splash.alpha = 1f - t * t * t
			obscured = splash.alpha > .5f
		}
		animator.doOnEnd {
			obscured = false
			splash.overlay.remove(flower)
			splash.remove()
			animator.removeAllUpdateListeners()
			animator.removeAllListeners()
		}
		animator.start()
	}
	return {
		// Android may still hand over an attached splash. Keep its removal callback.
		val wasObscured = obscured
		loading.cancel()
		petals = null
		animator.cancel()
		wasObscured
	}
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

private class MekarView(context: Context, private val petals: List<Bitmap>) : View(context) {
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
	private val bloom = MekarBloom()
	var elapsed = 0

	override fun onDraw(canvas: Canvas) {
		val unit = minOf(width, height) * (307f / 576f) / 512f
		canvas.save()
		canvas.translate(width * .5f, height * .5f)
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
