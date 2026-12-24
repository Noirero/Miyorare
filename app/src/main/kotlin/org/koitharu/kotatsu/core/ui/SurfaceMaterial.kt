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
	val style: SurfaceStyle,
	val depth: Float,
	val glass: Int,
	val body: Int,
	val crest: Int,
	val recess: Int,
	val selectedCrest: Int,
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
	SurfaceStyle.LIQUID -> Finish(.10f, .96f, 4f, .78f, .76f, .34f)
	SurfaceStyle.CALM -> Finish(.035f, .77f, 11f, .19f, .10f, .07f)
	SurfaceStyle.LUMINOUS -> Finish(.42f, .65f, 6f, 1f, 1f, .44f)
	SurfaceStyle.ACRYLIC -> Finish(.52f, .16f, 24f, .14f, .06f, .26f)
	SurfaceStyle.SOFT -> Finish(.105f, .32f, 16f, .43f, .31f, .13f)
	SurfaceStyle.RAISED -> Finish(.34f, 0f, 0f, .10f, .93f, .83f)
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
	// Use the two ends of this palette for porcelain and milk glass, even on AMOLED.
	// Dialogs keep the host polarity because their child labels belong to the host.
	val lightSurface = luma(tokens.surface) > luma(tokens.content)
	val light = if (lightSurface) tokens.surface else tokens.content
	val dark = if (lightSurface) tokens.content else tokens.surface
	val pearl = part != SurfacePart.PANELS && when (choice.style) {
		SurfaceStyle.CALM, SurfaceStyle.SOFT, SurfaceStyle.RAISED -> true
		else -> false
	}
	val paper = if (pearl) light else tokens.surface
	val ink = opacity(if (pearl) dark else tokens.content, 1f)
	val base = toward(paper, tokens.accent, recipe.tint * (.5f + depth / 2), ink)
	val alpha = if (blur == 0f) 1f else 1f - recipe.transparency * level
	// The shader corrects the glass tint per pixel. Other renderers need a safe uniform fill.
	val fill = readableFill(base, ink, alpha, paper)
	val glass = if (blur > 0f) opacity(base, alpha) else fill
	val rail = part == SurfacePart.CATEGORIES
	val selection = if (rail) readableFill(mix(paper, tokens.accent, .42f), ink, 1f, paper)
		else readableFill(tokens.accent, tokens.onAccent, 1f, tokens.accent)
	val selectedInk = if (rail) ink else opacity(tokens.onAccent, 1f)
	val rim = mix(tokens.accent, light, recipe.rim)
	// Give solid navigation, fallback glass and pressed shapes the same light direction.
	// Limit both ends of every gradient against the actual foreground token.
	val relief = when (choice.style) {
		SurfaceStyle.LIQUID -> .32f
		SurfaceStyle.LUMINOUS -> .45f
		SurfaceStyle.RAISED -> .78f
		SurfaceStyle.SOFT -> .19f
		else -> .06f
	} * depth
	// A solid navigation preference must stay opaque. Give its centre some palette
	// colour even when the current surface token is the AMOLED black endpoint.
	val body = if (part == SurfacePart.NAVIGATION && !raised) {
		val amount = when (choice.style) {
			SurfaceStyle.LIQUID -> .29f
			SurfaceStyle.CALM -> .12f
			SurfaceStyle.LUMINOUS -> .20f
			else -> .06f
		}
		toward(base, tokens.accent, amount * depth, ink)
	} else base
	val crest = toward(body, light, relief, ink)
	val recess = toward(body, if (pearl) tokens.accent else dark, relief * .75f, ink)
	val selectedCrest = toward(selection, light, relief * .72f, selectedInk)
	return SurfaceMaterial(
		fill, choice.style, depth, glass, body, crest, recess, selectedCrest, ink, selection, selectedInk,
		opacity(mix(tokens.highlight, rim, .8f), .16f + depth * recipe.rim),
		opacity(light, recipe.sheen * depth),
		opacity(mix(dark, tokens.accent, .18f), recipe.shadow * depth),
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

internal fun luma(color: Int): Double {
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

private fun toward(base: Int, target: Int, weight: Float, ink: Int): Int {
	var amount = weight
	while (amount > 0f) {
		val candidate = mix(base, target, amount)
		if (minimumContrast(candidate, ink) >= 4.5) return candidate
		amount -= .04f
	}
	return opacity(base, 1f)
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
