package org.koitharu.kotatsu.list.ui.adapter

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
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

/** Draw above the measured title, metadata and progress. No border layer handles input. */
internal class FavouritesCoverBorder(
	private val cover: ShapeableImageView,
	private val colors: BorderColors,
) {
	private var style: Border? = null
	private var layer: View? = null
	private val parent get() = cover.parent as FrameLayout
	val visible: Boolean get() = layer?.visibility == View.VISIBLE

	fun show(style: Border, ready: Boolean) {
		if (this.style != style) {
			layer?.let(parent::removeView)
			cover.strokeWidth = 0f
			parent.clipChildren = style != Border.SHADOWBOX
			layer = when {
				!style.hasStroke -> null
				style.animated -> CoverBorderMotionView(cover, style, colors)
				else -> StaticCoverEdge(cover, style, colors)
			}?.also {
				parent.addView(it, FrameLayout.LayoutParams(
					FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
				))
			}
			this.style = style
		}
		layer?.visibility = if (ready) View.VISIBLE else View.INVISIBLE
	}

	// The progress indicator is reparented to the cover during the first bind.
	fun finishBinding() {
		layer?.let { if (parent.getChildAt(parent.childCount - 1) !== it) it.bringToFront() }
	}

	fun setAura(color: Int) {
		(layer as? StaticCoverEdge)?.setAura(color)
	}
}

internal class StaticCoverEdge(
	private val cover: ShapeableImageView,
	private val style: Border,
	colors: BorderColors,
) : View(cover.context) {
	private val density = resources.displayMetrics.density
	private val rim = if (style.customRim) CoverRimDrawable(style, colors, density) else null
	// Match ShapeableImageView's original centred, clipped stroke on the exact same outline.
	private val stroke = if (rim == null) Paint(Paint.ANTI_ALIAS_FLAG).apply {
		this.style = Paint.Style.STROKE
		color = (if (this@StaticCoverEdge.style == Border.BOLD) colors.boldStroke else colors.originalStroke).defaultColor
		strokeWidth = (if (this@StaticCoverEdge.style == Border.BOLD) 2f
			else MiyorareFavouritesVisualSpec.MANGA_CARD_BORDER_WIDTH_DP) * density
	} else null
	internal val strokeWidth get() = stroke?.strokeWidth ?: 0f
	private val radius = MiyorareVisualTokens.RADIUS_COVER_DP * density

	init {
		importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
	}

	fun setAura(color: Int) {
		if (style == Border.SHADOWBOX && rim != null && rim.aura != color) {
			rim.aura = color
			invalidate()
		}
	}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		setMeasuredDimension(cover.measuredWidth, cover.measuredHeight)
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		rim?.setBounds(0, 0, w, h)
	}

	override fun onDraw(canvas: Canvas) {
		rim?.draw(canvas)
		if (stroke != null) canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, stroke)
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
	var aura = ShadowboxAura.NEUTRAL
		set(value) {
			field = value
			onBoundsChange(bounds)
		}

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
				Border.GRADIENT -> rim(2f, Color.WHITE,
					SweepGradient(rect.centerX(), rect.centerY(), CoverSpectrum.pastel(), null))
				Border.CORNER -> corners()
				Border.BEVEL -> bevel()
				Border.SHADOWBOX -> shadowbox()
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

	private fun bevel() {
		val light = mix(colors.edge, Color.WHITE, 0.63f)
		val soft = mix(colors.edge, Color.WHITE, 0.26f)
		val shade = mix(colors.ceramic, colors.edge, 0.26f)
		val deep = colors.ceramic
		rim(2.5f, Color.WHITE, directional(light, soft, deep, shade))
		rim(1f, Color.WHITE, directional(0x50FFFFFF, 0x32FFFFFF, 0x66000000, 0x44000000), 2.5f)
	}

	private fun shadowbox() {
		// Concentric strokes occupy only the card gutter and the inset edge. No blur pass.
		for (i in 0..3) {
			layer(outline(-(i + 0.5f) * unit), ColorUtils.setAlphaComponent(aura, 100 - i * 29), 1.15f)
		}
		val dark = mix(aura, Color.BLACK, 0.83f)
		val lip = mix(aura, Color.WHITE, 0.32f)
		rim(1.5f, Color.WHITE, directional(dark, dark, lip, aura))
		for (i in 0..4) {
			val deep = ColorUtils.setAlphaComponent(dark, 218 - i * 46)
			val soft = ColorUtils.setAlphaComponent(dark, 160 - i * 36)
			rim(1.1f, Color.WHITE, directional(deep, deep, soft, soft), 1.5f + i)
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

/** Keep text and badges clear of the selected edge. The title gradient extends beneath it. */
internal val Border.titleClearanceDp: Float get() = when (this) {
	Border.NONE -> 0f
	Border.DEFAULT, Border.THIN -> 1f
	Border.BOLD, Border.GRADIENT, Border.CORNER -> 2f
	Border.BEVEL -> 4f
	Border.SHADOWBOX, Border.PULSE, Border.BREATHING_GRADIENT -> 6.5f
	else -> 4f
}
