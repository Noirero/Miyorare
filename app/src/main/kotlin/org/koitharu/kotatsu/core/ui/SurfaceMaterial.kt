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

// Intensities shared by the hardware renderer and the low-cost fallback.
internal data class SurfaceOptics(
	val refraction: Float = 0f,
	val desaturation: Float = 0f,
	val reflection: Float = 0f,
	val grain: Float = 0f,
	val diffusion: Float = 0f,
)

internal data class SurfaceMaterial(
	val fill: Int,
	val style: SurfaceStyle,
	val depth: Float,
	val optics: SurfaceOptics,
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
	SurfaceStyle.LIQUID -> Finish(.06f, .97f, 5f, .62f, .68f, .30f)
	SurfaceStyle.CALM -> Finish(.025f, .68f, 12f, .08f, .05f, .07f)
	SurfaceStyle.LUMINOUS -> Finish(.38f, .53f, 7f, .95f, 1f, .42f)
	SurfaceStyle.ACRYLIC -> Finish(.29f, .21f, 26f, .22f, .08f, .32f)
	SurfaceStyle.SOFT -> Finish(.13f, .30f, 20f, .035f, .16f, .14f)
	SurfaceStyle.RAISED -> Finish(.17f, 0f, 0f, .36f, .90f, .90f)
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
	// Preserve the host polarity, including AMOLED. Lift the dark substrate
	// within the foreground contrast budget instead of exchanging paper and ink.
	val paper = tokens.surface
	val ink = opacity(tokens.content, 1f)
	val lightSurface = luma(paper) > luma(ink)
	val light = if (lightSurface) paper else ink
	val dark = if (lightSurface) ink else paper
	val lift = when (choice.style) {
		SurfaceStyle.CALM -> .10f
		SurfaceStyle.SOFT -> .34f
		SurfaceStyle.RAISED -> .145f
		SurfaceStyle.ACRYLIC -> .075f
		else -> .04f
	}
	val substrate = toward(paper, ink, lift * depth * if (lightSurface) .28f else 1f, ink)
	val base = toward(substrate, tokens.accent, recipe.tint * depth, ink)
	val optics = when (choice.style) {
		SurfaceStyle.LIQUID -> SurfaceOptics(refraction = if (blur > 0f && !reduceMotion) depth else 0f)
		SurfaceStyle.CALM -> SurfaceOptics(desaturation = .90f * depth)
		SurfaceStyle.LUMINOUS -> SurfaceOptics(reflection = depth * if (reduceMotion) .48f else 1f)
		SurfaceStyle.ACRYLIC -> SurfaceOptics(grain = if (blur > 0f) depth else 0f)
		SurfaceStyle.SOFT -> SurfaceOptics(diffusion = depth)
		else -> SurfaceOptics()
	}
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
		SurfaceStyle.SOFT -> .16f
		SurfaceStyle.ACRYLIC -> .21f
		else -> .06f
	} * depth
	// A solid navigation preference must stay opaque. Give its centre some palette
	// colour even when the current surface token is the AMOLED black endpoint.
	val body = if (part == SurfacePart.NAVIGATION && !raised) {
		val amount = when (choice.style) {
			SurfaceStyle.LIQUID -> .29f
			SurfaceStyle.CALM -> .025f
			SurfaceStyle.LUMINOUS -> .20f
			else -> .06f
		}
		toward(base, tokens.accent, amount * depth, ink)
	} else base
	val topLight = if (raised) mix(light, tokens.accent, .38f) else light
	val crest = toward(body, topLight, relief, ink)
	val recess = toward(body, if (lightSurface) tokens.accent else dark, relief * .75f, ink)
	val selectedCrest = toward(selection, light, relief * .72f, selectedInk)
	return SurfaceMaterial(
		fill, choice.style, depth, optics, glass, body, crest, recess, selectedCrest, ink, selection, selectedInk,
		opacity(mix(tokens.highlight, rim, .8f), (.12f + recipe.rim) * depth),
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
