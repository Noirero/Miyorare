package org.koitharu.kotatsu.core.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnCancel
import androidx.core.animation.doOnEnd
import com.google.android.material.textview.MaterialTextView
import kotlinx.coroutines.suspendCancellableCoroutine
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.isAnimationsEnabled
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleMotion
import kotlin.coroutines.resume
import kotlin.math.roundToInt

internal fun Context.titleMotionEnabled() = isAnimationsEnabled && ValueAnimator.areAnimatorsEnabled()

/**
 * TextView retains layout, the compound icon slot, input and accessibility. Only during
 * playback does its drawing move into the enclosing heading, to allow a little overshoot.
 */
class FavouritesTitleView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : MaterialTextView(context, attrs) {
	private var clock: ValueAnimator? = null
	private val visible = Rect()
	private val underline = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
	private var iconSize = 0
	internal var motion = FavouriteTitleMotion.OFF
		set(value) {
			if (field == value) return
			stopMotion()
			field = value
			invalidate()
		}

	internal fun bindFavouritesHeart(tint: Int) {
		val density = resources.displayMetrics.density
		iconSize = (MiyorareFavouritesVisualSpec.TITLE_HEART_DP * density).roundToInt()
		val heart = context.getDrawable(R.drawable.ic_heart_outline)?.mutate()?.apply {
			setTint(tint)
			setBounds(0, 0, iconSize, iconSize)
		}
		setCompoundDrawablesRelative(null, null, heart, null)
		compoundDrawablePadding = (MiyorareFavouritesVisualSpec.TITLE_HEART_GAP_DP * density).roundToInt()
		underline.color = tint
		underline.strokeWidth = 1.5f * density
	}

	override fun onDraw(canvas: Canvas) {
		if (clock != null) return
		super.onDraw(canvas)
		if (motion.keepsUnderline) {
			val y = height - iconSize * LINE_INSET
			canvas.drawLine(compoundPaddingLeft.toFloat(), y, (width - compoundPaddingRight).toFloat(), y, underline)
		}
	}

	internal fun frame(stage: ViewGroup): FavouritesTitleFrame? {
		val textLayout = layout?.takeIf { it.width > 0 } ?: return null
		val icon = compoundDrawablesRelative[2] ?: return null
		return FavouritesTitleFrame(this, stage, textLayout, icon, underline)
	}

	internal suspend fun playCycle(stage: ViewGroup): Boolean {
		val timer = play(stage) ?: return false
		if (!timer.isStarted) return false
		return suspendCancellableCoroutine { continuation ->
			var completed = true
			timer.doOnCancel { completed = false }
			timer.doOnEnd { continuation.resume(completed) }
			continuation.invokeOnCancellation { timer.cancel() }
		}
	}

	internal fun play(stage: ViewGroup): ValueAnimator? {
		stopMotion()
		if (!motion.canPlay(context.titleMotionEnabled()) || !visibleIn(stage)) return null
		val frame = frame(stage) ?: return null
		val textLayout = layout
		val timer = ValueAnimator.ofFloat(0f, 1f).apply {
			duration = motion.durationMs
			interpolator = LinearInterpolator()
			addUpdateListener {
				if (!visibleIn(stage) || layout !== textLayout || !ValueAnimator.areAnimatorsEnabled()) {
					it.cancel()
				} else {
					frame.ms = it.animatedFraction * duration
					frame.invalidateSelf()
				}
			}
			doOnEnd {
				stage.overlay.remove(frame)
				clock = null
				invalidate()
			}
		}
		clock = timer
		stage.overlay.add(frame)
		invalidate()
		timer.start()
		return timer
	}

	internal fun stopMotion() {
		clock?.cancel() // Cancellation runs the same cleanup as completion.
	}

	override fun onDetachedFromWindow() {
		stopMotion()
		super.onDetachedFromWindow()
	}

	internal fun visibleIn(stage: ViewGroup) =
		isAttachedToWindow && windowVisibility == View.VISIBLE && isShown && stage.alpha > 0f &&
			alpha > 0f && getGlobalVisibleRect(visible) && !visible.isEmpty

	internal companion object {
		const val LINE_INSET = 0.2f
	}
}
