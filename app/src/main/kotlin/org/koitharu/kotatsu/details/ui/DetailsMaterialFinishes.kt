package org.koitharu.kotatsu.details.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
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
			MangaDetailsVisualStyle.AURORA -> Brush.linearGradient(0f to edge(0.36f), 0.18f to clear,
				0.79f to clear, 1f to tint(0.31f), end = Offset(w, h))
			MangaDetailsVisualStyle.OBSIDIAN -> Brush.verticalGradient(
				0f to Color.White.copy(alpha = strength * if (m.dark) 0.10f else 0.78f),
				0.26f to clear, 0.69f to clear,
				1f to Color.Black.copy(alpha = strength * if (m.dark) 0.24f else 0.11f))
			MangaDetailsVisualStyle.ATELIER -> Brush.horizontalGradient(
				0f to Color.Black.copy(alpha = strength * if (m.dark) 0.30f else 0.09f),
				0.035f to edge(0.32f), 0.09f to clear, 0.83f to clear, 1f to tint(0.15f))
			MangaDetailsVisualStyle.BLOOM -> Brush.horizontalGradient(listOf(tint(0.12f), clear, edge(0.15f)))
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
			// Concentrate spectral light along the rim; the center stays quiet for text.
			val radius = min(w, h) * if (hero) 1.45f else 0.92f
			val ice = Brush.radialGradient(listOf(edge(0.47f), edge(0.15f), clear),
				point(0.03f, if (hero) 0.12f else 0.04f), radius)
			val pearl = Brush.radialGradient(listOf(tint(0.48f), tint(0.11f), clear),
				point(0.98f, if (hero) 0.24f else 0.97f), radius * 0.94f)
			val lens = Path().apply {
				moveTo(w, h * 0.40f)
				cubicTo(w * 0.96f, h * 0.87f, w * 0.83f, h * 0.93f, w * 0.66f, h)
				lineTo(w, h)
				close()
			}
			val refraction = Brush.radialGradient(
				0f to tint(0.48f), 0.32f to edge(0.38f), 0.72f to edge(0.08f), 1f to clear,
				center = point(1f, 1f), radius = min(w, h) * 0.84f)
			val fringe = Brush.linearGradient(0f to edge(0.73f), 0.38f to clear,
				0.72f to Color(0xFFFFC4D6).copy(alpha = 0.24f * strength),
				1f to tint(0.76f), end = Offset(w, h))
			onDrawBehind {
				drawRect(ice)
				drawRect(pearl)
				if (panel) drawPath(lens, refraction)
				if (!hero) drawLine(fringe, Offset(unit, h - line), Offset(w - unit, h - line), line * 1.5f)
			}
		}
		MangaDetailsVisualStyle.OBSIDIAN -> {
			// A broad diffuse light and soft edge shadow rather than a shiny inset stroke.
			val sculptedDark = m.dark && (hero || panel)
			val topLight = Color.White.copy(alpha = strength * if (sculptedDark) 0.19f else if (m.dark) 0.13f else 0.82f)
			val shade = Color.Black.copy(alpha = strength * if (sculptedDark) 0.43f else if (m.dark) 0.29f else 0.13f)
			val relief = if (sculptedDark) Brush.linearGradient(
				0f to topLight, 0.16f to topLight.copy(alpha = topLight.alpha * 0.48f),
				0.36f to clear, 0.61f to clear, 1f to shade, end = Offset(w * 0.55f, h),
			) else Brush.verticalGradient(
				0f to topLight, 0.19f to topLight.copy(alpha = topLight.alpha * 0.33f),
				0.37f to clear, 0.68f to clear, 1f to shade)
			val ambient = Brush.radialGradient(listOf(
				Color.White.copy(alpha = strength * if (sculptedDark) 0.035f else if (m.dark) 0.065f else 0.32f), clear),
				if (sculptedDark) point(0.03f, 0.07f) else point(0.13f, 0.14f),
				min(w, h) * if (sculptedDark) 0.90f else 1.20f)
			onDrawBehind {
				drawRect(relief)
				if (hero || panel) drawRect(ambient)
			}
		}
		MangaDetailsVisualStyle.CINEMATIC -> {
			// Preserve the actual artwork and let reflected light distinguish major
			// editorial surfaces from the quiet controls and chapter rows.
			val vignette = Brush.radialGradient(0f to clear, 0.63f to clear,
				1f to m.background.copy(alpha = 0.48f * strength), center = point(0.48f, 0.29f),
				radius = if (hero) h.coerceAtLeast(w) * 0.86f else w * 0.67f)
			val lighting = when {
				hero -> Brush.radialGradient(listOf(tint(0.12f), tint(0.045f), clear),
					point(0.94f, 0.04f), w * 0.82f)
				role == DetailsMaterialRole.PANEL && !m.dark -> Brush.linearGradient(
					0f to Color.White.copy(alpha = 0.40f * strength), 0.24f to clear,
					0.68f to clear, 1f to tint(0.22f), end = Offset(w * 0.72f, h),
				)
				role == DetailsMaterialRole.PANEL -> Brush.linearGradient(
					0f to tint(0.12f), 0.28f to clear, 0.62f to clear,
					1f to m.background.copy(alpha = strength * if (m.dark) 0.34f else 0.14f),
					end = Offset(w * 0.72f, h),
				)
				else -> null
			}
			val reflected = Brush.horizontalGradient(listOf(clear, tint(0.68f), clear))
			onDrawBehind {
				drawRect(vignette)
				if (lighting != null) drawRect(lighting)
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
			val count = min(if (hero) 19 else if (panel) 13 else 4, (min(w, h) / pitch).toInt())
			for (y in 0 until count) for (x in 0 until count - y) {
				val inset = (x + 0.5f + (y % 2) * 0.5f) * pitch
				val cx = if (hero) inset else w - inset
				val cy = h - (y + 0.5f) * pitch
				val r = pitch * 0.36f * (count - x - y) / count
				dots.addOval(Rect(cx - r, cy - r, cx + r, cy + r))
			}
			onDrawBehind {
				drawPath(hatch, edge(if (hero) 0.72f else 0.43f))
				drawPath(dots, edge(if (hero) 0.79f else if (panel) 0.68f else 0.50f))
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
				if (m.dark && (hero || panel)) {
					// Short parallel circuit runs stay within the panel gutters.
					moveTo(line * 6, unit * 1.65f)
					lineTo(line * 6, unit * 1.15f)
					lineTo(unit * 1.25f, line * 6)
					lineTo(min(w * 0.38f, unit * 3.9f), line * 6)
					moveTo(w - unit * 4.0f, h - line * 6)
					lineTo(w - unit * 1.25f, h - line * 6)
					lineTo(w - line * 6, h - unit * 1.15f)
				}
			}
			val darkPanel = m.dark && (hero || panel)
			val glow = Brush.radialGradient(listOf(edge(if (darkPanel) 0.32f else 0.37f), clear),
				point(if (hero) 0.03f else 1f, if (hero) 0.38f else 1f), if (hero) w * 0.74f else w * 0.35f)
			onDrawBehind {
				drawRect(glow)
				drawPath(trace, edge(if (darkPanel) 0.94f else 0.81f), style = Stroke(line))
				if (panel || hero) for (i in 0..2) {
					val x = w - unit * (2.0f + i * 0.34f)
					drawLine(tint(0.85f), Offset(x, line * 3), Offset(x - line * 2, line * 6), line)
					val lowerX = w - unit * (1.55f + i * 0.32f)
					drawLine(edge(0.56f), Offset(lowerX, h - line * 6), Offset(lowerX - line * 2, h - line * 3), line)
				}
			}
		}
		MangaDetailsVisualStyle.ROYAL -> {
			val silk = Brush.linearGradient(0f to tint(0.20f), 0.22f to clear,
				0.52f to Color.White.copy(alpha = strength * if (m.dark) 0.035f else 0.32f),
				0.74f to clear, 1f to edge(0.18f), end = Offset(w, h * 0.53f))
			val gilt = if (m.dark && (hero || panel)) Brush.horizontalGradient(
				0f to edge(0.52f), 0.20f to tint(0.96f), 0.39f to edge(0.48f),
				0.68f to tint(0.94f), 1f to edge(0.64f),
			) else Brush.horizontalGradient(listOf(edge(0.31f), tint(0.93f), edge(0.31f)))
			val tooling = Path().apply {
				moveTo(unit * 0.2f, unit * 1.43f)
				quadraticBezierTo(unit * 0.2f, unit * 0.24f, unit * 1.42f, unit * 0.21f)
				quadraticBezierTo(unit * 0.9f, unit * 0.89f, unit * 0.50f, unit * 0.55f)
				quadraticBezierTo(unit * 0.69f, unit * 0.41f, unit * 0.85f, unit * 0.48f)
				moveTo(unit * 0.37f, unit * 1.07f)
				quadraticBezierTo(unit * 0.95f, unit * 0.37f, unit * 1.62f, unit * 0.37f)
			}
			onDrawBehind {
				drawRect(silk)
				drawLine(gilt, Offset(unit, line * 3), Offset(w - unit, line * 3), line)
				if (hero || panel) {
					val ornament = if (m.dark) tint(0.95f) else edge(0.85f)
					drawPath(tooling, ornament, style = Stroke(line))
					rotate(180f, pivot = center) { drawPath(tooling, ornament, style = Stroke(line)) }
					drawLine(gilt, Offset(unit, h - line * 3), Offset(w - unit, h - line * 3), line)
				}
			}
		}
		MangaDetailsVisualStyle.ATELIER -> {
			// The page/binding has a quiet center and warmer, worn edges. Use two
			// bounded point batches for the grain rather than hundreds of stroked subpaths.
			val binding = Brush.horizontalGradient(
				0f to Color.Black.copy(alpha = strength * if (m.dark) 0.45f else 0.12f),
				0.018f to edge(0.45f), 0.044f to tint(0.18f), 0.10f to clear,
				0.82f to clear, 1f to edge(0.29f))
			val age = Brush.radialGradient(listOf(clear, clear, tint(if (m.dark) 0.13f else 0.20f)),
				center = point(0.50f, 0.46f), radius = w.coerceAtLeast(h) * 0.72f)
			val count = if (hero) 320 else if (panel) 144 else 28
			val pores = List(count) { i ->
				point(((i * 127 + 19) % 397) / 397f, ((i * 173 + 41) % 401) / 401f)
			}
			val flecks = List(count) { i ->
				point(((i * 139 + 73) % 409) / 409f, ((i * 197 + 11) % 419) / 419f)
			}
			val tooling = Path().apply {
				moveTo(unit * 0.26f, unit * 1.35f)
				cubicTo(unit * 0.28f, unit * 0.45f, unit * 0.95f, unit * 0.20f, unit * 1.42f, unit * 0.22f)
				quadraticBezierTo(unit * 1.12f, unit * 0.80f, unit * 0.60f, unit * 0.67f)
				quadraticBezierTo(unit * 0.89f, unit * 0.30f, unit * 1.13f, unit * 0.45f)
				moveTo(unit * 0.41f, unit * 1.12f)
				quadraticBezierTo(unit * 0.80f, unit * 0.87f, unit * 1.18f, unit * 0.98f)
			}
			val ribbon = Path().apply {
				val x = w - unit * 1.20f
				moveTo(x, 0f)
				lineTo(x + unit * 0.65f, 0f)
				lineTo(x + unit * 0.65f, unit * 2.35f)
				lineTo(x + unit * 0.325f, unit * 2.02f)
				lineTo(x, unit * 2.35f)
				close()
			}
			onDrawBehind {
				drawRect(binding)
				if (hero || panel) drawRect(age)
				drawPoints(pores, PointMode.Points,
					(if (m.dark) Color.Black else m.edge).copy(alpha = strength * if (m.dark) 0.37f else 0.22f),
					strokeWidth = line * 0.92f, cap = StrokeCap.Round)
				drawPoints(flecks, PointMode.Points, edge(if (m.dark) 0.20f else 0.17f),
					strokeWidth = line * 0.67f, cap = StrokeCap.Round)
				if (hero || panel) {
					drawLine(edge(0.53f), Offset(unit * 0.52f, 0f), Offset(unit * 0.52f, h), line)
					drawPath(tooling, edge(0.77f), style = Stroke(line * 0.80f))
					rotate(180f, pivot = center) { drawPath(tooling, edge(0.77f), style = Stroke(line * 0.80f)) }
				}
				if (hero) {
					drawPath(ribbon, lerp(m.surface, Color(0xFF752F2D), 0.72f))
					drawPath(ribbon, edge(0.74f), style = Stroke(line))
				}
			}
		}
		MangaDetailsVisualStyle.BLOOM -> {
			// Keep the light-mode contours. On the dark backdrop, two overlapping
			// soft color fields replace the visibly hard edge of the filled lobes.
			// Both use the existing two-draw budget; chapter decoration is unchanged.
			val softDark = hero && m.dark
			val upper = if (hero && !softDark) Path().apply {
				moveTo(0f, 0f)
				lineTo(w, 0f)
				lineTo(w, h * 0.18f)
				cubicTo(w * 0.78f, h * 0.33f, w * 0.72f, h * 0.03f, w * 0.48f, h * 0.14f)
				cubicTo(w * 0.29f, h * 0.23f, w * 0.17f, h * 0.31f, 0f, h * 0.24f)
				close()
			} else null
			val lower = if (hero && !softDark) Path().apply {
				moveTo(0f, h * 0.91f)
				cubicTo(w * 0.19f, h * 0.67f, w * 0.38f, h * 0.88f, w * 0.57f, h * 0.72f)
				cubicTo(w * 0.76f, h * 0.57f, w * 0.89f, h * 0.61f, w, h * 0.54f)
				lineTo(w, h)
				lineTo(0f, h)
				close()
			} else null
			val peach = Color(0xFFF5B68E).copy(alpha = strength * 0.20f)
			// The opposite-corner centers are far enough apart that at least one
			// field is in its low-alpha tail where they overlap, at any aspect ratio.
			val radius = min(w, h) * 1.15f
			val flow = if (softDark) Brush.radialGradient(
				0f to edge(0.26f), 0.26f to edge(0.18f), 0.52f to edge(0.06f), 1f to clear,
				center = point(0.06f, 0.91f), radius = radius,
			) else Brush.linearGradient(
				0f to edge(if (hero) 0.23f else 0.19f), 0.32f to clear,
				0.62f to tint(0.075f), 1f to peach, end = Offset(w, h),
			)
			val warm = if (softDark) Brush.radialGradient(
				0f to Color(0xFFF5B68E).copy(alpha = strength * 0.26f),
				0.28f to tint(0.18f), 0.52f to tint(0.06f), 1f to clear,
				center = point(0.94f, 0.07f), radius = radius,
			) else if (hero) Brush.linearGradient(
				0f to clear, 0.28f to tint(0.12f), 0.71f to tint(0.18f),
				1f to peach, end = Offset(w, h),
			) else null
			val lilac = if (hero || role == DetailsMaterialRole.PANEL) null else Brush.radialGradient(
				listOf(edge(0.25f), edge(0.10f), clear), point(0.16f, 1.12f), w * 0.63f)
			onDrawBehind {
				if (softDark && warm != null) {
					drawRect(flow)
					drawRect(warm)
				} else if (upper != null && lower != null && warm != null) {
					drawPath(upper, flow)
					drawPath(lower, warm)
				} else if (lilac != null) {
					drawRect(lilac)
				} else {
					drawRect(flow)
				}
			}
		}
		else -> onDrawBehind {}
	}
}
