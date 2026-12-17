package org.koitharu.kotatsu.list.ui.adapter

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.ColorDrawable
import android.view.View
import androidx.core.graphics.ColorUtils
import com.google.android.material.imageview.ShapeableImageView
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.MiyorareFavouritesVisualSpec
import org.koitharu.kotatsu.core.ui.MiyorareNeonGlassColors
import org.koitharu.kotatsu.core.ui.MiyorareVisualTokens
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.roundToInt
import org.koitharu.kotatsu.core.prefs.MiyorareFavouritesCardBorderStyle as Border

internal fun configureCoverGlow(
	glowPaint: Paint, midGlowPaint: Paint, glass: MiyorareNeonGlassColors, level: VisualEffectLevel, density: Float,
) {
	glowPaint.color = glass.cardGlow
	glowPaint.strokeWidth = density * when (level) {
		VisualEffectLevel.LIGHT -> 2.6f
		VisualEffectLevel.BALANCED -> 4.6f
		VisualEffectLevel.FULL -> 6.6f
	}
	midGlowPaint.color = ColorUtils.setAlphaComponent(
		glass.borderStrong,
		(Color.alpha(glass.borderStrong) * 0.34f).roundToInt().coerceIn(0, 255),
	)
	midGlowPaint.strokeWidth = density * when (level) {
		VisualEffectLevel.LIGHT -> 1.1f
		VisualEffectLevel.BALANCED -> 1.8f
		VisualEffectLevel.FULL -> 2.3f
	}
}

/** One border owner per opted-in cover. Its overlay stays below sibling scrims, badges and selection. */
internal class FavouritesCoverBorder(
	private val cover: ShapeableImageView,
	private val colors: BorderColors,
) : View.OnLayoutChangeListener {
	private val density = cover.resources.displayMetrics.density
	private var rim: CoverRimDrawable? = null
	val visible: Boolean get() = cover.strokeWidth > 0f || rim?.isVisible == true

	fun show(style: Border, ready: Boolean) {
		val previous = rim
		if (previous != null && previous.style != style) {
			cover.overlay.remove(previous)
			cover.removeOnLayoutChangeListener(this)
			rim = null
		}
		cover.strokeColor = if (style == Border.BOLD) colors.boldStroke else colors.originalStroke
		cover.strokeWidth = when {
			!ready || !style.hasStroke || style.customRim -> 0f
			style == Border.BOLD -> 2f * density
			else -> MiyorareFavouritesVisualSpec.MANGA_CARD_BORDER_WIDTH_DP * density
		}
		if (ready && style.customRim && rim == null) {
			val drawable = CoverRimDrawable(style, colors, density)
			drawable.setBounds(0, 0, cover.width, cover.height)
			rim = drawable
			cover.addOnLayoutChangeListener(this)
			cover.overlay.add(drawable)
		}
		rim?.setVisible(ready, false)
	}

	override fun onLayoutChange(
		v: View, left: Int, top: Int, right: Int, bottom: Int,
		oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
	) {
		rim?.setBounds(0, 0, right - left, bottom - top)
	}
}

internal class BorderColors(original: Int, accent: Int, background: Int) {
	private val surface = ColorUtils.setAlphaComponent(background, 255)
	private val dark = ColorUtils.calculateLuminance(surface) < 0.18
	private val ink = if (dark) Color.WHITE else Color.BLACK
	// Keep the original strokes exact. New edges also need to survive black-on-black custom themes.
	val originalStroke = ColorStateList.valueOf(original)
	val edge = readableEdge(original)
	val boldStroke = ColorStateList.valueOf(edge)
	val bright = mix(edge, ink, if (dark) 0.48f else 0.28f)
	val middle = mix(accent, if (dark) Color.BLACK else Color.WHITE, 0.24f)
	val tint = mix(accent, edge, 0.44f)
	val ceramic = mix(Color.BLACK, mix(tint, Color.WHITE, 0.21f), if (dark) 0.29f else 0.38f)
	val reflection = mix(ceramic, bright, if (dark) 0.29f else 0.42f)
	val gold = mix(if (dark) 0xFFFFD58A.toInt() else 0xFFEDB855.toInt(), edge, 0.12f)

	private fun readableEdge(color: Int): Int {
		if (ColorUtils.calculateContrast(color, surface) >= 3.0) return color
		for (step in 1..5) {
			val adjusted = mix(color, ink, step / 5f)
			if (ColorUtils.calculateContrast(adjusted, surface) >= 3.0) return adjusted
		}
		return ink
	}
}

private fun mix(a: Int, b: Int, amount: Float) =
	ColorUtils.setAlphaComponent(ColorUtils.blendARGB(a, b, amount), 255)

/** Build paths, colours and shaders only for a new style, palette or cover size. */
internal class CoverRimDrawable(
	val style: Border,
	private val colors: BorderColors,
	private val density: Float,
) : ColorDrawable() {
	private class Layer(val path: Path, val paint: Paint)
	private val layers = ArrayList<Layer>()
	private val rect = RectF()
	private var radius = 0f
	private var unit = 0f

	override fun draw(canvas: Canvas) {
		if (!isVisible) return
		for (i in layers.indices) {
			val layer = layers[i]
			canvas.drawPath(layer.path, layer.paint)
		}
	}

	override fun onBoundsChange(bounds: Rect) {
		super.onBoundsChange(bounds)
		layers.clear()
		if (bounds.isEmpty) return
		rect.set(bounds)
		val shortSide = min(rect.width(), rect.height())
		radius = min(MiyorareVisualTokens.RADIUS_COVER_DP * density, shortSide / 2f)
		unit = min(density, shortSide / 72f)
		with(colors) {
			when (style) {
				Border.GRADIENT -> rim(2f, Color.WHITE, diagonal(
					intArrayOf(bright, edge, middle, mix(tint, Color.WHITE, 0.34f), bright),
					floatArrayOf(0f, 0.24f, 0.53f, 0.77f, 1f),
				))
				Border.CORNER -> corners()
				Border.BEVEL -> depth(raised = true)
				Border.FILIGREE -> filigree()
				Border.SHADOWBOX -> depth(raised = false)
				Border.KINTSUGI -> ceramicBand(5f)
				Border.KINTSUGI_ATELIER -> ceramicBand(5.5f)
				Border.LACQUER_TRACE -> ceramicBand(4.5f)
				else -> error("Native strokes do not need a custom rim")
			}
		}
	}

	private fun layer(path: Path, color: Int, width: Float = 0f, shader: Shader? = null) {
		val paint = Paint(Paint.ANTI_ALIAS_FLAG)
		paint.color = color
		paint.shader = shader
		if (width > 0f) {
			paint.style = Paint.Style.STROKE
			paint.strokeWidth = width * unit
		}
		layers.add(Layer(path, paint))
	}

	private fun outline(inset: Float): Path {
		val box = RectF(rect)
		box.inset(inset, inset)
		val r = (radius - inset).coerceAtLeast(0f)
		return Path().apply { addRoundRect(box, r, r, Path.Direction.CW) }
	}

	private fun rim(width: Float, color: Int, shader: Shader? = null, inset: Float = 0f) {
		layer(outline((inset + width / 2f) * unit), color, width, shader)
	}

	private fun diagonal(stops: IntArray, positions: FloatArray) =
		LinearGradient(rect.left, rect.top, rect.right, rect.bottom, stops, positions, Shader.TileMode.CLAMP)

	// The four transitions follow the actual corners even on very short or tall cards.
	private fun directional(top: Int, left: Int, bottom: Int, right: Int): Shader {
		val a = (atan2(rect.height(), rect.width()) / (2 * Math.PI)).toFloat()
		val blend = min(0.035f, min(a, 0.25f - a) * 0.8f)
		return SweepGradient(
			rect.centerX(), rect.centerY(),
			intArrayOf(right, right, bottom, bottom, left, left, top, top, right, right),
			floatArrayOf(0f, a - blend, a + blend, 0.5f - a - blend, 0.5f - a + blend, 0.5f + a - blend,
				0.5f + a + blend, 1f - a - blend, 1f - a + blend, 1f),
		)
	}

	private fun depth(raised: Boolean) {
		val light = mix(colors.edge, Color.WHITE, 0.63f)
		val soft = mix(colors.edge, Color.WHITE, 0.26f)
		val shade = mix(colors.ceramic, colors.edge, 0.26f)
		val deep = colors.ceramic
		if (raised) {
			rim(2.5f, Color.WHITE, directional(light, soft, deep, shade))
			rim(1f, Color.WHITE, directional(0x50FFFFFF, 0x32FFFFFF, 0x66000000, 0x44000000), 2.5f)
		} else {
			rim(1.5f, Color.WHITE, directional(deep, shade, light, soft))
			// Recessed, progressively softer inset shade. No blur pass or exterior shadow.
			for (i in 0..4) {
				val dark = ColorUtils.setAlphaComponent(deep, 212 - i * 47)
				val faint = ColorUtils.setAlphaComponent(deep, (134 - i * 54).coerceAtLeast(0))
				rim(1.1f, Color.WHITE, directional(dark, dark, faint, faint), 1.5f + i)
			}
		}
	}

	private fun corners() {
		val p = Path()
		val distance = unit
		val r = (radius - distance).coerceAtLeast(0f)
		val x = maxOf(rect.width() * 0.27f, radius + unit)
		val y = maxOf(rect.height() * 0.22f, radius + unit)
		p.moveTo(x, distance)
		p.arcTo(distance, distance, distance + 2 * r, distance + 2 * r, -90f, -90f, false)
		p.lineTo(distance, y)
		layer(atCorners(p), colors.bright, 2f)
	}

	private fun atCorners(mark: Path): Path {
		val result = Path()
		val transform = Matrix()
		for (x in 0..1) for (y in 0..1) {
			transform.setScale(if (x == 0) 1f else -1f, if (y == 0) 1f else -1f)
			transform.postTranslate(if (x == 0) rect.left else rect.right, if (y == 0) rect.top else rect.bottom)
			result.addPath(mark, transform)
		}
		return result
	}

	private fun filigree() {
		rim(1f, colors.edge)
		val curl = Path().apply {
			moveTo(5f, 17f)
			cubicTo(2f, 8f, 8f, 3f, 17f, 5f)
			moveTo(17f, 5f)
			cubicTo(25f, 8f, 18f, 22f, 10f, 18f)
			cubicTo(4f, 15f, 8f, 7f, 14f, 9f)
		}
		val jewel = Path().apply {
			moveTo(12f, 9.4f)
			lineTo(14.6f, 12f)
			lineTo(12f, 14.6f)
			lineTo(9.4f, 12f)
			close()
		}
		val transform = Matrix().apply {
			setScale(unit, unit)
			val offset = (radius - 14f * unit) * 0.35f
			postTranslate(offset, offset)
		}
		curl.transform(transform)
		jewel.transform(transform)
		layer(atCorners(curl), colors.bright, 1.1f)
		layer(atCorners(jewel), colors.bright)
	}

	private fun ceramicBand(width: Float) {
		val art = style == Border.KINTSUGI_ATELIER
		val lacquer = style == Border.LACQUER_TRACE
		val base = colors.ceramic
		val shine = colors.reflection
		if (art) {
			rim(width, base)
			fun reflection(x: Float, y: Float, extent: Float) {
				rim(width, Color.WHITE, RadialGradient(
					rect.left + x * rect.width(), rect.top + y * rect.height(), extent * rect.width(),
					shine, shine and 0x00FFFFFF, Shader.TileMode.CLAMP,
				))
			}
			reflection(0.14f, 0.15f, 0.43f)
			reflection(0.78f, 0.81f, 0.45f)
		} else {
			val center = mix(base, Color.BLACK, if (lacquer) 0.50f else 0.16f)
			rim(width, Color.WHITE, diagonal(
				intArrayOf(mix(base, shine, if (lacquer) 0.3f else 0.7f), center, shine),
				floatArrayOf(0f, if (lacquer) 0.45f else 0.55f, 1f),
			))
		}
		rim(if (lacquer) 0.8f else 0.7f, mix(shine, colors.edge, 0.35f))
		val band = outline(0f).apply { op(outline(width * unit), Path.Op.DIFFERENCE) }

		// Map each approved polygon from its local box, then trim it to the ceramic.
		fun mark(points: FloatArray, x: Float, y: Float, w: Float, h: Float, angle: Float) {
			val p = Path()
			p.moveTo(points[0], points[1])
			for (i in 2 until points.size step 2) p.lineTo(points[i], points[i + 1])
			p.close()
			val map = Matrix().apply {
				setTranslate(-50f, -50f)
				postScale(w / 100f, h / 100f)
				postRotate(angle)
				postTranslate(rect.left + x, rect.top + y)
			}
			p.transform(map)
			p.op(band, Path.Op.INTERSECT)
			val shader = if (lacquer) {
				val metal = colors.gold
				val clear = metal and 0x00FFFFFF
				LinearGradient(0f, 0f, 100f, 0f,
					intArrayOf(clear, metal, mix(metal, Color.WHITE, 0.48f), metal, clear),
					floatArrayOf(0f, 0.13f, 0.36f, 0.72f, 1f), Shader.TileMode.CLAMP,
				).apply { setLocalMatrix(map) }
			} else null
			layer(p, colors.gold, shader = shader)
		}

		val w = rect.width()
		val h = rect.height()
		val mid = width * unit / 2f
		val u = unit
		when {
			lacquer -> {
				mark(TRACE, 0.465f * w, mid, 0.63f * w, 5 * u, 0f)
				mark(TRACE, 0.465f * w, h - mid, 0.71f * w, 5 * u, 180f)
				mark(TRACE, mid, 0.52f * h + mid, min(0.49f * w, 0.59f * h), 5 * u, 90f)
			}
			art -> {
				mark(BRANCH, 0.16f * w + 14 * u, mid, 28 * u, 6 * u, 2f)
				mark(BRANCH, w - mid, 0.2f * h + 3 * u, 23.8f * u, 6 * u, 90f)
				mark(BRANCH, 0.88f * w - 14 * u, h - mid, 28 * u, 6 * u, 180f)
				mark(BRANCH, mid, 0.82f * h - 3 * u, 28 * u, 6 * u, 270f)
				mark(BRANCH, mid, 0.52f * h + 3 * u, 14.56f * u, 6 * u, 90f)
			}
			else -> {
				mark(SEAM, 0.29f * w + 5.5f * u, 5 * u, 11 * u, 10 * u, 15f)
				mark(SEAM, w - 3.5f * u, 0.38f * h + 5 * u, 11 * u, 10 * u, 105f)
				mark(SEAM, 0.74f * w - 5.5f * u, h - 5 * u, 11 * u, 10 * u, 180f)
				mark(SEAM, 3.5f * u, 0.65f * h - 5 * u, 11 * u, 10 * u, 270f)
			}
		}
	}

	private companion object {
		val SEAM = floatArrayOf(35f, 0f, 48f, 0f, 33f, 28f, 72f, 49f, 47f, 75f, 75f, 100f, 59f, 100f, 33f, 76f, 56f, 50f, 19f, 27f)
		val BRANCH = floatArrayOf(
			0f, 39f, 10f, 37f, 26f, 71f, 37f, 42f, 45f, 0f, 50f, 0f, 43f, 45f, 55f, 58f, 65f, 17f, 69f, 17f, 75f, 63f,
			85f, 48f, 100f, 80f, 100f, 100f, 85f, 68f, 74f, 85f, 67f, 37f, 58f, 79f, 42f, 64f, 27f, 95f, 9f, 62f, 0f, 62f,
		)
		val TRACE = floatArrayOf(
			0f, 80f, 12f, 39f, 25f, 44f, 38f, 11f, 51f, 35f, 63f, 10f, 75f, 48f, 87f, 8f,
			100f, 65f, 87f, 37f, 75f, 81f, 63f, 40f, 51f, 64f, 38f, 39f, 25f, 73f, 12f, 67f,
		)
	}
}
