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
	val accent: Int,
	val body: Int,
	val crest: Int,
	val recess: Int,
	val selectedCrest: Int,
	val selectedFace: Int,
	val categoryOverlay: Int,
	val ink: Int,
	val selection: Int,
	val selectedInk: Int,
	val edge: Int,
	val shine: Int,
	val shade: Int,
	val blurDp: Float,
	val raised: Boolean,
	val navigation: Boolean,
	val reduceMotion: Boolean,
) {
	val solid get() = opacity(fill, 1f)

	// The circular actions have very little image area. A full-width rail's
	// blur and diffusion would average the whole icon backdrop into a flat tint.
	fun forSearchRow(): SurfaceMaterial {
		if (blurDp <= 0f) return this
		return when (style) {
			SurfaceStyle.CALM -> copy(blurDp = blurDp * .50f,
				optics = optics.copy(desaturation = optics.desaturation * .79f))
			SurfaceStyle.SOFT -> copy(blurDp = blurDp * .56f,
				optics = optics.copy(diffusion = optics.diffusion * .82f),
				glass = opacity(glass, 1f - .72f * depth))
			else -> this
		}
	}

	// One inset hairline. Soft Glass has no hard perimeter.
	val rimDp get() = depth * when (style) {
		SurfaceStyle.LUMINOUS -> .85f
		SurfaceStyle.LIQUID -> .55f
		SurfaceStyle.CALM -> .30f
		SurfaceStyle.SOFT, SurfaceStyle.DEFAULT -> 0f
		SurfaceStyle.ACRYLIC -> .40f
		SurfaceStyle.RAISED -> .75f
	}
}

private data class Finish(
	val tint: Float, val transparency: Float, val blur: Float,
	val rim: Float, val sheen: Float, val shadow: Float,
)

private fun SurfaceStyle.finish() = when (this) {
	SurfaceStyle.DEFAULT -> null
	SurfaceStyle.LIQUID -> Finish(.02f, .99f, .85f, .81f, .85f, .16f)
	SurfaceStyle.CALM -> Finish(.02f, .93f, 10f, .16f, .035f, .07f)
	SurfaceStyle.LUMINOUS -> Finish(.22f, .75f, 2.8f, .98f, 1f, .34f)
	SurfaceStyle.ACRYLIC -> Finish(.67f, 0f, 0f, .21f, .075f, .38f)
	SurfaceStyle.SOFT -> Finish(.035f, .57f, 7f, .06f, .24f, .30f)
	SurfaceStyle.RAISED -> Finish(.10f, 0f, 0f, .34f, .97f, .95f)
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
	val matte = choice.style == SurfaceStyle.ACRYLIC
	// A zero blur budget covers fast scrolling, slow frames and low battery without a frame monitor.
	// The navigation strip crosses detailed covers. Soften the lettering in the
	// art a little more than on the wallpaper without erasing its colour bands.
	val radius = if (part == SurfacePart.NAVIGATION) when (choice.style) {
		SurfaceStyle.LIQUID -> 3.5f
		SurfaceStyle.LUMINOUS -> 5.5f
		SurfaceStyle.CALM -> 16f
		SurfaceStyle.SOFT -> 11f
		else -> recipe.blur
	} else recipe.blur
	val blur = if (economy || !supportsBlur || solid) 0f else radius * level
	// Preserve the host polarity, including AMOLED. Lift the dark substrate
	// within the foreground contrast budget instead of exchanging paper and ink.
	val paper = tokens.surface
	val ink = opacity(tokens.content, 1f)
	val lightSurface = luma(paper) > luma(ink)
	val light = if (lightSurface) paper else ink
	val dark = if (lightSurface) ink else paper
	val lift = when (choice.style) {
		SurfaceStyle.CALM -> .19f
		SurfaceStyle.SOFT -> .34f
		SurfaceStyle.RAISED -> .24f
		SurfaceStyle.ACRYLIC -> .05f
		else -> .20f
	}
	val substrate = if (lightSurface) paper else toward(paper, ink, lift * depth, ink)
	val tint = if (raised && lightSurface) .17f else recipe.tint
	// Use more of the active hue in matte acrylic without introducing a fixed pigment.
	val pigment = if (matte) vivid(tokens.accent) else tokens.accent
	val base = toward(substrate, pigment, tint * depth, ink)
	val optics = when (choice.style) {
		SurfaceStyle.LIQUID -> SurfaceOptics(refraction = if (blur > 0f && !reduceMotion) depth else 0f)
		SurfaceStyle.CALM -> SurfaceOptics(desaturation = .90f * depth)
		SurfaceStyle.LUMINOUS -> SurfaceOptics(reflection = depth * if (reduceMotion) .48f else 1f)
		SurfaceStyle.ACRYLIC -> SurfaceOptics(grain = if (supportsBlur && !solid && !economy) depth else 0f)
		SurfaceStyle.SOFT -> SurfaceOptics(diffusion = depth)
		else -> SurfaceOptics()
	}
	val alpha = if (blur == 0f) 1f else 1f - recipe.transparency * level
	// The shader corrects the glass tint per pixel. Other renderers need a safe uniform fill.
	val fill = readableFill(base, ink, alpha, paper)
	val glass = if (blur > 0f) opacity(base, alpha) else fill
	val rail = part == SurfacePart.CATEGORIES
	val selection = if (rail) toward(paper, tokens.accent, .57f, ink)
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
		SurfaceStyle.ACRYLIC -> .46f
		else -> .06f
	} * depth
	// A solid navigation preference must stay opaque. Give its centre some palette
	// colour even when the current surface token is the AMOLED black endpoint.
	val body = if (part == SurfacePart.NAVIGATION && !raised && !matte) {
		val amount = when (choice.style) {
			SurfaceStyle.LIQUID -> .105f
			SurfaceStyle.CALM -> .025f
			SurfaceStyle.LUMINOUS -> .14f
			else -> .06f
		}
		toward(base, tokens.accent, amount * depth, ink)
	} else base
	val topLight = if (raised && !lightSurface) mix(light, tokens.accent, .38f) else light
	val crest = toward(body, topLight, relief, ink)
	val lower = if (lightSurface) pigment else dark
	val recess = toward(body, lower, relief * if (raised || matte) .86f else .65f, ink)
	// The category is a state layer on an already contrast-protected rail.
	// Checked Manga and Favourites have their own foreground and need safe endpoints.
	// Calm glass already carries a low-glare frost. Keep its current category
	// on the same continuous rail, with the native selected text and icon.
	val overlay = if (rail && choice.style == SurfaceStyle.CALM) opacity(selection, 0f)
		else opacity(selection, 1f - recipe.transparency * depth * .75f)
	val accentLift = when (choice.style) {
		SurfaceStyle.CALM -> .55f
		SurfaceStyle.SOFT -> .89f
		SurfaceStyle.LUMINOUS -> .14f
		else -> .12f
	}
	// Reserve contrast for transmission even when onPrimary is the light token.
	val segmented = part == SurfacePart.NAVIGATION || part == SurfacePart.SEARCH
	val accentTarget = if (segmented && luma(selectedInk) > .18) dark else light
	val liftAmount = if (segmented && accentTarget == dark) accentLift.coerceAtLeast(.24f) else accentLift
	val stateTint = if (segmented && choice.style in listOf(SurfaceStyle.LIQUID, SurfaceStyle.LUMINOUS, SurfaceStyle.ACRYLIC)) {
		toward(selection, vivid(selection), depth, selectedInk)
	} else selection
	val face = toward(stateTint, accentTarget, liftAmount * depth, selectedInk)
	// Luminous keeps its checked face nearly opaque: the diagonal reflection
	// behind a translucent face lands as a pale blotch on the first tab,
	// while the even vertical crest already carries the sheen.
	val reveal = when {
		segmented && choice.style == SurfaceStyle.LUMINOUS -> .12f
		segmented -> .46f
		else -> .18f
	}
	val selectedFace = readableFill(face, selectedInk, 1f - recipe.transparency * depth * reveal, selection)
	val selectedCrest = toward(face, accentTarget, if (choice.style == SurfaceStyle.LUMINOUS) .24f * depth else relief * .72f, selectedInk)
	return SurfaceMaterial(
		fill, choice.style, depth, optics, glass, tokens.accent, body, crest, recess, selectedCrest,
		selectedFace, overlay, ink, selection, selectedInk,
		opacity(mix(tokens.highlight, rim, .8f), (.12f + recipe.rim) * depth),
		opacity(light, recipe.sheen * depth),
		opacity(mix(dark, tokens.accent, .18f), recipe.shadow * depth),
		blur, raised, part == SurfacePart.NAVIGATION, reduceMotion,
	)
}

internal fun opacity(color: Int, fraction: Float): Int =
	(color and 0x00ffffff) or ((fraction * 255).roundToInt().coerceIn(0, 255) shl 24)

private fun vivid(color: Int): Int {
	val mean = ((color shr 16 and 255) + (color shr 8 and 255) + (color and 255)) / 3
	fun channel(shift: Int): Int {
		val value = color shr shift and 255
		return (mean + (value - mean) * 1.75f).roundToInt().coerceIn(0, 255) shl shift
	}
	return opacity(channel(16) or channel(8) or channel(0), 1f)
}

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
