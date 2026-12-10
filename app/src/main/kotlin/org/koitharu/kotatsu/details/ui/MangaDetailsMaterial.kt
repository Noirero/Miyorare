package org.koitharu.kotatsu.details.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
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
) {
	fun shape(fallback: Shape): Shape = when (style) {
		MangaDetailsVisualStyle.MANGA_INK -> RoundedCornerShape(11.dp)
		MangaDetailsVisualStyle.NEXUS -> CutCornerShape(8.dp)
		MangaDetailsVisualStyle.ATELIER, MangaDetailsVisualStyle.ROYAL -> RoundedCornerShape(13.dp)
		MangaDetailsVisualStyle.BLOOM -> RoundedCornerShape(26.dp, 18.dp, 26.dp, 18.dp)
		else -> fallback
	}
}

internal enum class DetailsMaterialRole { PANEL, CONTROL, CHAPTER }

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
	content: @Composable () -> Unit,
) {
	val material = LocalMangaDetailsMaterial.current
	val shaped = material?.shape(shape) ?: shape
	val stroke = when {
		material == null -> border
		highlighted -> BorderStroke(2.dp, material.accent)
		else -> BorderStroke(
			if (role == DetailsMaterialRole.CHAPTER) 0.75.dp else 1.dp,
			material.edge.copy(alpha = if (role == DetailsMaterialRole.CHAPTER) 0.52f else 0.84f),
		)
	}
	Surface(
		modifier = modifier,
		shape = shaped,
		color = if (material == null) color else if (highlighted) material.selected else material.surface,
		contentColor = material?.ink ?: contentColor,
		tonalElevation = if (material == null) tonalElevation else 0.dp,
		shadowElevation = if (material == null) shadowElevation else if (
			material.style == MangaDetailsVisualStyle.OBSIDIAN &&
			role == DetailsMaterialRole.PANEL &&
			material.effectLevel != VisualEffectLevel.LIGHT
		) 4.dp else 0.dp,
		border = stroke,
	) {
		if (role == DetailsMaterialRole.CHAPTER) {
			content()
		} else {
			Box(Modifier.detailsMaterialDecoration(material), propagateMinConstraints = true) {
				content()
			}
		}
	}
}

/** A cached paint layer on panels or artwork. Chapter rows never use this layer. */
internal fun Modifier.detailsMaterialDecoration(material: MangaDetailsMaterial?, hero: Boolean = false): Modifier {
	if (material == null) return this
	return drawWithCache {
		val strength = when (material.effectLevel) {
			VisualEffectLevel.LIGHT -> 0.55f
			VisualEffectLevel.BALANCED -> 0.78f
			VisualEffectLevel.FULL -> 1f
		}
		val width = size.width
		val height = if (hero) min(size.height, 420.dp.toPx()) else size.height
		val rim = material.edge
		val ornament = material.decoration
		val transparent = Color.Transparent
		val w = width.coerceAtLeast(1f)
		val h = height.coerceAtLeast(1f)
		val brush = when (material.style) {
			MangaDetailsVisualStyle.SIGNATURE -> Brush.linearGradient(
				0f to rim.copy(alpha = 0.17f * strength),
				0.27f to transparent,
				0.73f to transparent,
				1f to ornament.copy(alpha = 0.18f * strength),
				end = Offset(w, h),
			)
			MangaDetailsVisualStyle.AURORA -> Brush.radialGradient(
				listOf(ornament.copy(alpha = 0.20f * strength), rim.copy(alpha = 0.12f * strength), transparent),
				center = Offset(w * 0.82f, h * 0.16f),
				radius = max(w, h) * 0.78f,
			)
			MangaDetailsVisualStyle.TITANIUM -> Brush.linearGradient(
				0f to ornament.copy(alpha = 0.19f * strength), 0.35f to transparent,
				0.56f to rim.copy(alpha = 0.11f * strength), 0.69f to transparent,
				1f to ornament.copy(alpha = 0.10f * strength), end = Offset(w, h * 0.8f),
			)
			MangaDetailsVisualStyle.OBSIDIAN -> Brush.verticalGradient(
				listOf(ornament.copy(alpha = 0.11f * strength), transparent, material.background.copy(alpha = 0.26f * strength)),
				endY = h,
			)
			MangaDetailsVisualStyle.CINEMATIC -> Brush.verticalGradient(
				0f to ornament.copy(alpha = 0.11f * strength), 0.40f to transparent,
				1f to material.background.copy(alpha = 0.45f * strength), endY = h,
			)
			MangaDetailsVisualStyle.ATELIER -> Brush.linearGradient(
				listOf(ornament.copy(alpha = 0.14f * strength), transparent, rim.copy(alpha = 0.12f * strength)),
				end = Offset(w, h),
			)
			else -> null
		}
		val leftCorner = Path().apply {
			moveTo(w * 0.02f, h * 0.32f)
			lineTo(w * 0.02f, h * 0.10f)
			lineTo(w * 0.09f, h * 0.03f)
			lineTo(w * 0.22f, h * 0.03f)
		}
		onDrawBehind {
			if (brush != null) drawRect(brush, size = Size(w, h))
			when (material.style) {
				MangaDetailsVisualStyle.TITANIUM -> {
					// Restrict the brushed grain to the highlight edge, away from content.
					val step = 2.dp.toPx()
					for (n in 0..7) drawLine(ornament.copy(alpha = 0.14f * strength),
						Offset(w * 0.70f + n * step, 0f), Offset(w, h * 0.12f - n * step * 0.35f),
						strokeWidth = 0.6.dp.toPx())
				}
				MangaDetailsVisualStyle.MANGA_INK -> {
					// Editorial halftone in the corners and speed lines in the artwork.
					val step = 5.dp.toPx()
					for (row in 0..4) for (column in 0..(6 - row)) {
						drawCircle(rim.copy(alpha = 0.23f * strength), step * (0.17f + row * 0.02f),
							Offset(w - (column + 1) * step, h - (row + 1) * step))
					}
					if (hero) for (line in 0..5) {
						drawLine(rim.copy(alpha = 0.23f * strength), Offset(w * 0.57f, h * (0.13f + line * 0.018f)),
							Offset(w, h * (0.03f + line * 0.022f)), strokeWidth = 1.dp.toPx())
					}
				}
				MangaDetailsVisualStyle.NEXUS -> {
					drawPath(leftCorner, rim.copy(alpha = 0.44f * strength),
						style = Stroke(1.dp.toPx()))
					drawLine(rim.copy(alpha = 0.42f * strength), Offset(w * 0.72f, h * 0.96f),
						Offset(w * 0.95f, h * 0.96f), strokeWidth = 1.dp.toPx())
				}
				MangaDetailsVisualStyle.ROYAL -> {
					drawPath(leftCorner, rim.copy(alpha = 0.42f * strength),
						style = Stroke(1.dp.toPx()))
					for (n in 0..2) drawCircle(rim.copy(alpha = 0.56f * strength), 1.4.dp.toPx(),
						Offset(w * 0.92f - n * 5.dp.toPx(), h * 0.11f))
				}
				MangaDetailsVisualStyle.ATELIER -> {
					// A binding edge and corner stitches echo both collector-book references.
					drawLine(rim.copy(alpha = 0.40f * strength), Offset(w * 0.036f, h * 0.16f),
						Offset(w * 0.036f, h * 0.84f), strokeWidth = 1.dp.toPx())
					for (n in 0..4) drawLine(rim.copy(alpha = 0.47f * strength),
						Offset(w * 0.89f + n * 4.dp.toPx(), h * 0.91f),
						Offset(w * 0.89f + n * 4.dp.toPx() + 2.dp.toPx(), h * 0.87f),
						strokeWidth = 0.7.dp.toPx())
				}
				MangaDetailsVisualStyle.BLOOM -> {
					drawOval(ornament.copy(alpha = 0.15f * strength), topLeft = Offset(w * 0.67f, -h * 0.34f),
						size = Size(w * 0.48f, h * 0.83f))
					drawOval(rim.copy(alpha = 0.13f * strength), topLeft = Offset(-w * 0.13f, h * 0.67f),
						size = Size(w * 0.52f, h * 0.53f))
				}
				else -> Unit
			}
		}
	}
}
