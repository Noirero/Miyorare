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

/** Canvas strokes straddle their path. The outside of the line must coincide with the cover. */
internal class AnimatedRimGeometry(width: Int, height: Int, density: Float) {
	private val shortSide = min(width, height)
	val unit = min(density, shortSide / 72f)
	val coverRadius = min(MiyorareVisualTokens.RADIUS_COVER_DP * density, shortSide / 2f)
	val strokeWidth = 2f * unit
	val inset = strokeWidth / 2f
	val right = width - inset
	val bottom = height - inset
	val radius = coverRadius - inset
}

/** Geometry, brushes and scratch storage belong to the size of a single border. */
internal class AnimatedCoverRim(
	private val style: Border,
	colors: BorderColors,
	density: Float,
	width: Int,
	height: Int,
) {
	private val geometry = AnimatedRimGeometry(width, height, density)
	private val unit = geometry.unit
	private val outline = Path().apply {
		with(geometry) { addRoundRect(inset, inset, right, bottom, radius, radius, Path.Direction.CW) }
	}

	// The original effects have a larger footprint than half a stroke. Keep their size,
	// shader coordinates and orbit independent of the line so dots clear the rounded corners.
	private val effectRadius = 2f * unit
	private val box = RectF(effectRadius, effectRadius, width - effectRadius, height - effectRadius)
	private val measure = when (style) {
		Border.SINGLE_FLOW, Border.TWIN_LIGHTS, Border.COMET, Border.TINY_STARS -> {
			val r = geometry.coverRadius - effectRadius
			PathMeasure(Path().apply { addRoundRect(box, r, r, Path.Direction.CW) }, false)
		}
		else -> PathMeasure(outline, false)
	}
	private val position = FloatArray(2)
	private val transform = Matrix()
	private val accent = colors.motionAccent
	private val shine = ColorUtils.blendARGB(accent, Color.WHITE, 0.70f)
	private val shade = ColorUtils.blendARGB(accent, Color.BLACK, 0.52f)
	private val clear = accent and 0x00FFFFFF
	private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		this.style = Paint.Style.STROKE
		strokeWidth = geometry.strokeWidth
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
				CoverSpectrum.pastel(), null)
			Border.SLIDING_SHIMMER -> LinearGradient(
				-effectRadius * 9, 0f, effectRadius * 9, effectRadius * 5,
				intArrayOf(clear, shine, clear), null, Shader.TileMode.CLAMP,
			)
			Border.BREATHING_GRADIENT -> LinearGradient(box.left, box.top, box.right, box.bottom,
				intArrayOf(shine, accent, shade, accent, shine), null, Shader.TileMode.CLAMP)
			Border.COMET -> SweepGradient(box.centerX(), box.centerY(),
				intArrayOf(shine, clear, clear, accent, shine), floatArrayOf(0f, 0.002f, 0.72f, 0.96f, 1f))
			Border.COLOR_WAVE -> LinearGradient(0f, 0f, box.width(), 0f,
				CoverSpectrum.vivid(), null, Shader.TileMode.REPEAT)
			else -> null
		}
	}
	private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = shine }
	private val dashes = Path()
	private val step = measure.length / (measure.length / (16f * unit)).roundToInt().coerceAtLeast(1)

	// Keep the three fading bands adjacent to the inside of the line.
	private val inner = if (style == Border.PULSE || style == Border.BREATHING_GRADIENT) {
		Array(3) { i ->
			val pad = geometry.strokeWidth + (0.5f + i) * unit
			val r = (geometry.coverRadius - pad).coerceAtLeast(0f)
			Path().apply { addRoundRect(pad, pad, width - pad, height - pad, r, r, Path.Direction.CW) }
		}
	} else emptyArray()
	private val glow = if (inner.isEmpty()) null else Paint(
		if (style == Border.PULSE) line else highlight,
	).apply { strokeWidth = unit * 1.25f }

	/** A null time selects a stable pose, including the two spectrums and edge lighting. */
	fun draw(canvas: Canvas, timeMs: Long?) {
		if (timeMs == null && !CoverSpectrum.keepsColour(style)) {
			stroke(canvas, 255)
			return
		}
		val time = timeMs ?: 0L
		when (style) {
			Border.SINGLE_FLOW, Border.TWIN_LIGHTS -> {
				stroke(canvas, 116)
				val fraction = phase(time, 9_000)
				light(canvas, fraction)
				if (style == Border.TWIN_LIGHTS) light(canvas, (1.5f - fraction) % 1f)
			}
			Border.ROTATING_GRADIENT -> {
				transform.setRotate(360f * phase(time, 12_000), box.centerX(), box.centerY())
				shadeEdge(canvas)
			}
			Border.SLIDING_SHIMMER -> {
				stroke(canvas, 145)
				val reach = box.width() + box.height() * 0.28f + effectRadius * 18f
				transform.setTranslate(box.left - effectRadius * 9 + reach * wave(time, 7_000), box.top)
				shadeEdge(canvas)
			}
			Border.PULSE, Border.BREATHING_GRADIENT -> {
				val strength = if (timeMs == null) 195 else intensity(time, if (style == Border.PULSE) 4_000 else 6_000)
				val brush = checkNotNull(glow)
				for (i in inner.indices) {
					brush.alpha = strength * (3 - i) / 6
					canvas.drawPath(inner[i], brush)
				}
				if (style == Border.PULSE) stroke(canvas, strength) else {
					highlight.alpha = strength
					canvas.drawPath(outline, highlight)
				}
			}
			Border.MARCHING_DASHES -> {
				stroke(canvas, 50)
				dashes.rewind()
				var start = (phase(time, 1_400) - 1f) * step
				while (start < measure.length) {
					measure.getSegment(start.coerceAtLeast(0f), min(start + step * 0.56f, measure.length), dashes, true)
					start += step
				}
				line.alpha = 255
				canvas.drawPath(dashes, line)
			}
			Border.COMET -> {
				stroke(canvas, 86)
				locate(phase(time, 8_000))
				val angle = atan2(position[1] - box.centerY(), position[0] - box.centerX())
				transform.setRotate(angle * (180f / Math.PI.toFloat()), box.centerX(), box.centerY())
				shadeEdge(canvas)
				canvas.drawCircle(position[0], position[1], effectRadius, dot)
			}
			Border.COLOR_WAVE -> {
				// Vary the direction of the wave while the spectrum travels horizontally.
				transform.setSkew(0.28f * kotlin.math.sin(phase(time, 6_000) * 2f * Math.PI.toFloat()), 0f, box.centerX(), box.centerY())
				transform.postTranslate(box.width() * phase(time, 6_000), 0f)
				shadeEdge(canvas)
			}
			Border.TINY_STARS -> {
				stroke(canvas, 116)
				val fraction = phase(time, 18_000)
				for (i in 0 until 8) {
					locate((fraction + i / 8f) % 1f)
					canvas.drawCircle(position[0], position[1], if (i % 2 == 0) effectRadius else 1.35f * unit, dot)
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
		canvas.drawCircle(position[0], position[1], effectRadius, dot)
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

internal object CoverSpectrum {
	fun pastel() = intArrayOf(0xffffa8be.toInt(), 0xffffcd9f.toInt(), 0xffffefa1.toInt(),
		0xff9ef2c6.toInt(), 0xff92ddff.toInt(), 0xffb6aeff.toInt(), 0xffefadfa.toInt(), 0xffffa8be.toInt())

	fun vivid() = intArrayOf(0xffff497b.toInt(), 0xffffa128.toInt(), 0xffffea40.toInt(),
		0xff30ed99.toInt(), 0xff23c8ff.toInt(), 0xff8b69ff.toInt(), 0xfff052df.toInt(), 0xffff497b.toInt())

	fun keepsColour(style: Border) = style == Border.ROTATING_GRADIENT || style == Border.COLOR_WAVE ||
		style == Border.PULSE || style == Border.BREATHING_GRADIENT
}
