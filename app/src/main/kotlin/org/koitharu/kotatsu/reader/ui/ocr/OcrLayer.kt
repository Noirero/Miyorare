package org.koitharu.kotatsu.reader.ui.ocr

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import com.google.android.material.R as materialR

internal class OcrColors(context: Context, privateSpace: Boolean) {
	private val palette = context.miyorareViewPaletteFromPreferences(privateSpace)
	val surface = palette?.surface ?: context.getThemeColor(materialR.attr.colorSurface)
	val ink = palette?.onSurface ?: context.getThemeColor(materialR.attr.colorOnSurface)
	val accent = palette?.primary ?: context.getThemeColor(androidx.appcompat.R.attr.colorPrimary)
	val onAccent = palette?.onPrimary ?: context.getThemeColor(materialR.attr.colorOnPrimary)
}

/** SSIV draws the page below this drawable; the overlay owns neither the bitmap nor touch events. */
internal class OcrLayer(
	private val view: SubsamplingScaleImageView,
	private val blocks: List<Block>,
	private val colors: OcrColors,
	private val translated: Boolean,
	private val valid: () -> Boolean,
) : Drawable() {
	private val metrics = view.resources.displayMetrics
	private val dp = metrics.density
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val layouts = arrayOfNulls<StaticLayout>(blocks.size)
	private var lastScale = -1f

	override fun draw(canvas: Canvas) {
		if (!valid()) return
		if (lastScale != view.scale) {
			lastScale = view.scale
			layouts.fill(null)
		}
		blocks.forEachIndexed { i, block ->
			val a = view.sourceToViewCoord(block.left.toFloat(), block.top.toFloat()) ?: return@forEachIndexed
			val b = view.sourceToViewCoord(block.right.toFloat(), block.bottom.toFloat()) ?: return@forEachIndexed
			val box = RectF(a.x, a.y, b.x, b.y)
			if (!box.intersects(0f, 0f, view.width.toFloat(), view.height.toFloat())) return@forEachIndexed
			val label = "${i + 1}"
			paint.style = Paint.Style.STROKE
			paint.strokeWidth = 2 * dp
			paint.color = colors.accent
			canvas.drawRect(box, paint)
			paint.style = Paint.Style.FILL
			if (translated) {
				val layout = layouts[i] ?: fit("$label. ${block.text}", box).also { layouts[i] = it }
				if (layout != null) {
					paint.color = colors.surface
					canvas.drawRect(box, paint)
					canvas.save()
					canvas.clipRect(box)
					canvas.translate(box.left + 2 * dp, box.centerY() - layout.height / 2f)
					layout.draw(canvas)
					canvas.restore()
					return@forEachIndexed
				}
			}
			// Small boxes keep their number. The menu also offers the complete, scrollable text.
			paint.textSize = sp(14)
			val radius = maxOf(paint.textSize, paint.measureText(label) / 2 + 4 * dp)
			val x = box.left + radius
			val y = box.top + radius
			canvas.drawCircle(x, y, radius, paint)
			paint.color = colors.onAccent
			canvas.drawText(label, x - paint.measureText(label) / 2, y - (paint.ascent() + paint.descent()) / 2, paint)
		}
	}

	private fun sp(size: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size.toFloat(), metrics)

	private fun fit(text: String, box: RectF): StaticLayout? {
		val width = (box.width() - 4 * dp).toInt()
		if (width < sp(12) || box.height() < sp(12)) return null
		val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.ink }
		for (size in 18 downTo 12 step 2) {
			textPaint.textSize = sp(size)
			val layout = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
				.setAlignment(Layout.Alignment.ALIGN_CENTER)
				.setIncludePad(false)
				.build()
			if (layout.height <= box.height() && (0 until layout.lineCount).all { layout.getLineWidth(it) <= width }) {
				return layout
			}
		}
		return null
	}

	override fun setAlpha(alpha: Int) = Unit
	override fun setColorFilter(colorFilter: ColorFilter?) = Unit
	@Suppress("OVERRIDE_DEPRECATION")
	override fun getOpacity() = PixelFormat.TRANSLUCENT
}
