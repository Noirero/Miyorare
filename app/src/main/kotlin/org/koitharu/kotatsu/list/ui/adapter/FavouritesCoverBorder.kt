package org.koitharu.kotatsu.list.ui.adapter

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.FrameLayout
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
	private var motion: CoverBorderMotionView? = null
	val visible: Boolean
		get() = cover.strokeWidth > 0f || rim?.isVisible == true || motion?.visibility == View.VISIBLE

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
		val layer = motion
		if (layer != null && layer.style != style) {
			(cover.parent as FrameLayout).removeView(layer)
			motion = null
		}
		if (style.animated) {
			// Reserve a sibling directly above the artwork, below the existing scrim and badges.
			// Its display list can update without recording the image or rebinding the card.
			val edge = motion ?: CoverBorderMotionView(cover, style, colors).also {
				val parent = cover.parent as FrameLayout
				parent.addView(it, parent.indexOfChild(cover) + 1, FrameLayout.LayoutParams(
					FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
				))
				motion = it
			}
			edge.visibility = if (ready) View.VISIBLE else View.INVISIBLE
			return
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
	val motionAccent = readableEdge(accent)
	val boldStroke = ColorStateList.valueOf(edge)
	val bright = mix(edge, ink, if (dark) 0.48f else 0.28f)
	val middle = mix(accent, if (dark) Color.BLACK else Color.WHITE, 0.24f)
	val tint = mix(accent, edge, 0.44f)
	val ceramic = mix(Color.BLACK, mix(tint, Color.WHITE, 0.21f), if (dark) 0.29f else 0.38f)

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
				Border.SHADOWBOX -> depth(raised = false)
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
}
