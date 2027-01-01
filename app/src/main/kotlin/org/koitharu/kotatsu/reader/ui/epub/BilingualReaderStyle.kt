package org.koitharu.kotatsu.reader.ui.epub

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import androidx.core.graphics.ColorUtils
import org.koitharu.kotatsu.core.ui.readableActionText
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelBilingualPairRange
import kotlin.math.roundToInt

/** Apply the same paragraph geometry to full-chapter measurement and visible page slices. */
internal fun SpannableString.styleBilingualPairs(
	context: Context,
	pairs: List<NovelBilingualPairRange>,
	displayStart: Int,
	foreground: Int,
	background: Int,
) {
	val subdued = ColorUtils.blendARGB(foreground, background, 0.22f)
	val primary = context.getThemeColor(androidx.appcompat.R.attr.colorPrimary, foreground)
	val accent = readableActionText(primary, foreground, background)
	val density = context.resources.displayMetrics.density
	val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
	for (pair in pairs) {
		if (pair.translationEnd <= displayStart) continue
		if (pair.originalStart >= displayStart + length) break
		val originalStart = (pair.originalStart - displayStart).coerceAtLeast(0)
		val originalEnd = (pair.originalEnd - displayStart).coerceAtMost(length)
		if (originalStart < originalEnd) {
			setSpan(ForegroundColorSpan(subdued), originalStart, originalEnd, flags)
			setSpan(RelativeSizeSpan(0.95f), originalStart, originalEnd, flags)
		}
		val start = (pair.translationStart - displayStart).coerceAtLeast(0)
		val end = (pair.translationEnd - displayStart).coerceAtMost(length)
		if (start < end) {
			setSpan(ForegroundColorSpan(foreground), start, end, flags)
			setSpan(TranslationMarker(accent, density), start, end, flags)
		}
	}
}

internal class TranslationMarker(
	private val color: Int,
	density: Float,
) : LeadingMarginSpan, LineHeightSpan {
	private val width = 2f * density
	private val margin = (10f * density).roundToInt()
	private val gap = (4f * density).roundToInt()

	override fun getLeadingMargin(first: Boolean): Int = margin

	override fun drawLeadingMargin(
		c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
		text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout,
	) {
		// The layout supplies the paragraph direction, independently of alignment and page order.
		if (!first || start != (text as Spanned).getSpanStart(this)) return
		val left = if (dir > 0) x.toFloat() else x - width
		val y = maxOf(top.toFloat(), baseline + p.ascent())
		val oldColor = p.color
		val oldStyle = p.style
		p.color = color
		p.style = Paint.Style.FILL
		c.drawRoundRect(left, y, left + width, baseline.toFloat(), width / 2f, width / 2f, p)
		p.style = oldStyle
		p.color = oldColor
	}

	override fun chooseHeight(
		text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt,
	) {
		// The inserted newline ends the pair. Never widen wrapped lines or a clipped page end.
		if (end >= text.length || end != (text as Spanned).getSpanEnd(this) + 1) return
		fm.descent += gap
		fm.bottom += gap
	}
}
