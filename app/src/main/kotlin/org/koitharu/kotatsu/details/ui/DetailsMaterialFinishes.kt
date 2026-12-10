package org.koitharu.kotatsu.details.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import kotlin.math.min

/** Static artwork around the content. All paths and shaders are cached at their actual draw size. */
internal fun Modifier.refinedMaterialDecoration(m: MangaDetailsMaterial, role: DetailsMaterialRole): Modifier = drawWithCache {
	val w = size.width.coerceAtLeast(1f)
	val h = size.height.coerceAtLeast(1f)
	val hero = role == DetailsMaterialRole.HERO
	val panel = role == DetailsMaterialRole.PANEL || role == DetailsMaterialRole.COVER
	val row = role == DetailsMaterialRole.CHAPTER
	val strength = when (m.effectLevel) {
		VisualEffectLevel.LIGHT -> 0.52f
		VisualEffectLevel.BALANCED -> 0.80f
		VisualEffectLevel.FULL -> 1f
	}
	val line = min(1.dp.toPx(), min(w, h) / 8f)
	val unit = min(if (hero) 36.dp.toPx() else 13.dp.toPx(), min(w, h) / 4f)
	val clear = Color.Transparent
	fun edge(alpha: Float) = m.edge.copy(alpha = alpha * strength)
	fun tint(alpha: Float) = m.decoration.copy(alpha = alpha * strength)
	fun point(x: Float, y: Float) = Offset(x * w, y * h)

	// Only a single cached shader or a short rule on repeated rows. Preserve their state and icon contrast.
	if (row) {
		val gloss = when (m.style) {
			MangaDetailsVisualStyle.AURORA -> Brush.linearGradient(0f to edge(0.28f), 0.34f to clear,
				0.8f to tint(0.10f), 1f to tint(0.35f), end = Offset(w, h))
			MangaDetailsVisualStyle.OBSIDIAN -> Brush.verticalGradient(0f to edge(0.34f), 0.13f to clear,
				0.76f to clear, 1f to Color.Black.copy(alpha = 0.20f * strength))
			MangaDetailsVisualStyle.ATELIER -> Brush.horizontalGradient(0f to edge(0.46f), 0.045f to clear,
				0.87f to clear, 1f to tint(0.17f))
			MangaDetailsVisualStyle.BLOOM -> Brush.horizontalGradient(listOf(tint(0.22f), clear, edge(0.27f)))
			else -> null
		}
		onDrawBehind {
			if (gloss != null) drawRect(gloss)
			else when (m.style) {
				MangaDetailsVisualStyle.NEXUS -> drawLine(edge(0.74f), point(0.73f, 0.97f), point(0.94f, 0.97f), line)
				MangaDetailsVisualStyle.ROYAL -> drawLine(edge(0.71f), Offset(unit, line * 2), Offset(w - unit, line * 2), line * 0.66f)
				MangaDetailsVisualStyle.MANGA_INK -> drawLine(edge(0.82f), Offset(unit, h - line * 2), Offset(w - unit, h - line), line)
				else -> Unit
			}
		}
	} else when (m.style) {
		MangaDetailsVisualStyle.AURORA -> {
			// Soft spectral caustics around a clear core. Their spread follows the optical area of each surface.
			val radius = if (hero) w * 0.91f else w * 0.59f
			val ice = Brush.radialGradient(listOf(edge(0.51f), edge(0.13f), clear),
				point(if (panel) 0.92f else 0.07f, if (hero) 0.22f else 0.82f), radius)
			val pearl = Brush.radialGradient(listOf(tint(0.56f), tint(0.12f), clear),
				point(if (panel) 0.1f else 0.96f, if (hero) 0.08f else 0.11f), radius * 0.92f)
			val fringe = Brush.linearGradient(0f to edge(0.67f), 0.33f to clear,
				0.65f to Color(0xFFFFC4D6).copy(alpha = 0.26f * strength), 1f to tint(0.63f), end = Offset(w, h))
			onDrawBehind {
				drawRect(ice)
				drawRect(pearl)
				if (!hero) drawLine(fringe, Offset(unit, h - line), Offset(w - unit, h - line), line * 1.5f)
			}
		}
		MangaDetailsVisualStyle.OBSIDIAN -> {
			val relief = Brush.verticalGradient(0f to edge(if (hero) 0.18f else 0.46f), 0.10f to edge(0.13f),
				0.34f to clear, 0.70f to clear, 1f to Color.Black.copy(alpha = strength * if (hero) 0.16f else 0.32f))
			val rim = Brush.linearGradient(listOf(m.ink.copy(alpha = 0.24f * strength), clear,
				Color.Black.copy(alpha = 0.54f * strength)), end = Offset(w * 0.33f, h))
			val inset = line * 2
			val interior = Size((w - 2 * inset).coerceAtLeast(0f), (h - 2 * inset).coerceAtLeast(0f))
			onDrawBehind {
				drawRect(relief)
				if (!hero) drawRoundRect(rim, Offset(inset, inset), interior, CornerRadius(unit), style = Stroke(line * 1.5f))
			}
		}
		MangaDetailsVisualStyle.CINEMATIC -> {
			val vignette = Brush.radialGradient(0f to clear, 0.63f to clear,
				1f to m.background.copy(alpha = 0.48f * strength), center = point(0.48f, 0.29f),
				radius = if (hero) h.coerceAtLeast(w) * 0.86f else w * 0.67f)
			val reflected = Brush.horizontalGradient(listOf(clear, tint(0.56f), clear))
			onDrawBehind {
				drawRect(vignette)
				if (panel) drawLine(reflected, Offset(0f, h - line), Offset(w, h - line), line)
			}
		}
		MangaDetailsVisualStyle.MANGA_INK -> {
			// The splash illustration bleeds into the page edges; quiet interior gutters frame the type.
			val scale = if (hero) min(w * 0.52f, h * 0.35f) else unit * 2
			val hatch = Path()
			val dots = Path()
			for (i in 0 until (if (hero) 17 else if (panel) 9 else 4)) {
				val x = w - scale * (0.24f + i * 0.046f)
				val y = scale * (0.15f + (i * 7 % 11) * 0.037f)
				hatch.moveTo(x, 0f)
				hatch.lineTo(x + line * (if (i % 4 == 0) 3.4f else 1f), 0f)
				hatch.lineTo(w, y)
				hatch.close()
			}
			val pitch = if (hero) 4.dp.toPx() else 2.6.dp.toPx()
			val count = min(if (hero) 19 else if (panel) 9 else 4, (w / pitch).toInt())
			for (y in 0 until count) for (x in 0 until count - y) {
				val cx = (x + 0.5f + (y % 2) * 0.5f) * pitch
				val cy = h - (y + 0.5f) * pitch
				val r = pitch * 0.32f * (count - x - y) / count
				dots.addOval(Rect(cx - r, cy - r, cx + r, cy + r))
			}
			onDrawBehind {
				drawPath(hatch, edge(if (hero) 0.72f else 0.43f))
				drawPath(dots, edge(if (hero) 0.76f else 0.58f))
				if (panel) drawLine(edge(0.68f), Offset(unit, h - line * 2), Offset(w * 0.82f, h - line), line * 1.5f)
			}
		}
		MangaDetailsVisualStyle.NEXUS -> {
			val trace = Path().apply {
				moveTo(line * 3, unit * 1.6f)
				lineTo(line * 3, unit)
				lineTo(unit, line * 3)
				lineTo(if (hero) w * 0.38f else unit * 2.6f, line * 3)
				moveTo(w - unit * 3.2f, h - line * 3)
				lineTo(w - unit, h - line * 3)
				lineTo(w - line * 3, h - unit)
			}
			val glow = Brush.radialGradient(listOf(edge(0.37f), clear),
				point(if (hero) 0.03f else 1f, if (hero) 0.38f else 1f), if (hero) w * 0.74f else w * 0.35f)
			onDrawBehind {
				drawRect(glow)
				drawPath(trace, edge(0.81f), style = Stroke(line))
				if (panel || hero) for (i in 0..2) {
					val x = w - unit * (2.0f + i * 0.34f)
					drawLine(tint(0.85f), Offset(x, line * 3), Offset(x - line * 2, line * 6), line)
				}
			}
		}
		MangaDetailsVisualStyle.ROYAL -> {
			val silk = Brush.linearGradient(0f to tint(0.26f), 0.24f to clear, 0.64f to clear,
				1f to edge(0.21f), end = Offset(w, h * 0.53f))
			val gilt = Brush.horizontalGradient(listOf(edge(0.31f), tint(0.93f), edge(0.31f)))
			val tooling = Path().apply {
				moveTo(unit * 0.2f, unit * 1.43f)
				quadraticBezierTo(unit * 0.2f, unit * 0.24f, unit * 1.42f, unit * 0.21f)
				quadraticBezierTo(unit * 0.9f, unit * 0.89f, unit * 0.50f, unit * 0.55f)
				quadraticBezierTo(unit * 0.69f, unit * 0.41f, unit * 0.85f, unit * 0.48f)
			}
			onDrawBehind {
				drawRect(silk)
				drawLine(gilt, Offset(unit, line * 3), Offset(w - unit, line * 3), line)
				if (hero || panel) {
					drawPath(tooling, edge(0.85f), style = Stroke(line))
					rotate(180f, pivot = center) { drawPath(tooling, edge(0.85f), style = Stroke(line)) }
					drawLine(gilt, Offset(unit, h - line * 3), Offset(w - unit, h - line * 3), line)
				}
			}
		}
		MangaDetailsVisualStyle.ATELIER -> {
			val leather = Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.40f * strength),
				0.025f to edge(0.47f), 0.052f to tint(0.20f), 0.14f to clear,
				0.79f to clear, 1f to edge(0.34f))
			val grain = Path()
			val count = if (hero) 172 else if (panel) 68 else 18
			for (i in 1..count) {
				val x = ((i * 127 % 239) / 239f) * w
				val y = ((i * 173 % 251) / 251f) * h
				grain.moveTo(x, y)
				grain.lineTo(x + line * (1 + i % 4), y + line * (i % 3 - 1))
			}
			val ribbon = Path().apply {
				val x = w - unit * 1.8f
				moveTo(x, 0f)
				lineTo(x + unit, 0f)
				lineTo(x + unit, unit * 2.6f)
				lineTo(x + unit * 0.5f, unit * 2.15f)
				lineTo(x, unit * 2.6f)
				close()
			}
			onDrawBehind {
				drawRect(leather)
				drawPath(grain, edge(if (m.dark) 0.29f else 0.36f), style = Stroke(line * 0.76f))
				drawLine(edge(0.61f), Offset(unit * 0.52f, 0f), Offset(unit * 0.52f, h), line)
				if (hero) {
					drawPath(ribbon, lerp(m.surface, Color(0xFF752F2D), 0.72f))
					drawPath(ribbon, edge(0.74f), style = Stroke(line))
				}
			}
		}
		MangaDetailsVisualStyle.BLOOM -> {
			val petals = Path().apply {
				moveTo(w, if (hero) 0f else h * 0.12f)
				cubicTo(w * 0.88f, h * 0.14f, w * 0.95f, h * 0.38f, w * 0.80f, h * 0.51f)
				cubicTo(w * 0.67f, h * 0.65f, w * 0.94f, h * 0.63f, w, h * 0.85f)
				close()
			}
			val lilac = Brush.radialGradient(listOf(edge(0.64f), clear),
				point(if (hero) 0f else 0.14f, if (hero) 0.20f else 1.30f), w * 0.74f)
			val rose = Brush.linearGradient(listOf(tint(0.16f), tint(0.62f),
				Color(0xFFF5B68E).copy(alpha = 0.44f * strength)), end = Offset(w, h))
			onDrawBehind {
				drawRect(lilac)
				if (hero || panel) drawPath(petals, rose)
			}
		}
		else -> onDrawBehind {}
	}
}
