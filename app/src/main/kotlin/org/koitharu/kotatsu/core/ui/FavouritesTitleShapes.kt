package org.koitharu.kotatsu.core.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.icu.text.BreakIterator
import android.text.Layout
import androidx.core.graphics.withSave
import org.koitharu.kotatsu.favourites.domain.TitleTiming
import kotlin.math.roundToInt

/** Keep the actual layout's shaping and spacing, even across bidi runs and wrapped lines. */
internal fun titleClusters(layout: Layout): List<RectF> {
	val iterator = BreakIterator.getCharacterInstance()
	iterator.setText(layout.text.toString())
	val selection = Path()
	val cells = mutableListOf<RectF>()
	var start = iterator.first()
	var end = iterator.next()
	while (end != BreakIterator.DONE) {
		val line = layout.getLineForOffset(start)
		layout.getSelectionPath(start, end, selection)
		val rect = RectF()
		selection.computeBounds(rect, true)
		if (rect.width() > 0f) {
			rect.top = layout.getLineTop(line).toFloat()
			rect.bottom = layout.getLineBottom(line).toFloat()
			cells.add(rect)
		}
		start = end
		end = iterator.next()
	}
	cells.sortWith(compareBy({ it.top }, { it.left }))
	// A shaped ligature may map adjacent offsets to the same visual interval.
	val result = mutableListOf<RectF>()
	for (cell in cells) {
		val last = result.lastOrNull()
		if (last != null && last.top == cell.top && cell.left < last.right - 0.5f) {
			last.union(cell)
		} else {
			result.add(cell)
		}
	}
	return result
}

/** Matching cubic segments start at the bottom tip and follow the two lobes. */
internal class HeartContour(private val size: Float, private val tint: Int) {
	private val path = Path()
	private val partial = Path()
	private val tip = FloatArray(2)
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		strokeCap = Paint.Cap.ROUND
		strokeJoin = Paint.Join.ROUND
		strokeWidth = 0.081f * size
	}
	private val measure = PathMeasure().apply {
		build(1f)
		setPath(path, true)
	}

	private fun build(p: Float) {
		fun point(i: Int) = (RIBBON[i] + p * (HEART[i] - RIBBON[i])) * size
		path.rewind()
		path.moveTo(point(0), point(1))
		for (i in 2 until HEART.size step 6) {
			path.cubicTo(point(i), point(i + 1), point(i + 2), point(i + 3), point(i + 4), point(i + 5))
		}
		path.close()
	}

	fun trace(canvas: Canvas, ms: Float) {
		paint.color = tint
		paint.style = Paint.Style.STROKE
		paint.alpha = 46
		canvas.drawPath(path, paint)
		val distance = measure.length * TitleTiming.trace(ms)
		if (distance <= 0f) return
		partial.rewind()
		measure.getSegment(0f, distance, partial, true)
		paint.alpha = 255
		canvas.drawPath(partial, paint)
		measure.getPosTan(distance, tip, null)
		spark(canvas, tip[0], tip[1], TitleTiming.traceGlow(ms))
	}

	fun ribbon(canvas: Canvas, ms: Float) {
		val p = TitleTiming.morph(ms)
		build(p)
		paint.style = Paint.Style.FILL
		paint.color = Color.rgb(165, 35, 88)
		paint.alpha = (240 * (1f - p)).roundToInt()
		canvas.drawPath(path, paint)
		paint.style = Paint.Style.STROKE
		paint.color = tint
		canvas.drawPath(path, paint)
		spark(canvas, size * 0.31f, -size * 0.32f, TitleTiming.arch(TitleTiming.phase(ms, 680, 850)))
	}

	private fun spark(canvas: Canvas, x: Float, y: Float, energy: Float) {
		paint.style = Paint.Style.FILL
		paint.color = tint
		paint.alpha = (90 * energy).roundToInt()
		canvas.drawCircle(x, y, size * 0.15f, paint)
		paint.color = Color.WHITE
		paint.alpha = (255 * energy).roundToInt()
		canvas.drawCircle(x, y, size * 0.066f, paint)
	}

	private companion object {
		val HEART = floatArrayOf(
			0f, 0.306f,
			-0.12f, 0.20f, -0.375f, 0.015f, -0.375f, -0.16f,
			-0.375f, -0.27f, -0.29f, -0.35f, -0.188f, -0.35f,
			-0.107f, -0.35f, -0.035f, -0.3f, 0f, -0.23f,
			0.035f, -0.3f, 0.107f, -0.35f, 0.188f, -0.35f,
			0.29f, -0.35f, 0.375f, -0.27f, 0.375f, -0.16f,
			0.375f, 0.015f, 0.12f, 0.20f, 0f, 0.306f,
		)
		val RIBBON = floatArrayOf(
			0f, 0.17f,
			-0.10f, 0.25f, -0.2f, 0.33f, -0.29f, 0.4f,
			-0.29f, 0.12f, -0.29f, -0.16f, -0.29f, -0.44f,
			-0.2f, -0.44f, -0.10f, -0.44f, 0f, -0.44f,
			0.10f, -0.44f, 0.2f, -0.44f, 0.29f, -0.44f,
			0.29f, -0.16f, 0.29f, 0.12f, 0.29f, 0.4f,
			0.2f, 0.33f, 0.10f, 0.25f, 0f, 0.17f,
		)
	}
}

/** A small perspective plane anchored on its left edge, with a curved lifted edge and shadow. */
internal class TitlePage(
	private val left: Float,
	private val right: Float,
	private val height: Float,
	private val density: Float,
	heart: Drawable,
) {
	private val source = floatArrayOf(left, 0f, right, 0f, right, height, left, height)
	private val corners = source.copyOf()
	private val projection = Matrix()
	private val sheet = Path()
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val paper = LinearGradient(
		left, 0f, right, 0f,
		intArrayOf(0xFFFFF1EB.toInt(), 0xFFF7E6DD.toInt(), 0xFFEACED2.toInt(), 0xFFFFEBE2.toInt()),
		floatArrayOf(0f, 0.75f, 0.94f, 1f), Shader.TileMode.CLAMP,
	)
	private val printedHeart = heart.constantState?.newDrawable()?.mutate()?.apply {
		bounds = heart.bounds
		setTint(Color.rgb(148, 39, 86))
	}

	/** Leaves the canvas in page space so the same shaped title is printed on the paper. */
	fun draw(canvas: Canvas, ms: Float): Boolean {
		val entry = TitleTiming.paperIn(ms)
		val turn = TitleTiming.turn(ms)
		val width = right - left
		if (entry <= 0f || (1f - turn) * width < 0.5f) return false
		val lift = TitleTiming.arch(turn)
		val edge = right - width * turn
		val rise = height * 0.16f * lift
		canvas.clipRect(right - entry * width, -height, right + density * 6, height)
		paint.color = 0x590E071D
		canvas.drawRect(edge, -rise, edge + density * (2f + 4f * lift), height, paint)

		corners[2] = edge
		corners[3] = -rise
		corners[4] = edge
		corners[5] = height - rise * 0.28f
		if (!projection.setPolyToPoly(source, 0, corners, 0, 4)) return false
		canvas.concat(projection)
		sheet.rewind()
		sheet.moveTo(left, 0f)
		sheet.quadTo((left + right) / 2, rise * 0.36f, right, 0f)
		sheet.quadTo(right - rise * 0.9f, height / 2, right, height)
		sheet.lineTo(left, height)
		sheet.close()
		paint.color = Color.WHITE
		paint.shader = paper
		canvas.drawPath(sheet, paint)
		paint.shader = null
		paint.color = 0x50A0476B
		paint.strokeWidth = density
		canvas.drawLine(left + density * 3, 0f, left + density * 3, height, paint)
		canvas.clipPath(sheet)
		return true
	}

	fun printHeart(canvas: Canvas, cx: Float, cy: Float, size: Float) {
		canvas.withSave {
			translate(cx - size / 2, cy - size / 2)
			printedHeart?.draw(this)
		}
	}
}
