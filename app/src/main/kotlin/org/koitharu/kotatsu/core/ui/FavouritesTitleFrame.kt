package org.koitharu.kotatsu.core.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.TextPaint
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withSave
import org.koitharu.kotatsu.favourites.domain.FavouriteTitleMotion
import org.koitharu.kotatsu.favourites.domain.ShineHeart
import org.koitharu.kotatsu.favourites.domain.TitleTiming
import kotlin.math.min
import kotlin.math.roundToInt

/** One measured heading, in text-local coordinates. The live TextView keeps the icon slot. */
internal class FavouritesTitleFrame(
	title: FavouritesTitleView,
	stage: ViewGroup,
	private val textLayout: Layout,
	private val heart: Drawable,
	private val line: Paint,
) : ColorDrawable() {
	var ms = 0f
	private val motion = title.motion
	private val pixelsPerDp = title.resources.displayMetrics.density
	private val foreground = title.currentTextColor
	private val savedPaint = TextPaint().apply { set(textLayout.paint) }
	private val w = (title.width - title.compoundPaddingLeft - title.compoundPaddingRight).toFloat()
	private val h = title.height.toFloat()
	private val textY = (title.baseline - textLayout.getLineBaseline(0)).toFloat()
	private val size = heart.bounds.width().toFloat()
	private val heartX = if (title.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
		title.paddingLeft + size / 2 - title.compoundPaddingLeft
	} else {
		title.width - title.paddingRight - size / 2 - title.compoundPaddingLeft
	}
	private val heartY = title.paddingTop + (h - title.paddingTop - title.paddingBottom) / 2
	private val origin = Rect(0, 0, title.width, title.height).also { stage.offsetDescendantRectToMyCoords(title, it) }
	private val x = (origin.left + title.compoundPaddingLeft).toFloat()
	private val y = origin.top.toFloat()
	private val left = minOf(0f, heartX - size / 2) - pixelsPerDp * 4
	private val right = maxOf(w, heartX + size / 2) + pixelsPerDp * 4
	private val lift = min(h * 0.23f, y + textLayout.getLineBaseline(0) - title.textSize * 0.74f).coerceAtLeast(0f)
	private val pink = Color.rgb(255, 138, 189)
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val path = Path()
	private val shineMatrix = Matrix()
	private val band = w.coerceAtLeast(1f) * 0.34f
	private val shine = LinearGradient(
		-band / 2, -band * 0.17f, band / 2, band * 0.17f,
		intArrayOf(foreground, pink, Color.WHITE, pink, foreground),
		floatArrayOf(0f, 0.38f, 0.5f, 0.62f, 1f), Shader.TileMode.CLAMP,
	)
	private val glow = RadialGradient(0f, 0f, 1f, pink, ColorUtils.setAlphaComponent(pink, 0), Shader.TileMode.CLAMP)
	private val contour = when (motion) {
		FavouriteTitleMotion.HEART_TRACE, FavouriteTitleMotion.RIBBON -> HeartContour(size, line.color)
		else -> null
	}
	private val wave = if (motion == FavouriteTitleMotion.WAVE) titleClusters(textLayout) else emptyList()
	private val page = if (motion == FavouriteTitleMotion.PAGE_TURN) TitlePage(left, right, h, pixelsPerDp, heart) else null

	init {
		// Allow the top padding and horizontal margins, but never draw over the subtitle or chevron.
		val column = title.parent as ViewGroup
		val area = Rect(0, 0, column.width, column.height)
		if (column !== stage) stage.offsetDescendantRectToMyCoords(column, area)
		area.top = (origin.top - size / 2).toInt().coerceAtLeast(0)
		area.bottom = origin.bottom
		bounds = area
	}

	override fun draw(canvas: Canvas) {
		canvas.withSave {
			clipRect(bounds)
			translate(x, y)
			try {
				when (motion) {
					FavouriteTitleMotion.SHINE_HEART -> {
						letters(shineAt = sweepX())
						val pulse = ShineHeart.pulse(ms)
						icon(scale = ShineHeart.scale(pulse), energy = pulse)
					}
					FavouriteTitleMotion.SHINE_GLITCH -> glitch()
					FavouriteTitleMotion.HEART_TRACE -> {
						letters(dy = -min(lift, h * TitleTiming.traceLift(ms)))
						translate(heartX, heartY)
						contour!!.trace(this, ms)
					}
					FavouriteTitleMotion.UNDERLINE -> underline()
					FavouriteTitleMotion.CURTAIN -> curtain()
					FavouriteTitleMotion.WAVE -> wave()
					FavouriteTitleMotion.RIPPLE -> ripple()
					FavouriteTitleMotion.PAGE_TURN -> pageTurn()
					FavouriteTitleMotion.INK -> ink()
					FavouriteTitleMotion.RIBBON -> {
						withSave {
							rotate(TitleTiming.tilt(ms), 0f, h / 2)
							letters()
						}
						translate(heartX, heartY - (heartY + size) * (1f - TitleTiming.drop(ms)))
						contour!!.ribbon(this, ms)
					}
					FavouriteTitleMotion.OFF -> Unit
				}
			} finally {
				textLayout.paint.set(savedPaint)
			}
		}
	}

	private fun sweepX() = (w + 1.4f * band) * ShineHeart.sweep(ms) - 0.7f * band

	/** Draw the shaped layout itself, including its native spacing, bidi runs and line breaks. */
	private fun Canvas.letters(dx: Float = 0f, dy: Float = 0f, textColor: Int = foreground, shineAt: Float = Float.NaN) {
		textLayout.paint.apply {
			set(savedPaint)
			color = textColor
			if (textColor != foreground) clearShadowLayer()
			if (!shineAt.isNaN()) {
				shineMatrix.setTranslate(shineAt - dx, h / 2 - textY)
				shine.setLocalMatrix(shineMatrix)
				shader = shine
			}
		}
		withSave {
			translate(dx, textY + dy)
			textLayout.draw(this)
		}
	}

	private fun Canvas.icon(cx: Float = heartX, cy: Float = heartY, scale: Float = 1f, energy: Float = 0f) {
		withSave {
			translate(cx, cy)
			scale(scale, scale)
			if (energy > 0f) withSave {
				scale(size * 0.83f, size * 0.83f)
				paint.shader = glow
				paint.alpha = (150f * energy).roundToInt()
				drawCircle(0f, 0f, 1f, paint)
				paint.shader = null
			}
			translate(-size / 2, -size / 2)
			heart.draw(this)
		}
	}

	private fun Canvas.glitch() {
		val shift = TitleTiming.glitch(ms) * w
		if (shift == 0f) {
			letters(shineAt = sweepX())
		} else {
			for (i in 0..2) withSave {
				clipRect(left, i * h / 3, right, (i + 1) * h / 3)
				val dx = if (i == 1) -shift else shift
				letters(dx * 0.5f, textColor = pink)
				letters(dx * 1.35f, textColor = Color.rgb(166, 119, 248))
				letters(dx, shineAt = sweepX())
			}
		}
		icon()
	}

	private fun Canvas.underline() {
		val approach = TitleTiming.approach(ms)
		val fraction = TitleTiming.line(ms)
		val home = TitleTiming.home(ms)
		val end = w * fraction
		val baseline = h - size * FavouritesTitleView.LINE_INSET
		val arc = TitleTiming.arch(home)
		val cx = heartX * (1f - approach) + end + (heartX - end) * home
		val cy = heartY + (baseline - heartY) * (approach - home) - size * 0.42f * arc
		letters(
			dx = w * TitleTiming.underlineOffset(ms),
			dy = -min(lift, h * 0.1f * arc),
			shineAt = if (ms in 170f..710f) cx else Float.NaN,
		)
		if (end > 0f) drawLine(0f, baseline, end, baseline, line)
		icon(cx, cy, TitleTiming.underlineScale(ms))
	}

	private fun Canvas.curtain() {
		letters()
		icon()
		val slant = h * 0.48f
		val edge = left - slant + (right - left + slant) * TitleTiming.curtain(ms)
		val opacity = TitleTiming.curtainOpacity(ms)
		clipRect(left, 0f, right, h)
		path.rewind()
		path.moveTo(edge, 0f)
		path.lineTo(right + slant, 0f)
		path.lineTo(right + slant, h)
		path.lineTo(edge + slant, h)
		path.close()
		paint.color = ColorUtils.blendARGB(Color.rgb(18, 12, 24), line.color, 0.12f)
		paint.alpha = (255 * opacity).roundToInt()
		drawPath(path, paint)
		paint.color = pink
		paint.alpha = (230 * opacity).roundToInt()
		paint.strokeWidth = pixelsPerDp
		drawLine(edge, 0f, edge + slant, h, paint)
	}

	private fun Canvas.wave() {
		if (wave.isEmpty()) letters()
		for (i in wave.indices) {
			val cell = wave[i]
			val dy = -min(lift, cell.height() * TitleTiming.wave(ms, i, wave.size))
			withSave {
				clipRect(cell.left, textY + cell.top + dy, cell.right, textY + cell.bottom + dy)
				letters(dy = dy)
			}
		}
		icon()
	}

	private fun Canvas.ripple() {
		val energy = TitleTiming.ripple(ms)
		withSave {
			translate(0f, -h * 0.09f * energy)
			scale(1f + 0.042f * energy, 1f + 0.10f * energy, w, h / 2)
			letters()
		}
		ring(35, 1f)
		ring(340, 0.82f)
		icon(scale = 1f + 0.24f * energy, energy = energy)
	}

	private fun Canvas.ring(start: Int, strength: Float) {
		val p = TitleTiming.ring(ms, start)
		if (p <= 0f || p >= 1f) return
		paint.color = line.color
		paint.alpha = (200 * (1f - p) * strength).roundToInt()
		paint.style = Paint.Style.STROKE
		paint.strokeWidth = pixelsPerDp * 1.4f * (1f - p / 2)
		drawCircle(heartX, heartY, size * TitleTiming.ringRadius(p), paint)
		paint.style = Paint.Style.FILL
	}

	private fun Canvas.pageTurn() {
		letters()
		icon()
		val paper = page ?: return
		withSave {
			if (paper.draw(this, ms)) {
				letters(textColor = Color.rgb(95, 28, 62))
				paper.printHeart(this, heartX, heartY, size)
			}
		}
	}

	private fun Canvas.ink() {
		val end = left + (w - left + size * 0.36f) * TitleTiming.ink(ms)
		val opacity = TitleTiming.inkOpacity(ms)
		if (ms > 20f && opacity > 0f) {
			paint.color = Color.rgb(157, 24, 75)
			paint.strokeCap = Paint.Cap.ROUND
			// Stable bristle lengths keep the advancing edge textured without flicker.
			for (i in 0..24) {
				val y0 = h * (0.29f + i * 0.026f)
				val tip = end - size * ((i * 13) % 9) * 0.042f
				if (tip <= left) continue
				paint.strokeWidth = h * (0.03f + 0.01f * (i % 3))
				paint.alpha = ((115 + i * 17 % 76) * opacity).roundToInt()
				drawLine(left, y0, tip, y0 - h * 0.14f, paint)
				if (i % 6 == 0) drawCircle(tip + size * 0.26f, y0 - h * 0.13f, pixelsPerDp * (1f + i % 4), paint)
			}
		}
		letters()
		icon()
	}
}
