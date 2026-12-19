package org.koitharu.kotatsu.list.ui.adapter

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import androidx.core.graphics.ColorUtils
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle as Border

/** Geometry, brushes and scratch storage belong to the size of a single border. */
internal class AnimatedCoverRim(
	private val style: Border,
	colors: BorderColors,
	density: Float,
	width: Int,
	height: Int,
) {
	private val unit = min(density, min(width, height) / 72f)
	private val inset = 2f * unit
	private val box = RectF(inset, inset, width - inset, height - inset)
	private val outline = Path().apply {
		val radius = min(MiyorareVisualTokens.RADIUS_COVER_DP * density, min(width, height) / 2f) - inset
		addRoundRect(box, radius, radius, Path.Direction.CW)
	}
	private val measure = PathMeasure(outline, false)
	private val position = FloatArray(2)
	private val transform = Matrix()
	private val accent = colors.motionAccent
	private val shine = ColorUtils.blendARGB(accent, Color.WHITE, 0.70f)
	private val shade = ColorUtils.blendARGB(accent, Color.BLACK, 0.52f)
	private val clear = accent and 0x00FFFFFF
	private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		this.style = Paint.Style.STROKE
		strokeWidth = 2f * unit
		color = accent
	}
	private val highlight = Paint(line).apply {
		color = shine
		strokeCap = Paint.Cap.ROUND
		shader = when (this@AnimatedCoverRim.style) {
			Border.SINGLE_FLOW, Border.TWIN_LIGHTS -> RadialGradient(
				0f, 0f, box.width() * 0.24f, intArrayOf(shine, accent, clear),
				floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP,
			)
			Border.ROTATING_GRADIENT -> SweepGradient(box.centerX(), box.centerY(),
				intArrayOf(accent, shade, accent, shine, accent), null)
			Border.SLIDING_SHIMMER -> LinearGradient(
				-inset * 9, 0f, inset * 9, inset * 5,
				intArrayOf(clear, shine, clear), null, Shader.TileMode.CLAMP,
			)
			Border.BREATHING_GRADIENT -> LinearGradient(box.left, box.top, box.right, box.bottom,
				intArrayOf(shine, accent, shade, accent, shine), null, Shader.TileMode.CLAMP)
			Border.COMET -> SweepGradient(box.centerX(), box.centerY(),
				intArrayOf(shine, clear, clear, accent, shine), floatArrayOf(0f, 0.002f, 0.72f, 0.96f, 1f))
			Border.COLOR_WAVE -> LinearGradient(0f, 0f, box.width(), 0f,
				intArrayOf(accent, shine, accent, shade, accent), null, Shader.TileMode.REPEAT)
			else -> null
		}
	}
	private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = shine }
	private val dashes = Path()
	private val step = measure.length / (measure.length / (16f * unit)).roundToInt().coerceAtLeast(1)

	/** A null time is the plain accent outline used with reduced motion. */
	fun draw(canvas: Canvas, timeMs: Long?) {
		if (timeMs == null) {
			stroke(canvas, 255)
			return
		}
		when (style) {
			Border.SINGLE_FLOW, Border.TWIN_LIGHTS -> {
				stroke(canvas, 116)
				val fraction = phase(timeMs, 9_000)
				light(canvas, fraction)
				if (style == Border.TWIN_LIGHTS) light(canvas, (1.5f - fraction) % 1f)
			}
			Border.ROTATING_GRADIENT -> {
				transform.setRotate(360f * phase(timeMs, 12_000), box.centerX(), box.centerY())
				shadeEdge(canvas)
			}
			Border.SLIDING_SHIMMER -> {
				stroke(canvas, 145)
				val reach = box.width() + box.height() * 0.28f + inset * 18f
				transform.setTranslate(box.left - inset * 9 + reach * wave(timeMs, 7_000), box.top)
				shadeEdge(canvas)
			}
			Border.PULSE -> stroke(canvas, intensity(timeMs, 4_000))
			Border.MARCHING_DASHES -> {
				stroke(canvas, 50)
				dashes.rewind()
				var start = (phase(timeMs, 1_400) - 1f) * step
				while (start < measure.length) {
					measure.getSegment(start.coerceAtLeast(0f), min(start + step * 0.56f, measure.length), dashes, true)
					start += step
				}
				line.alpha = 255
				canvas.drawPath(dashes, line)
			}
			Border.BREATHING_GRADIENT -> {
				highlight.alpha = intensity(timeMs, 6_000)
				canvas.drawPath(outline, highlight)
			}
			Border.COMET -> {
				stroke(canvas, 86)
				locate(phase(timeMs, 8_000))
				val angle = atan2(position[1] - box.centerY(), position[0] - box.centerX())
				transform.setRotate(angle * (180f / Math.PI.toFloat()), box.centerX(), box.centerY())
				shadeEdge(canvas)
				canvas.drawCircle(position[0], position[1], inset, dot)
			}
			Border.COLOR_WAVE -> {
				transform.setTranslate(box.width() * phase(timeMs, 6_000), 0f)
				shadeEdge(canvas)
			}
			Border.TINY_STARS -> {
				stroke(canvas, 116)
				val fraction = phase(timeMs, 18_000)
				for (i in 0 until 8) {
					locate((fraction + i / 8f) % 1f)
					canvas.drawCircle(position[0], position[1], if (i % 2 == 0) inset else 1.35f * unit, dot)
				}
			}
			else -> error("Expected an animated cover border")
		}
	}

	private fun stroke(canvas: Canvas, alpha: Int) {
		line.alpha = alpha
		canvas.drawPath(outline, line)
	}

	private fun locate(fraction: Float) {
		measure.getPosTan(measure.length * fraction, position, null)
	}

	private fun light(canvas: Canvas, fraction: Float) {
		locate(fraction)
		transform.setTranslate(position[0], position[1])
		shadeEdge(canvas)
		canvas.drawCircle(position[0], position[1], inset, dot)
	}

	private fun shadeEdge(canvas: Canvas) {
		checkNotNull(highlight.shader).setLocalMatrix(transform)
		canvas.drawPath(outline, highlight)
	}

	private fun phase(timeMs: Long, periodMs: Long) = (timeMs % periodMs).toFloat() / periodMs
	private fun wave(timeMs: Long, periodMs: Long) =
		(0.5 - 0.5 * cos(2 * Math.PI * phase(timeMs, periodMs))).toFloat()

	private fun intensity(timeMs: Long, periodMs: Long) = 80 + (175 * wave(timeMs, periodMs)).roundToInt()
}
