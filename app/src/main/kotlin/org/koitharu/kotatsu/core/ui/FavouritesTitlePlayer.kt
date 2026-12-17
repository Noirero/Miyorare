package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.graphics.ColorUtils
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleMotion
import org.koitharu.kotatsu.favourites.domain.ShineHeart
import kotlin.math.roundToInt

internal fun Context.titleMotionEnabled() = isAnimationsEnabled && ValueAnimator.areAnimatorsEnabled()

internal fun TextView.bindFavouritesHeart(tint: Int) {
	val density = resources.displayMetrics.density
	val size = (MiyorareFavouritesVisualSpec.TITLE_HEART_DP * density).roundToInt()
	val heart = context.getDrawable(R.drawable.ic_heart_outline)?.mutate()?.apply {
		setTint(tint)
		setBounds(0, 0, size, size)
	}
	setCompoundDrawablesRelative(null, null, heart, null)
	compoundDrawablePadding = (MiyorareFavouritesVisualSpec.TITLE_HEART_GAP_DP * density).roundToInt()
}

/** Shared by the live heading and the isolated settings sample. No layout or input changes. */
internal class FavouritesTitlePlayer {
	private var animator: ValueAnimator? = null
	private val visible = Rect()

	fun stop() {
		animator?.cancel() // also runs the end cleanup
	}

	fun play(motion: FavouriteTitleMotion, title: TextView, stage: ViewGroup) {
		stop()
		if (!motion.canPlay(title.context.titleMotionEnabled()) || !isVisible(title, stage)) return
		val heart = title.compoundDrawablesRelative[2] ?: return
		val layout = title.layout?.takeIf { it.width > 0 } ?: return
		val copy = heart.constantState?.newDrawable(title.resources)?.mutate() ?: return
		val effect: TitleEffect = when (motion) {
			FavouriteTitleMotion.SHINE_HEART -> ShineHeartEffect(title, stage, heart, copy, layout.width.toFloat())
			FavouriteTitleMotion.OFF -> return
		}
		val clock = ValueAnimator.ofFloat(0f, 1f).apply {
			duration = motion.durationMs
			interpolator = LinearInterpolator()
			addUpdateListener {
				if (!isVisible(title, stage) || title.layout !== layout || !ValueAnimator.areAnimatorsEnabled()) {
					it.cancel()
				} else {
					effect.drawAt(it.animatedFraction * motion.durationMs)
				}
			}
			doOnEnd {
				effect.finish()
				animator = null
			}
		}
		animator = clock
		clock.start()
	}

	private fun isVisible(title: TextView, stage: ViewGroup) =
		title.isAttachedToWindow && title.windowVisibility == View.VISIBLE && title.isShown &&
			stage.alpha > 0f && title.alpha > 0f && title.getGlobalVisibleRect(visible) && !visible.isEmpty
}

private interface TitleEffect {
	fun drawAt(ms: Float)
	fun finish()
}

/**
 * The layout's own glyphs mask the shader, retaining shaping, direction and the hero's edge glow.
 * Draw the enlarged heart in the heading row, outside the wrap-content TextView's clip.
 */
private class ShineHeartEffect(
	private val title: TextView,
	private val stage: ViewGroup,
	private val heart: Drawable,
	copy: Drawable,
	private val width: Float,
) : TitleEffect {
	private val originalShader = title.paint.shader
	private val originalAlpha = heart.alpha
	private val matrix = Matrix()
	private val band = width * 0.34f
	private val pink = Color.rgb(255, 138, 189)
	private val sweep = LinearGradient(
		0f, 0f, band, band * 0.34f,
		intArrayOf(title.currentTextColor, pink, Color.WHITE, pink, title.currentTextColor),
		floatArrayOf(0f, 0.38f, 0.5f, 0.62f, 1f), Shader.TileMode.CLAMP,
	)
	private val pulse = PulseHeart(copy, pink)
	private var pulsing = false

	init {
		val size = heart.bounds.width()
		val left = if (title.layoutDirection == View.LAYOUT_DIRECTION_RTL) title.paddingLeft
			else title.width - title.paddingRight - size
		val top = title.paddingTop + (title.height - title.paddingTop - title.paddingBottom - size) / 2
		val rect = Rect(left, top, left + size, top + size)
		stage.offsetDescendantRectToMyCoords(title, rect)
		pulse.bounds = rect
	}

	override fun drawAt(ms: Float) {
		val progress = ShineHeart.sweep(ms)
		if (progress < 1f) {
			matrix.setTranslate((width + 1.4f * band) * progress - 1.25f * band, title.height / 2f)
			sweep.setLocalMatrix(matrix)
			title.paint.shader = sweep
			title.invalidate()
		} else if (title.paint.shader === sweep) {
			title.paint.shader = originalShader
			title.invalidate()
		}
		val energy = ShineHeart.pulse(ms)
		if (!pulsing && energy > 0f) {
			pulsing = true
			heart.alpha = 0
			stage.overlay.add(pulse)
		}
		if (pulsing) {
			pulse.energy = energy
			pulse.invalidateSelf()
		}
	}

	override fun finish() {
		if (pulsing) {
			stage.overlay.remove(pulse)
			heart.alpha = originalAlpha
		}
		title.paint.shader = originalShader
		title.invalidate()
	}
}

private class PulseHeart(icon: Drawable, pink: Int) : LayerDrawable(arrayOf(icon)) {
	var energy = 0f
	private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		shader = RadialGradient(0f, 0f, 1f, pink, ColorUtils.setAlphaComponent(pink, 0), Shader.TileMode.CLAMP)
	}

	override fun draw(canvas: Canvas) {
		val x = bounds.exactCenterX()
		val y = bounds.exactCenterY()
		val scale = ShineHeart.scale(energy)
		val radius = bounds.width() * 0.83f * scale
		val save = canvas.save()
		canvas.translate(x, y)
		canvas.scale(radius, radius)
		glow.alpha = (150f * energy).roundToInt()
		canvas.drawCircle(0f, 0f, 1f, glow)
		canvas.restoreToCount(save)
		canvas.save()
		canvas.scale(scale, scale, x, y)
		super.draw(canvas)
		canvas.restoreToCount(save)
	}
}
