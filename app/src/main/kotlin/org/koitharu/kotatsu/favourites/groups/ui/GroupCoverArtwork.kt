package org.koitharu.kotatsu.favourites.groups.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withTranslation
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupMember

/** Use the theme's dark surface in either mode, including when the normal surface is light. */
internal class GroupPanelColors(surface: Int, inverseSurface: Int, primary: Int, inversePrimary: Int) {
	private val useInverse = ColorUtils.calculateLuminance(surface) > ColorUtils.calculateLuminance(inverseSurface)
	private val base = if (useInverse) inverseSurface else surface
	private val tint = if (useInverse) inversePrimary else primary
	val background = ColorUtils.blendARGB(base, tint, .08f).let {
		val opaque = ColorUtils.setAlphaComponent(it, 255)
		if (ColorUtils.calculateLuminance(opaque) <= .10) opaque else ColorUtils.blendARGB(opaque, Color.BLACK, .7f)
	}
	val accent = legible(tint)
	val secondary = legible(ColorUtils.blendARGB(background, Color.WHITE, .74f))

	private fun legible(color: Int): Int {
		for (step in 0..10) {
			val candidate = ColorUtils.blendARGB(ColorUtils.setAlphaComponent(color, 255), Color.WHITE, step / 10f)
			if (ColorUtils.calculateContrast(candidate, background) >= 4.5) return candidate
		}
		return Color.WHITE
	}
}

/** The cover, All and indicator share one footprint. All uses only strokes and text. */
internal class GroupCoverArtwork(
	private val width: Float,
	private val height: Float,
	private val compact: Boolean,
	members: List<LibraryGroupMember>,
	private val all: String,
	private val count: String,
	private val panel: GroupPanelColors,
) {
	private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
		typeface = Typeface.DEFAULT_BOLD
	}
	private val initials = members.map { member ->
		val title = member.displayTitle.trimStart()
		if (title.isEmpty()) "?" else title.substring(0, title.offsetByCodePoints(0, 1)).uppercase()
	}
	private val ringX = width * .5f
	private val ringY = height * if (compact) .255f else .38f
	private val radius = width * if (compact) .19f else .15f
	private val chevron = Path().apply {
		moveTo(ringX - .16f * radius, ringY - .38f * radius)
		lineTo(ringX + .22f * radius, ringY)
		lineTo(ringX - .16f * radius, ringY + .38f * radius)
	}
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
		canvas.drawColor(panel.background)
		paint.color = panel.accent
		paint.style = Paint.Style.STROKE
		paint.strokeWidth = width * if (compact) .031f else .012f
		canvas.drawCircle(ringX, ringY, radius, paint)
		paint.strokeWidth = width * if (compact) .039f else .018f
		paint.strokeCap = Paint.Cap.ROUND
		paint.strokeJoin = Paint.Join.ROUND
		canvas.drawPath(chevron, paint)
		paint.style = Paint.Style.FILL
		if (compact) {
			label(canvas, count, .5f, .62f, .26f, Color.WHITE)
		} else {
			label(canvas, all, .5f, .565f, .135f, Color.WHITE)
			label(canvas, count, .5f, .67f, .094f, panel.secondary)
		}
	}

	fun accent(active: Int): Int = if (active == pageCount - 1) panel.accent else ACCENT

	fun drawIndicator(canvas: Canvas, active: Int) {
		val gap = dot
		val length = (pageCount * 2 - 1 + .8f) * dot
		var x = (width - length) / 2
		paint.color = 0xB3000000.toInt()
		canvas.drawRoundRect(x - gap, dotY - dot, x + length + gap, dotY + dot, dot, dot, paint)
		for (i in 0 until pageCount) {
			val selected = i == active
			val right = x + if (selected) 1.8f * dot else dot
			paint.color = if (selected) accent(active) else 0xFFD3C9CE.toInt()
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
	}
}
