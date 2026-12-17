package org.koitharu.kotatsu.favourites.groups.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.withTranslation
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember

/** The cover, All and indicator share one footprint. No thumbnail requests are needed for All. */
internal class GroupCoverArtwork(
	private val width: Float,
	private val height: Float,
	private val compact: Boolean,
	members: List<LibraryGroupMember>,
	private val all: String,
	count: String,
) {
	private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
		typeface = Typeface.DEFAULT_BOLD
	}
	private val initials = members.map { member ->
		val title = member.displayTitle.trimStart()
		if (title.isEmpty()) "?" else title.substring(0, title.offsetByCodePoints(0, 1)).uppercase()
	}
	private val countLabel = "$count  ›"
	private val dot = width * if (compact) .076f else .037f
	private val dotY = height * if (compact) .87f else .925f
	private val pageCount = members.size + 1

	// Constructed only for a visible page without an image. Text layout is reused during drags.
	inner class TitleCover(title: String, private val index: Int) {
		private val gradient = LinearGradient(
			0f, 0f, 0f, height,
			if (index % 2 == 0) PURPLE else BLUE, null, Shader.TileMode.CLAMP,
		)
		private val layout = StaticLayout.Builder.obtain(
			title, 0, title.length,
			TextPaint(paint).apply {
				textSize = width * if (compact) .18f else .075f
				textAlign = Paint.Align.LEFT
				color = Color.WHITE
			},
			(width * .9f).toInt().coerceAtLeast(1),
		).setMaxLines(if (compact) 2 else 3)
			.setIncludePad(false)
			.setEllipsize(TextUtils.TruncateAt.END)
			.build()

		fun draw(canvas: Canvas) {
			paint.color = Color.WHITE
			paint.shader = gradient
			canvas.drawRect(0f, 0f, width, height, paint)
			paint.shader = null
			paint.color = 0x24FFFFFF
			canvas.drawCircle(.86f * width, .11f * height, .34f * width, paint)
			paint.color = 0x33000000
			canvas.drawCircle(.08f * width, .47f * height, .29f * width, paint)
			if (!compact) label(canvas, initials[index], .5f, .4f, .36f, Color.WHITE)
			val top = if (compact) (.79f * height - layout.height) / 2 else .86f * height - layout.height
			canvas.withTranslation(width * .05f, top) { layout.draw(this) }
		}
	}

	fun drawAll(canvas: Canvas) {
		canvas.drawColor(0xFF380C1C.toInt())
		if (!compact) {
			val shown = minOf(3, initials.size)
			for (i in 0 until shown) {
				val x = .5f + (i - (shown - 1) / 2f) * .195f
				val y = .125f + i * .033f
				val left = (x - .19f) * width
				val top = y * height
				val radius = width * .05f
				paint.color = BOOKS[i]
				canvas.drawRoundRect(left, top, left + .38f * width, top + .38f * height, radius, radius, paint)
				paint.style = Paint.Style.STROKE
				paint.strokeWidth = width * .007f
				paint.color = 0x66FFFFFF
				canvas.drawRoundRect(left, top, left + .38f * width, top + .38f * height, radius, radius, paint)
				paint.style = Paint.Style.FILL
				label(canvas, initials[i], x, y + .19f, .15f, Color.WHITE, .34f)
			}
			label(canvas, countLabel, .5f, .82f, .082f, 0xFFFF6591.toInt())
		}
		label(canvas, all, .5f, if (compact) .41f else .71f, if (compact) .32f else .19f, Color.WHITE)
	}

	fun drawIndicator(canvas: Canvas, active: Int) {
		val gap = dot
		val length = (pageCount * 2 - 1 + .8f) * dot
		var x = (width - length) / 2
		paint.color = 0xB3000000.toInt()
		canvas.drawRoundRect(x - gap, dotY - dot, x + length + gap, dotY + dot, dot, dot, paint)
		for (i in 0 until pageCount) {
			val selected = i == active
			val right = x + if (selected) 1.8f * dot else dot
			paint.color = if (selected) ACCENT else 0xFFD3C9CE.toInt()
			canvas.drawRoundRect(x, dotY - dot / 2, right, dotY + dot / 2, dot, dot, paint)
			x = right + gap
		}
	}

	private fun label(
		canvas: Canvas, text: String, x: Float, y: Float, size: Float, tint: Int, maxWidth: Float = .9f,
	) {
		paint.color = tint
		paint.textAlign = Paint.Align.CENTER
		paint.textSize = width * size
		val measured = paint.measureText(text)
		if (measured > width * maxWidth) paint.textSize *= width * maxWidth / measured
		canvas.drawText(text, x * width, y * height - (paint.ascent() + paint.descent()) / 2f, paint)
	}

	companion object {
		const val ACCENT = 0xFFFF2D68.toInt()
		private val PURPLE = intArrayOf(0xFF7C37EB.toInt(), 0xFFAB2889.toInt(), 0xFF300A19.toInt())
		private val BLUE = intArrayOf(0xFF0E7087.toInt(), 0xFF184FA4.toInt(), 0xFF08112F.toInt())
		private val BOOKS = intArrayOf(0xFF7937ED.toInt(), 0xFF0E7188.toInt(), 0xFFAF5005.toInt())
	}
}
