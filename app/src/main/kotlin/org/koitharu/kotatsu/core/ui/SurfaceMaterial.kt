package org.koitharu.kotatsu.core.ui

import org.koitharu.kotatsu.core.prefs.SurfacePart
import org.koitharu.kotatsu.core.prefs.SurfaceStyle
import org.koitharu.kotatsu.core.prefs.SurfaceStyles
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class SurfaceTokens(
	val surface: Int,
	val content: Int,
	val accent: Int,
	val onAccent: Int,
	val highlight: Int,
)

internal data class SurfaceMaterial(
	val fill: Int,
	val ink: Int,
	val selection: Int,
	val selectedInk: Int,
	val edge: Int,
	val shine: Int,
	val shade: Int,
	val blurDp: Float,
	val raised: Boolean,
	val reduceMotion: Boolean,
) {
	val solid get() = opacity(fill, 1f)
}

private data class Finish(
	val tint: Float, val transparency: Float, val blur: Float,
	val rim: Float, val sheen: Float, val shadow: Float,
)

private fun SurfaceStyle.finish() = when (this) {
	SurfaceStyle.DEFAULT -> null
	SurfaceStyle.LIQUID -> Finish(.14f, .64f, 13f, .79f, .48f, .12f)
	SurfaceStyle.CALM -> Finish(.025f, .34f, 17f, .32f, .14f, .05f)
	SurfaceStyle.LUMINOUS -> Finish(.22f, .50f, 11f, .96f, .84f, .28f)
	SurfaceStyle.ACRYLIC -> Finish(.32f, .25f, 22f, .31f, .09f, .24f)
	SurfaceStyle.SOFT -> Finish(.075f, .45f, 19f, .56f, .26f, .08f)
	SurfaceStyle.RAISED -> Finish(.09f, .08f, 0f, .18f, .56f, .49f)
}

internal fun SurfaceStyles.material(
	part: SurfacePart?,
	tokens: SurfaceTokens,
	modern: Boolean,
	privateHost: Boolean,
	supportsBlur: Boolean,
	solid: Boolean = false,
): SurfaceMaterial? {
	if (!modern || privateHost) return null
	val choice = resolve(part)
	val recipe = choice.style.finish() ?: return null
	val level = choice.strength / 100f
	val depth = if (economy) level.coerceAtMost(.4f) else level
	val raised = choice.style == SurfaceStyle.RAISED
	// A zero blur budget covers fast scrolling, slow frames and low battery without a frame monitor.
	val blur = if (economy || !supportsBlur || solid) 0f else recipe.blur * level
	val base = mix(tokens.surface, tokens.accent, recipe.tint * (.5f + depth / 2))
	val ink = opacity(tokens.content, 1f)
	val alpha = if (blur == 0f) 1f else 1f - recipe.transparency * level
	val fill = readableFill(base, ink, alpha, tokens.surface)
	// Tab title spans include an icon shared by both states. Keep that ink legible on both.
	val rail = part == SurfacePart.CATEGORIES
	val selection = if (rail) readableFill(mix(tokens.surface, tokens.accent, .32f), ink, 1f, tokens.surface)
		else readableFill(tokens.accent, tokens.onAccent, 1f, tokens.accent)
	val light = if (luma(tokens.surface) > luma(ink)) tokens.surface else ink
	val dark = if (light == ink) tokens.surface else ink
	return SurfaceMaterial(
		fill, ink, selection, if (rail) ink else opacity(tokens.onAccent, 1f),
		opacity(mix(tokens.highlight, light, recipe.rim), .16f + depth * recipe.rim),
		opacity(light, recipe.sheen * depth),
		opacity(dark, recipe.shadow * depth),
		blur, raised, reduceMotion,
	)
}

internal fun opacity(color: Int, fraction: Float): Int =
	(color and 0x00ffffff) or ((fraction * 255).roundToInt().coerceIn(0, 255) shl 24)

private fun mix(a: Int, b: Int, weight: Float): Int {
	fun channel(shift: Int) = (((a ushr shift and 255) * (1f - weight) +
		(b ushr shift and 255) * weight).roundToInt() shl shift)
	return opacity(channel(16) or channel(8) or channel(0), 1f)
}

private fun luma(color: Int): Double {
	fun linear(shift: Int): Double {
		val c = (color ushr shift and 255) / 255.0
		return if (c <= .04045) c / 12.92 else ((c + .055) / 1.055).pow(2.4)
	}
	return .2126 * linear(16) + .7152 * linear(8) + .0722 * linear(0)
}

// Bound the entire backdrop range, including bright artwork behind light text and vice versa.
// The extremes are contrast probes only. Every displayed color comes from the active tokens.
internal fun minimumContrast(fill: Int, ink: Int): Double {
	val a = (fill ushr 24) / 255f
	val low = luma(mix(0, fill, a))
	val high = luma(mix(-1, fill, a))
	val text = luma(ink)
	return when {
		text < low -> (low + .05) / (text + .05)
		text > high -> (text + .05) / (high + .05)
		else -> 1.0
	}
}

private fun readableFill(color: Int, ink: Int, alpha: Float, fallback: Int): Int {
	var candidate = opacity(color, alpha)
	while (minimumContrast(candidate, ink) < 4.5) {
		val current = candidate ushr 24
		if (current == 255) return opacity(fallback, 1f)
		candidate = opacity(color, (current + 8) / 255f)
	}
	return candidate
}
