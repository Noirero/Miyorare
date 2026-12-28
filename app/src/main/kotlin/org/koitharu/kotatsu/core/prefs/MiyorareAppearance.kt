package org.koitharu.kotatsu.core.prefs

import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import org.koitharu.kotatsu.R
import java.util.Locale

/** Border treatment for the Modern Normal Favourites grid only. */
enum class MiyorareFavouritesCardBorderStyle(
	@StringRes val titleResId: Int,
	val hasStroke: Boolean,
	val hasGlow: Boolean,
	val animated: Boolean = false,
) {
	DEFAULT(R.string.miyorare_favourites_border_default, hasStroke = true, hasGlow = true),
	THIN(R.string.miyorare_favourites_border_thin, hasStroke = true, hasGlow = false),
	NONE(R.string.miyorare_favourites_border_none, hasStroke = false, hasGlow = false),
	BOLD(R.string.miyorare_favourites_border_bold, hasStroke = true, hasGlow = false),
	GRADIENT(R.string.miyorare_favourites_border_gradient, hasStroke = true, hasGlow = false),
	CORNER(R.string.miyorare_favourites_border_corner, hasStroke = true, hasGlow = false),
	BEVEL(R.string.miyorare_favourites_border_bevel, hasStroke = true, hasGlow = false),
	SHADOWBOX(R.string.miyorare_favourites_border_shadowbox, hasStroke = true, hasGlow = false),
	SINGLE_FLOW(R.string.miyorare_favourites_border_single_flow, hasStroke = true, hasGlow = false, animated = true),
	ROTATING_GRADIENT(R.string.miyorare_favourites_border_rotating_gradient, hasStroke = true, hasGlow = false, animated = true),
	TWIN_LIGHTS(R.string.miyorare_favourites_border_twin_lights, hasStroke = true, hasGlow = false, animated = true),
	SLIDING_SHIMMER(R.string.miyorare_favourites_border_sliding_shimmer, hasStroke = true, hasGlow = false, animated = true),
	PULSE(R.string.miyorare_favourites_border_pulse, hasStroke = true, hasGlow = false, animated = true),
	MARCHING_DASHES(R.string.miyorare_favourites_border_marching_dashes, hasStroke = true, hasGlow = false, animated = true),
	BREATHING_GRADIENT(R.string.miyorare_favourites_border_breathing_gradient, hasStroke = true, hasGlow = false, animated = true),
	COMET(R.string.miyorare_favourites_border_comet, hasStroke = true, hasGlow = false, animated = true),
	COLOR_WAVE(R.string.miyorare_favourites_border_color_wave, hasStroke = true, hasGlow = false, animated = true),
	TINY_STARS(R.string.miyorare_favourites_border_tiny_stars, hasStroke = true, hasGlow = false, animated = true);

	val customRim: Boolean
		get() = when (this) {
			DEFAULT, THIN, NONE, BOLD -> false
			else -> true
		}

	// Before these choices existed, unrecognised IDs resolved to Default on non-grid rows.
	val outsideBookGrid: MiyorareFavouritesCardBorderStyle
		get() = if (this == THIN || this == NONE) this else DEFAULT

	companion object {
		val regularStyles = entries.filterNot { it.animated }
		val animatedStyles = entries.filter { it.animated }

		fun resolve(name: String?) = entries.firstOrNull { it.name == name } ?: DEFAULT

		internal fun isRetired(name: String?) = when (name) {
			"FILIGREE", "KINTSUGI", "KINTSUGI_ATELIER", "LACQUER_TRACE" -> true
			else -> false
		}
	}
}

/** Icon chrome for Settings; custom action is deliberately not a persisted mode. */
enum class MiyorareSettingsIconStyle(@StringRes val titleResId: Int) {
	FOLLOW_THEME(R.string.miyorare_settings_icon_follow_theme),
	MIYORARE(R.string.miyorare_settings_icon_modern),
	MATERIAL_3(R.string.miyorare_settings_icon_classic);

	fun usesModernIcons(modernTheme: Boolean): Boolean = when (this) {
		FOLLOW_THEME -> modernTheme
		MIYORARE -> true
		MATERIAL_3 -> false
	}
}

enum class MiyorareDesignStyle(@StringRes val titleResId: Int) {
	CLASSIC(R.string.miyorare_design_classic),
	MODERN(R.string.miyorare_design_modern),
}

/**
 * Curated Modern palette seeds. `accentArgb` is intentionally kept as the primary seed name for
 * preference/source compatibility; secondary and tertiary are independent so presets do not all
 * collapse back into Miyorare's cyan/pink identity.
 */
enum class MiyorareThemePreset(
	@StringRes val titleResId: Int,
	val accentArgb: Int,
	val secondaryArgb: Int,
	val tertiaryArgb: Int,
) {
	MIYORARE(
		R.string.miyorare_theme_miyorare,
		0xFF5B6CFF.toInt(),
		0xFF20C9E8.toInt(),
		0xFFFF5CC8.toInt(),
	),
	SAKURA(
		R.string.miyorare_theme_sakura,
		0xFFE85D9E.toInt(),
		0xFFF58AAB.toInt(),
		0xFFFFB38A.toInt(),
	),
	VIOLET(
		R.string.miyorare_theme_violet,
		0xFF7C5CFF.toInt(),
		0xFFA56EFF.toInt(),
		0xFFD994FF.toInt(),
	),
	CYAN(
		R.string.miyorare_theme_cyan,
		0xFF16AFC4.toInt(),
		0xFF35CFE2.toInt(),
		0xFF42A5FF.toInt(),
	),
	EMERALD(
		R.string.miyorare_theme_emerald,
		0xFF2FA97D.toInt(),
		0xFF39C7A0.toInt(),
		0xFF72E6BB.toInt(),
	),
	AMBER(
		R.string.miyorare_theme_amber,
		0xFFC47B1C.toInt(),
		0xFFE9A62A.toInt(),
		0xFFFFCC59.toInt(),
	),
	CUSTOM(
		R.string.miyorare_theme_custom,
		0xFF5B6CFF.toInt(),
		0xFF20C9E8.toInt(),
		0xFFFF5CC8.toInt(),
	),
}

/**
 * Semantic colour source for the Modern renderer.
 *
 * MATCH_THEME preserves the authored Modern palette. Classic-derived entries intentionally use an
 * explicit CLASSIC_ prefix so stored values cannot be confused with authored Modern Sakura/Amber
 * identities. User-facing naming remains the responsibility of the separate palette selector.
 */
enum class MiyorareModernPaletteSource(
	val classicScheme: ColorScheme? = null,
) {
	MATCH_THEME,
	CLASSIC_TOTORO(ColorScheme.DEFAULT),
	CLASSIC_EXPRESSIVE(ColorScheme.EXPRESSIVE),
	CLASSIC_MIKU(ColorScheme.MIKU),
	CLASSIC_ASUKA(ColorScheme.RENA),
	CLASSIC_MION(ColorScheme.FROG),
	CLASSIC_RIKKA(ColorScheme.BLUEBERRY),
	CLASSIC_SAKURA(ColorScheme.SAKURA),
	CLASSIC_MAMIMI(ColorScheme.MAMIMI),
	CLASSIC_KANADE(ColorScheme.KANADE),
	CLASSIC_ITSUKA(ColorScheme.ITSUKA),
	CLASSIC_SHANA(ColorScheme.SHANA),
	CLASSIC_LIME(ColorScheme.LIME),
	CLASSIC_AMBER(ColorScheme.AMBER),
	CLASSIC_SKY(ColorScheme.SKY),
	CLASSIC_MONOCHROME(ColorScheme.MONOCHROME),
	CLASSIC_BLOOD_ECLIPSE(ColorScheme.BLOOD_ECLIPSE),
	CLASSIC_OCEAN_TRENCH(ColorScheme.OCEAN_TRENCH),
	;

	val isClassicDerived: Boolean
		get() = classicScheme != null

	fun isAvailable(): Boolean = classicScheme == null || classicScheme in ColorScheme.getAvailableList()

	internal fun normalizeForAvailableClassic(available: Set<ColorScheme>): MiyorareModernPaletteSource =
		if (classicScheme == null || classicScheme in available) this else MATCH_THEME

	companion object {
		fun fromStoredValue(value: String?): MiyorareModernPaletteSource =
			(entries.firstOrNull { it.name == value } ?: MATCH_THEME)
				.normalizeForAvailableClassic(ColorScheme.getAvailableList().toSet())

		fun fromClassicScheme(scheme: ColorScheme): MiyorareModernPaletteSource? =
			entries.firstOrNull { it.classicScheme == scheme }

		fun getAvailableList(): List<MiyorareModernPaletteSource> = buildList {
			add(MATCH_THEME)
			ColorScheme.getAvailableList().mapNotNullTo(this, ::fromClassicScheme)
		}
	}
}

/**
 * Private Favourites owns a separate visual choice. FOLLOW_NORMAL is intentionally the default so
 * existing users keep the current look until they explicitly opt into one of the Private variants.
 */
enum class PrivateFavouritesThemePreset(
	@StringRes val titleResId: Int,
	val preset: MiyorareThemePreset?,
) {
	FOLLOW_NORMAL(R.string.private_favourites_theme_follow_normal, null),
	MIYORARE(R.string.private_favourites_theme_miyorare, MiyorareThemePreset.MIYORARE),
	SAKURA(R.string.private_favourites_theme_sakura, MiyorareThemePreset.SAKURA),
	VIOLET(R.string.private_favourites_theme_violet, MiyorareThemePreset.VIOLET),
	CYAN(R.string.private_favourites_theme_cyan, MiyorareThemePreset.CYAN),
	EMERALD(R.string.private_favourites_theme_emerald, MiyorareThemePreset.EMERALD),
	AMBER(R.string.private_favourites_theme_amber, MiyorareThemePreset.AMBER),
	;

	fun resolve(normalPreset: MiyorareThemePreset): MiyorareThemePreset = preset ?: normalPreset
}

enum class MiyorareCustomBackgroundIntensity(@StringRes val titleResId: Int) {
	SOFT(R.string.miyorare_custom_background_intensity_soft),
	BALANCED(R.string.miyorare_custom_background_intensity_balanced),
	VIVID(R.string.miyorare_custom_background_intensity_vivid),
}

data class MiyorareAdaptivePalette(
	val primaryArgb: Int,
	val secondaryArgb: Int,
	val tertiaryArgb: Int,
)

/** Shared keys and validation for the single Miyorare appearance preference source. */
object MiyorareAppearance {
	const val KEY_DESIGN_STYLE = "miyorare_design_style"
	const val KEY_SETTINGS_ICON_STYLE = "miyorare_settings_icon_style"
	const val KEY_FAVOURITES_TITLE_BACKGROUND_OPACITY = "miyorare_favourites_title_background_opacity"
	const val DEFAULT_TITLE_OPACITY = 50
	fun titleOpacity(percent: Int) = percent.coerceIn(0, 100)

	const val KEY_FAVOURITES_CARD_BORDER_STYLE = "miyorare_favourites_card_border_style"
	const val KEY_THEME_PRESET = "miyorare_theme_preset"
	const val KEY_MODERN_PALETTE_SOURCE = "miyorare_modern_palette_source"
	const val KEY_PRIVATE_FAVOURITES_THEME = "miyorare_private_favourites_theme"
	const val KEY_CUSTOM_ACCENT = "miyorare_custom_accent"
	const val KEY_CUSTOM_BACKGROUND_COLOR_SYNC = "miyorare_custom_background_color_sync"
	const val KEY_CUSTOM_BACKGROUND_INTENSITY = "miyorare_custom_background_intensity"
	const val KEY_CUSTOM_BACKGROUND_PRIMARY = "miyorare_custom_background_primary"
	const val KEY_CUSTOM_BACKGROUND_SECONDARY = "miyorare_custom_background_secondary"
	const val KEY_CUSTOM_BACKGROUND_TERTIARY = "miyorare_custom_background_tertiary"
	const val KEY_CUSTOM_BACKGROUND_REVISION = "miyorare_custom_background_revision"
	const val DEFAULT_CUSTOM_ACCENT = "#5B6CFF"

	fun parseAccentArgb(value: String): Int? {
		val raw = value.trim().removePrefix("#")
		if (raw.length != 6 || raw.any { it.digitToIntOrNull(16) == null }) return null
		return ((raw.toLong(16) and 0x00FFFFFFL) or 0xFF000000L).toInt()
	}

	fun normalizeAccent(value: String): String? {
		val argb = parseAccentArgb(value) ?: return null
		return String.format(Locale.ROOT, "#%06X", argb and 0x00FFFFFF)
	}

	fun resolveAdaptivePalette(
		primary: String?,
		secondary: String?,
		tertiary: String?,
		intensity: MiyorareCustomBackgroundIntensity,
	): MiyorareAdaptivePalette? {
		val p = primary?.let(::parseAccentArgb) ?: return null
		val s = secondary?.let(::parseAccentArgb) ?: return null
		val t = tertiary?.let(::parseAccentArgb) ?: return null
		return MiyorareAdaptivePalette(
			primaryArgb = tuneAdaptiveColor(p, intensity),
			secondaryArgb = tuneAdaptiveColor(s, intensity),
			tertiaryArgb = tuneAdaptiveColor(t, intensity),
		)
	}

	fun formatAccent(@androidx.annotation.ColorInt argb: Int): String =
		String.format(Locale.ROOT, "#%06X", argb and 0x00FFFFFF)

	private fun tuneAdaptiveColor(
		@androidx.annotation.ColorInt color: Int,
		intensity: MiyorareCustomBackgroundIntensity,
	): Int {
		if (isNeutralArgb(color)) {
			return tuneNeutralLightness(color, intensity)
		}
		val hsl = FloatArray(3)
		ColorUtils.colorToHSL(color, hsl)
		val saturationScale = when (intensity) {
			MiyorareCustomBackgroundIntensity.SOFT -> 0.72f
			MiyorareCustomBackgroundIntensity.BALANCED -> 0.92f
			MiyorareCustomBackgroundIntensity.VIVID -> 1.12f
		}
		val targetLightness = when (intensity) {
			MiyorareCustomBackgroundIntensity.SOFT -> 0.60f
			MiyorareCustomBackgroundIntensity.BALANCED -> 0.56f
			MiyorareCustomBackgroundIntensity.VIVID -> 0.53f
		}
		hsl[1] = (hsl[1] * saturationScale).coerceIn(0.30f, 0.92f)
		hsl[2] = (hsl[2] * 0.45f + targetLightness * 0.55f).coerceIn(0.40f, 0.70f)
		return ColorUtils.HSLToColor(hsl)
	}

	internal fun isNeutralArgb(@androidx.annotation.ColorInt color: Int): Boolean {
		val red = color ushr 16 and 0xFF
		val green = color ushr 8 and 0xFF
		val blue = color and 0xFF
		return maxOf(red, green, blue) - minOf(red, green, blue) <= NEUTRAL_CHANNEL_SPREAD
	}

	internal fun tuneNeutralLightness(
		@androidx.annotation.ColorInt color: Int,
		intensity: MiyorareCustomBackgroundIntensity,
	): Int {
		val red = color ushr 16 and 0xFF
		val green = color ushr 8 and 0xFF
		val blue = color and 0xFF
		val source = (red + green + blue) / (3f * 255f)
		val preserve = when (intensity) {
			MiyorareCustomBackgroundIntensity.SOFT -> 0.78f
			MiyorareCustomBackgroundIntensity.BALANCED -> 0.86f
			MiyorareCustomBackgroundIntensity.VIVID -> 0.94f
		}
		val midpointPull = (1f - preserve) * 0.5f
		val lightness = (source * preserve + midpointPull).coerceIn(0.04f, 0.96f)
		val channel = (lightness * 255f).toInt().coerceIn(0, 255)
		return (0xFF shl 24) or (channel shl 16) or (channel shl 8) or channel
	}

	private const val NEUTRAL_CHANNEL_SPREAD = 18
}
