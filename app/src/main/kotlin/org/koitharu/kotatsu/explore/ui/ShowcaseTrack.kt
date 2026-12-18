package org.koitharu.kotatsu.explore.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils

/** The accent is tuned for the app surface. The arrow needs contrast against a white thumb instead. */
internal class ShowcaseRailColors(accent: Int) {
	val light = ColorUtils.blendARGB(accent, Color.WHITE, 0.32f)
	val dark = ColorUtils.blendARGB(accent, Color.BLACK, 0.24f)
	val arrow = generateSequence(accent) { ColorUtils.blendARGB(it, Color.BLACK, 0.1f) }
		.first { ColorUtils.calculateContrast(it, Color.WHITE) >= 4.5 }
}

/** Draw only the portion behind the thumb. Its travel and the pattern phase are independent. */
internal class ShowcaseTrack(
	background: Int,
	colors: ShowcaseRailColors,
	private val returning: Boolean,
	density: Float,
) : Drawable() {
	private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
	private val period = 28f * density
	private val transform = Matrix()
	private val pattern = LinearGradient(
		0f, 0f, period / 2f, period / 2f,
		intArrayOf(colors.light, colors.light, colors.dark, colors.dark),
		floatArrayOf(0f, 0.5f, 0.5f, 1f), Shader.TileMode.REPEAT,
	)
	private val stripes = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = pattern }

	var progress = 0f
		set(value) {
			field = value
			invalidateSelf()
		}

	fun moveStripes(phase: Float) {
		transform.setTranslate(period * phase, 0f)
		pattern.setLocalMatrix(transform)
		invalidateSelf()
	}

	override fun draw(canvas: Canvas) {
		val height = bounds.height().toFloat()
		val width = bounds.width().toFloat()
		val radius = height / 2f
		canvas.drawRoundRect(0f, 0f, width, height, radius, radius, base)
		if (progress <= 0f) return
		val save = canvas.save()
		if (returning) canvas.scale(-1f, 1f, width / 2f, radius)
		val edge = radius + (width - height) * progress
		canvas.clipRect(0f, 0f, edge, height)
		canvas.drawRoundRect(0f, 0f, width, height, radius, radius, stripes)
		canvas.restoreToCount(save)
	}

	override fun setAlpha(alpha: Int) {
		base.alpha = alpha
		stripes.alpha = alpha
		invalidateSelf()
	}

	override fun setColorFilter(colorFilter: ColorFilter?) {
		base.colorFilter = colorFilter
		stripes.colorFilter = colorFilter
		invalidateSelf()
	}

	@Deprecated("Deprecated in Android")
	override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
