package org.koitharu.kotatsu.details.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.LocalMiyorareVisualPalette
import kotlin.math.max
import kotlin.math.min

@Immutable
internal data class MangaDetailsMaterial(
	val style: MangaDetailsVisualStyle,
	val background: Color,
	val surface: Color,
	val ink: Color,
	val mutedInk: Color,
	val edge: Color,
	val decoration: Color,
	val accent: Color,
	val onAccent: Color,
	val selected: Color,
	val effectLevel: VisualEffectLevel,
	val dark: Boolean,
) {
	fun shape(fallback: Shape): Shape = when (style) {
		MangaDetailsVisualStyle.MANGA_INK -> RoundedCornerShape(11.dp)
		MangaDetailsVisualStyle.NEXUS -> CutCornerShape(8.dp)
		MangaDetailsVisualStyle.ATELIER, MangaDetailsVisualStyle.ROYAL -> RoundedCornerShape(13.dp)
		MangaDetailsVisualStyle.BLOOM -> RoundedCornerShape(26.dp, 18.dp, 26.dp, 18.dp)
		else -> fallback
	}
}

internal enum class DetailsMaterialRole { PANEL, CONTROL, HERO, COVER, METADATA, RANGE, CHAPTER }

internal val LocalMangaDetailsMaterial = staticCompositionLocalOf<MangaDetailsMaterial?> { null }

// Each style has independently authored light and dark materials. These are material
// colors; the user's effective theme supplies the semantic action accent.
private data class MaterialColors(val backdrop: Color, val surface: Color, val edge: Color, val ornament: Color)

private fun materialColors(style: MangaDetailsVisualStyle, dark: Boolean): MaterialColors {
	fun pair(darkColors: MaterialColors, lightColors: MaterialColors) = if (dark) darkColors else lightColors
	return when (style) {
		MangaDetailsVisualStyle.CLASSIC -> error("Classic uses the host renderer")
		MangaDetailsVisualStyle.SIGNATURE -> pair(
			MaterialColors(Color(0xFF12172B), Color(0xFF202944), Color(0xFF92C7FF), Color(0xFFD986C8)),
			MaterialColors(Color(0xFFEAF3FD), Color(0xFFF2F7FF), Color(0xFF668FBB), Color(0xFFCB85B5)),
		)
		MangaDetailsVisualStyle.AURORA -> pair(
			MaterialColors(Color(0xFF19182B), Color(0xFF282641), Color(0xFF95DDE0), Color(0xFFD3A3F4)),
			MaterialColors(Color(0xFFF1EEFD), Color(0xFFF6F5FF), Color(0xFF8D95C1), Color(0xFF65BBC2)),
		)
		MangaDetailsVisualStyle.TITANIUM -> pair(
			MaterialColors(Color(0xFF171B20), Color(0xFF272D35), Color(0xFF9BA6B3), Color(0xFFBEC8D4)),
			MaterialColors(Color(0xFFE1E6EC), Color(0xFFF0F3F6), Color(0xFF778393), Color(0xFFBBC7D4)),
		)
		MangaDetailsVisualStyle.OBSIDIAN -> pair(
			MaterialColors(Color(0xFF141416), Color(0xFF232327), Color(0xFF72737B), Color(0xFFAAA9B2)),
			MaterialColors(Color(0xFFEBE8E5), Color(0xFFF6F4F0), Color(0xFF96918D), Color(0xFFBBB4AE)),
		)
		MangaDetailsVisualStyle.CINEMATIC -> pair(
			MaterialColors(Color(0xFF1D1425), Color(0xFF302238), Color(0xFFB083AD), Color(0xFFD66391)),
			MaterialColors(Color(0xFFF6E7E9), Color(0xFFFFF1F4), Color(0xFFB87993), Color(0xFFE78DA6)),
		)
		MangaDetailsVisualStyle.MANGA_INK -> pair(
			MaterialColors(Color(0xFF111111), Color(0xFF1B1B1B), Color(0xFFECE6DA), Color(0xFFECE6DA)),
			MaterialColors(Color(0xFFEDE8D9), Color(0xFFF9F5E8), Color(0xFF26221D), Color(0xFF413832)),
		)
		MangaDetailsVisualStyle.NEXUS -> pair(
			MaterialColors(Color(0xFF061923), Color(0xFF0D2935), Color(0xFF3CCFDC), Color(0xFF2BAAC6)),
			MaterialColors(Color(0xFFE2F4F8), Color(0xFFF0FAFD), Color(0xFF127C94), Color(0xFF299ABC)),
		)
		MangaDetailsVisualStyle.ROYAL -> pair(
			MaterialColors(Color(0xFF161327), Color(0xFF242033), Color(0xFFC9A75F), Color(0xFFE4C986)),
			MaterialColors(Color(0xFFF2E8D5), Color(0xFFFFF7E5), Color(0xFF94743A), Color(0xFFC09C58)),
		)
		MangaDetailsVisualStyle.ATELIER -> pair(
			MaterialColors(Color(0xFF21160F), Color(0xFF34231A), Color(0xFFC79868), Color(0xFFB27462)),
			MaterialColors(Color(0xFFEEE0C8), Color(0xFFFFF1DA), Color(0xFF956542), Color(0xFFAD6254)),
		)
		MangaDetailsVisualStyle.BLOOM -> pair(
			MaterialColors(Color(0xFF1E2141), Color(0xFF2D3554), Color(0xFFADB5E8), Color(0xFFD690BC)),
			MaterialColors(Color(0xFFEAE8F9), Color(0xFFF8F1FD), Color(0xFF8C83B1), Color(0xFFBC88B6)),
		)
	}
}

internal fun resolveMangaDetailsMaterial(
	style: MangaDetailsVisualStyle,
	dark: Boolean,
	themeAccent: Color,
	effectLevel: VisualEffectLevel,
	amoled: Boolean = false,
): MangaDetailsMaterial? {
	if (style == MangaDetailsVisualStyle.CLASSIC) return null
	val colors = materialColors(style, dark)
	val ink = readableInk(colors.surface)
	val accent = ensureDetailsContrast(themeAccent, colors.surface, ink)
	return MangaDetailsMaterial(
		style = style,
		background = if (dark && amoled) Color.Black else colors.backdrop,
		surface = colors.surface,
		ink = ink,
		mutedInk = lerp(ink, colors.surface, 0.22f),
		edge = colors.edge,
		decoration = colors.ornament,
		accent = accent,
		onAccent = readableInk(accent),
		selected = lerp(colors.surface, accent, 0.12f),
		effectLevel = effectLevel,
		dark = dark,
	)
}

internal fun detailsContrast(first: Color, second: Color): Float {
	val a = first.luminance() + 0.05f
	val b = second.luminance() + 0.05f
	return max(a, b) / min(a, b)
}

private fun readableInk(background: Color): Color =
	if (detailsContrast(Color.White, background) >= detailsContrast(Color.Black, background)) Color.White else Color.Black

private fun ensureDetailsContrast(color: Color, surface: Color, towards: Color): Color {
	val opaque = color.copy(alpha = 1f)
	if (detailsContrast(opaque, surface) >= 4.5f) return opaque
	var low = 0f
	var high = 1f
	repeat(8) {
		val mix = (low + high) / 2f
		if (detailsContrast(lerp(opaque, towards, mix), surface) >= 4.5f) high = mix else low = mix
	}
	return lerp(opaque, towards, high)
}

@Composable
internal fun MangaDetailsMaterialTheme(
	style: MangaDetailsVisualStyle,
	content: @Composable () -> Unit,
) {
	val host = MaterialTheme.colorScheme
	val palette = LocalMiyorareVisualPalette.current
	val material = remember(style, host.background, host.primary, palette.effectLevel) {
		resolveMangaDetailsMaterial(
			style,
			dark = host.background.luminance() < 0.5f,
			themeAccent = host.primary,
			effectLevel = palette.effectLevel,
			amoled = host.background == Color.Black,
		)
	}
	// Always use the same provider and theme groups so applying another material does
	// not recreate list, selection, scroll or other screen state.
	val scheme = remember(host, material) {
		if (material == null) host else host.copy(
			primary = material.accent,
			onPrimary = material.onAccent,
			background = material.background,
			onBackground = material.ink,
			surface = material.surface,
			onSurface = material.ink,
			onSurfaceVariant = material.mutedInk,
			surfaceContainer = material.surface,
			surfaceContainerLow = material.surface,
			surfaceContainerHigh = material.surface,
			surfaceVariant = material.selected,
			outline = material.mutedInk,
			outlineVariant = material.edge,
		)
	}
	CompositionLocalProvider(LocalMangaDetailsMaterial provides material) {
		MaterialTheme(colorScheme = scheme, content = content)
	}
}

@Composable
internal fun DetailsMaterialSurface(
	modifier: Modifier = Modifier,
	shape: Shape,
	color: Color,
	contentColor: Color = contentColorFor(color),
	tonalElevation: Dp = 0.dp,
	shadowElevation: Dp = 0.dp,
	border: BorderStroke? = null,
	role: DetailsMaterialRole = DetailsMaterialRole.PANEL,
	highlighted: Boolean = false,
	onClick: (() -> Unit)? = null,
	content: @Composable () -> Unit,
) {
	val material = LocalMangaDetailsMaterial.current
	val shaped = material?.shape(shape) ?: shape
	val compact = role == DetailsMaterialRole.CHAPTER || role == DetailsMaterialRole.RANGE
	val stroke = when {
		material == null -> border
		highlighted -> BorderStroke(2.dp, material.accent)
		compact && material.style == MangaDetailsVisualStyle.MANGA_INK ->
			BorderStroke(1.dp, material.edge.copy(alpha = if (material.dark) 0.77f else 0.65f))
		compact -> BorderStroke(0.85.dp, Brush.linearGradient(
			listOf(material.edge.copy(alpha = 0.76f), material.edge.copy(alpha = 0.40f), material.decoration.copy(alpha = 0.68f)),
		))
		else -> BorderStroke(1.dp, Brush.linearGradient(
			listOf(material.edge, material.edge.copy(alpha = 0.36f), material.decoration.copy(alpha = 0.90f)),
		))
	}
	val fill = when {
		material == null -> color
		highlighted -> material.selected
		role == DetailsMaterialRole.METADATA -> lerp(material.surface, material.background, 0.24f)
		else -> material.surface
	}
	val foreground = material?.ink ?: contentColor
	val shadow = when {
		material == null -> shadowElevation
		material.effectLevel == VisualEffectLevel.LIGHT || compact -> 0.dp
		material.style == MangaDetailsVisualStyle.OBSIDIAN -> 5.dp
		role == DetailsMaterialRole.COVER -> 3.dp
		else -> 0.dp
	}
	val body: @Composable () -> Unit = {
		if (role == DetailsMaterialRole.CHAPTER) {
			content()
		} else {
			Box(Modifier.detailsMaterialDecoration(material, role = role), propagateMinConstraints = true) {
				content()
			}
		}
	}
	if (onClick == null) {
		Surface(modifier, shaped, fill, foreground, if (material == null) tonalElevation else 0.dp, shadow, stroke, body)
	} else {
		Surface(
			onClick = onClick, modifier = modifier, shape = shaped, color = fill, contentColor = foreground,
			tonalElevation = if (material == null) tonalElevation else 0.dp, shadowElevation = shadow,
			border = stroke, content = body,
		)
	}
}

/** A foreground for bare background containers, independent of the Appearance host. */
@Composable
internal fun DetailsArtworkForeground(content: @Composable () -> Unit) {
	CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, content = content)
}

/** Shared by the live backdrop and illustrative artwork. */
internal val MangaDetailsMaterial.artworkSaturation: Float
	get() = when (style) {
		MangaDetailsVisualStyle.MANGA_INK, MangaDetailsVisualStyle.TITANIUM -> 0f
		MangaDetailsVisualStyle.OBSIDIAN -> 0.40f
		MangaDetailsVisualStyle.ATELIER -> 0.55f
		else -> 1f
	}

/** Only the backdrop is tinted. The portrait cover and image request are unaffected. */
internal fun MangaDetailsMaterial.artworkScrim(): Brush {
	if (style == MangaDetailsVisualStyle.CINEMATIC) {
		// Keep the artwork visible above the content and fade back to a stable
		// reading surface before reaching the chapter list.
		val tint = lerp(background, decoration, if (dark) 0.12f else 0.08f)
		return Brush.verticalGradient(
			0f to tint.copy(alpha = if (dark) 0.69f else 0.56f),
			0.15f to background.copy(alpha = if (dark) 0.73f else 0.61f),
			0.38f to background.copy(alpha = 0.88f),
			0.64f to background,
		)
	}
	val center = when (style) {
		MangaDetailsVisualStyle.SIGNATURE, MangaDetailsVisualStyle.AURORA -> 0.34f
		MangaDetailsVisualStyle.MANGA_INK, MangaDetailsVisualStyle.ATELIER -> 0.29f
		else -> 0.22f
	}
	val tone = when (style) {
		MangaDetailsVisualStyle.ATELIER -> lerp(background, edge, 0.12f)
		MangaDetailsVisualStyle.NEXUS, MangaDetailsVisualStyle.BLOOM -> lerp(background, decoration, 0.08f)
		else -> background
	}
	return Brush.verticalGradient(
		0f to background.copy(alpha = if (style == MangaDetailsVisualStyle.MANGA_INK) 0.70f else 0.81f),
		center * 0.50f to tone.copy(alpha = if (dark) 0.74f else 0.82f),
		center to tone.copy(alpha = 0.91f),
		0.72f to background,
	)
}

/** Canvas-only treatments, cached per role and size. Repeated rows use one shallow gradient. */
internal fun Modifier.detailsMaterialDecoration(
	material: MangaDetailsMaterial?,
	hero: Boolean = false,
	role: DetailsMaterialRole = if (hero) DetailsMaterialRole.HERO else DetailsMaterialRole.PANEL,
): Modifier {
	if (material == null) return this
	return drawWithCache {
		val w = size.width.coerceAtLeast(1f)
		val h = if (role == DetailsMaterialRole.HERO) min(size.height, 600.dp.toPx()).coerceAtLeast(1f)
			else size.height.coerceAtLeast(1f)
		val area = Size(w, h)
		val strength = when (material.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.55f
			VisualEffectLevel.BALANCED -> 0.79f
			VisualEffectLevel.FULL -> 1f
		}
		val style = material.style
		val transparent = Color.Transparent
		fun rim(alpha: Float) = material.edge.copy(alpha = alpha * strength)
		fun sheen(alpha: Float) = material.decoration.copy(alpha = alpha * strength)
		fun shadow(alpha: Float) = (if (material.dark) Color.Black else material.edge).copy(alpha = alpha * strength)

		if (role == DetailsMaterialRole.CHAPTER || role == DetailsMaterialRole.RANGE) {
			val edgeLight = Brush.linearGradient(
				0f to rim(0.24f), 0.18f to rim(0.05f), 0.75f to transparent, 1f to sheen(0.14f),
				end = Offset(w, h),
			)
			onDrawBehind { drawRect(edgeLight, size = area) }
		} else {
			val brush = when (style) {
				MangaDetailsVisualStyle.SIGNATURE -> Brush.linearGradient(
					0f to rim(0.39f), 0.24f to sheen(0.11f), 0.48f to transparent,
					0.76f to shadow(0.16f), 1f to sheen(0.39f), end = Offset(w, h),
				)
				MangaDetailsVisualStyle.AURORA -> Brush.linearGradient(
					0f to sheen(0.32f), 0.16f to transparent, 0.42f to rim(0.10f),
					0.78f to transparent, 1f to rim(0.48f), end = Offset(w * 0.86f, h),
				)
				MangaDetailsVisualStyle.TITANIUM -> Brush.linearGradient(
					0f to rim(0.30f), 0.22f to shadow(0.16f), 0.46f to transparent,
					0.58f to sheen(0.34f), 0.68f to transparent, 1f to shadow(0.24f), end = Offset(w, h * 0.8f),
				)
				MangaDetailsVisualStyle.OBSIDIAN -> Brush.verticalGradient(
					0f to sheen(0.26f), 0.14f to sheen(0.04f), 0.65f to transparent, 1f to shadow(0.38f), endY = h,
				)
				MangaDetailsVisualStyle.CINEMATIC -> Brush.radialGradient(
					listOf(sheen(0.36f), rim(0.12f), transparent), Offset(w * 0.82f, h * 0.06f), max(w, h) * 0.79f,
				)
				MangaDetailsVisualStyle.MANGA_INK -> Brush.linearGradient(
					0f to rim(0.21f), 0.17f to transparent, 0.81f to transparent, 1f to rim(0.21f), end = Offset(w, h),
				)
				MangaDetailsVisualStyle.NEXUS -> Brush.radialGradient(
					listOf(rim(0.30f), transparent), Offset(w * 0.98f, h * 0.90f), max(w, h) * 0.64f,
				)
				MangaDetailsVisualStyle.ROYAL -> Brush.linearGradient(
					0f to sheen(0.27f), 0.16f to transparent, 0.76f to transparent,
					0.93f to shadow(0.19f), 1f to rim(0.26f), end = Offset(w, h),
				)
				MangaDetailsVisualStyle.ATELIER -> Brush.horizontalGradient(
					0f to shadow(0.36f), 0.05f to rim(0.23f), 0.22f to transparent,
					0.86f to transparent, 1f to sheen(0.31f), endX = w,
				)
				MangaDetailsVisualStyle.BLOOM -> Brush.radialGradient(
					listOf(sheen(0.52f), rim(0.12f), transparent), Offset(w * 0.99f, h * 0.06f), max(w, h) * 0.84f,
				)
				MangaDetailsVisualStyle.CLASSIC -> error("Classic uses host decoration")
			}
			val backdrop = role == DetailsMaterialRole.HERO
			val broad = backdrop || role == DetailsMaterialRole.PANEL
			val ribbon = if (style == MangaDetailsVisualStyle.SIGNATURE) Path().apply {
				moveTo(0f, h * 0.28f)
				cubicTo(w * 0.31f, -h * 0.06f, w * 0.74f, h * 0.37f, w, h * 0.08f)
				lineTo(w, 0f)
				lineTo(0f, 0f)
				close()
			} else null
			val prism = if (style == MangaDetailsVisualStyle.AURORA) {
				Brush.linearGradient(
					0f to rim(0.33f), 0.42f to transparent, 0.76f to sheen(0.34f), 1f to rim(0.46f),
					end = Offset(w, h),
				)
			} else null
			val facet = if (prism != null) Path().apply {
				moveTo(w * 0.60f, h)
				lineTo(w * 0.83f, h * 0.16f)
				lineTo(w, h * 0.39f)
				lineTo(w, h)
				close()
			} else null
			val circuit = if (style == MangaDetailsVisualStyle.NEXUS) Path().apply {
				moveTo(w * 0.02f, h * 0.44f)
				lineTo(w * 0.02f, h * 0.17f)
				lineTo(w * 0.09f, h * 0.06f)
				lineTo(w * 0.30f, h * 0.06f)
				moveTo(w * 0.60f, h * 0.95f)
				lineTo(w * 0.89f, h * 0.95f)
				lineTo(w * 0.97f, h * 0.78f)
			} else null
			val corner = min(18.dp.toPx(), min(w, h) * 0.32f)
			val filigree = if (style == MangaDetailsVisualStyle.ROYAL || style == MangaDetailsVisualStyle.ATELIER) Path().apply {
				moveTo(corner * 0.24f, corner)
				quadraticBezierTo(corner * 0.10f, corner * 0.17f, corner, corner * 0.24f)
				quadraticBezierTo(corner * 0.82f, corner * 0.67f, corner * 0.42f, corner * 0.43f)
			} else null
			val inkPanel = if (backdrop && style == MangaDetailsVisualStyle.MANGA_INK) Path().apply {
				moveTo(0f, h * 0.15f)
				lineTo(w * 0.42f, 0f)
				lineTo(w, 0f)
				lineTo(w, h * 0.14f)
				lineTo(w * 0.63f, h * 0.25f)
				lineTo(w * 0.28f, h * 0.20f)
				lineTo(0f, h * 0.32f)
				close()
			} else null
			val bindingRibbon = if (backdrop && style == MangaDetailsVisualStyle.ATELIER) Path().apply {
				moveTo(w * 0.90f, 0f)
				lineTo(w * 0.96f, 0f)
				lineTo(w * 0.96f, h * 0.20f)
				lineTo(w * 0.93f, h * 0.18f)
				lineTo(w * 0.90f, h * 0.20f)
				close()
			} else null
			val bloomWave = if (style == MangaDetailsVisualStyle.BLOOM) Path().apply {
				moveTo(0f, h * 0.50f)
				cubicTo(w * 0.26f, h * 0.74f, w * 0.22f, h * 0.90f, w * 0.54f, h * 0.80f)
				cubicTo(w * 0.74f, h * 0.73f, w * 0.86f, h * 0.48f, w, h * 0.56f)
				lineTo(w, h)
				lineTo(0f, h)
				close()
			} else null
			val step = 3.dp.toPx()
			val stepCount = min(if (broad) 42 else 14, (w / step).toInt())
			val line = 0.8.dp.toPx()
			onDrawBehind {
				if (!(backdrop && style == MangaDetailsVisualStyle.CINEMATIC)) drawRect(brush, size = area)
				when (style) {
					MangaDetailsVisualStyle.SIGNATURE -> {
						drawPath(checkNotNull(ribbon), rim(0.19f))
						drawLine(sheen(0.64f), Offset(w * 0.64f, h - line), Offset(w * 0.93f, h - line), line)
					}
					MangaDetailsVisualStyle.AURORA -> {
						drawPath(checkNotNull(facet), checkNotNull(prism))
						drawLine(rim(0.33f), Offset(w * 0.60f, h), Offset(w * 0.83f, h * 0.16f), line)
					}
					MangaDetailsVisualStyle.TITANIUM -> {
						for (i in 0 until stepCount) {
							val x = w - (i + 1) * step
							drawLine(sheen(if (i % 3 == 0) 0.27f else 0.12f), Offset(x, 0f),
								Offset((x + h * 0.29f).coerceAtMost(w), h * 0.42f), line * 0.65f)
						}
						drawLine(rim(0.64f), Offset(w * 0.09f, line), Offset(w * 0.91f, line), line)
					}
					MangaDetailsVisualStyle.OBSIDIAN -> {
						drawRoundRect(sheen(0.25f), Offset(line * 2, line * 2),
							Size((w - line * 4).coerceAtLeast(1f), (h - line * 4).coerceAtLeast(1f)),
							cornerRadius = CornerRadius(corner), style = Stroke(line))
					}
					MangaDetailsVisualStyle.CINEMATIC -> {
						if (!backdrop) drawLine(sheen(0.38f), Offset(w * 0.55f, h - line), Offset(w * 0.95f, h - line), line)
					}
					MangaDetailsVisualStyle.MANGA_INK -> {
						if (inkPanel != null) {
							drawPath(inkPanel, rim(0.10f))
							drawPath(inkPanel, rim(0.48f), style = Stroke(line))
						}
						for (row in 0..(if (broad) 5 else 2)) for (column in 0..(7 - row)) {
							drawCircle(rim(0.46f), step * (0.10f + row * 0.020f),
								Offset(w - (column + 1) * step * 1.35f, h - (row + 1) * step * 1.35f))
						}
						for (i in 0..(if (broad) 7 else 3)) {
							drawLine(rim(0.50f), Offset(w * (0.71f + i * 0.033f), 0f),
								Offset(w, h * (0.10f + i * 0.021f)), line * (1 + i % 2))
						}
					}
					MangaDetailsVisualStyle.NEXUS -> {
						drawPath(checkNotNull(circuit), rim(0.65f), style = Stroke(line))
						drawCircle(rim(0.75f), line * 2, Offset(w * 0.30f, h * 0.06f))
					}
					MangaDetailsVisualStyle.ROYAL -> {
						val ornament = checkNotNull(filigree)
						drawPath(ornament, rim(0.72f), style = Stroke(line))
						if (broad) rotate(180f, pivot = Offset(w / 2, h / 2)) {
							drawPath(ornament, rim(0.72f), style = Stroke(line))
						}
						drawLine(rim(0.52f), Offset(corner, corner * 0.24f), Offset(w * 0.72f, corner * 0.24f), line)
						drawCircle(sheen(0.83f), line * 2, Offset(w * 0.82f, corner * 0.24f))
					}
					MangaDetailsVisualStyle.ATELIER -> {
						drawPath(checkNotNull(filigree), sheen(0.60f), style = Stroke(line))
						if (bindingRibbon != null) {
							drawPath(bindingRibbon, shadow(0.63f))
							drawPath(bindingRibbon, rim(0.72f), style = Stroke(line))
						}
						drawLine(rim(0.50f), Offset(step * 2, h * 0.08f), Offset(step * 2, h * 0.93f), line)
						for (i in 1..min(stepCount, (h / step * 0.78f).toInt())) {
							val y = h * 0.11f + i * step
							drawLine(rim(0.59f), Offset(step, y), Offset(step * 1.55f, y + line), line)
						}
						for (i in 0 until (if (broad) stepCount else 0)) {
							val x = w - (i + 1) * step
							val y = h * (0.84f + (i * 13 % 17) * 0.008f)
							drawLine(rim(0.39f), Offset(x, y), Offset(x + line, y - line), line * 0.75f)
						}
					}
					MangaDetailsVisualStyle.BLOOM -> {
						drawOval(sheen(0.27f), Offset(w * 0.70f, -h * 0.36f), Size(w * 0.48f, h * 0.93f))
						drawPath(checkNotNull(bloomWave), rim(0.26f))
					}
					MangaDetailsVisualStyle.CLASSIC -> Unit
				}
			}
		}
	}
}
