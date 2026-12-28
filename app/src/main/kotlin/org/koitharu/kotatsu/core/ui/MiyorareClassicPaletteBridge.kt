package org.koitharu.kotatsu.core.ui

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.AttrRes
import androidx.annotation.ColorRes
import androidx.appcompat.view.ContextThemeWrapper
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.use
import androidx.preference.PreferenceManager
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.util.ext.findActivity
import org.koitharu.kotatsu.core.prefs.ColorScheme as AppColorScheme
import androidx.appcompat.R as appcompatR
import com.google.android.material.R as materialR

// Resolve at bind time: retained tag models can outlive the theme that created them.
@ColorRes
internal fun Context.paletteTagTint(@ColorRes tint: Int): Int {
	if (tint != R.color.warning) return tint
	val host = findActivity() as? BaseActivity<*>
	if (host?.isPrivateThemeHost() ?: isPrivateFavouritesHost()) return tint
	val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
	val scheme = if (prefs.getString(MiyorareAppearance.KEY_DESIGN_STYLE, null) == MiyorareDesignStyle.MODERN.name) {
		MiyorareModernPaletteSource.fromStoredValue(
			prefs.getString(MiyorareAppearance.KEY_MODERN_PALETTE_SOURCE, null),
		).classicScheme?.name
	} else {
		prefs.getString(AppSettings.KEY_COLOR_THEME, null)
	}
	return when (scheme) {
		AppColorScheme.MONOCHROME.name, AppColorScheme.BLOOD_ECLIPSE.name, AppColorScheme.OCEAN_TRENCH.name ->
			R.color.miyorare_palette_warning
		else -> tint
	}
}

/**
 * Resolve a Classic-authored semantic palette without changing the host Activity theme.
 *
 * Static Classic schemes read their existing values / values-night resources through the same style
 * overlay Classic uses today. Expressive uses its real DynamicColors style and is reachable only
 * when [MiyorareModernPaletteSource] reports it available. No Classic artwork, shapes or widget
 * styles escape this temporary wrapper; only semantic colours are copied into Modern.
 */
fun Context.resolveMiyorareClassicDerivedColorScheme(
	paletteSource: MiyorareModernPaletteSource,
	darkTheme: Boolean,
): ColorScheme? {
	val classicScheme = paletteSource.classicScheme ?: return null
	if (!paletteSource.isAvailable()) return null
	return resolveClassicPaletteForMode(classicScheme, darkTheme)
}

internal fun Context.resolveClassicPaletteForMode(
	classicScheme: AppColorScheme,
	darkTheme: Boolean,
	amoled: Boolean = false,
): ColorScheme {
	val nightMode = if (darkTheme) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
	val configuration = Configuration(resources.configuration).apply {
		uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
	}
	val configuredContext = createConfigurationContext(configuration)
	val themedContext = ContextThemeWrapper(configuredContext, classicScheme.styleResId)
	if (darkTheme && amoled) themedContext.theme.applyStyle(R.style.ThemeOverlay_Kotatsu_Amoled, true)
	return themedContext.readClassicSemanticColorScheme(darkTheme)
}

/** Live Classic reads the host directly so it retains dynamic colors and the AMOLED overlay. */
internal fun Context.readClassicSemanticColorScheme(darkTheme: Boolean): ColorScheme =
	classicSemanticColorScheme(darkTheme) { attr, fallback -> themeColor(attr, fallback) }

internal inline fun classicSemanticColorScheme(
	darkTheme: Boolean,
	themeColor: (Int, Color) -> Color,
): ColorScheme {
	val fallback = if (darkTheme) darkColorScheme() else lightColorScheme()
	val primary = themeColor(appcompatR.attr.colorPrimary, fallback.primary)
	return fallback.copy(
		primary = primary,
		onPrimary = themeColor(materialR.attr.colorOnPrimary, fallback.onPrimary),
		primaryContainer = themeColor(materialR.attr.colorPrimaryContainer, fallback.primaryContainer),
		onPrimaryContainer = themeColor(materialR.attr.colorOnPrimaryContainer, fallback.onPrimaryContainer),
		inversePrimary = themeColor(materialR.attr.colorPrimaryInverse, fallback.inversePrimary),
		secondary = themeColor(materialR.attr.colorSecondary, fallback.secondary),
		onSecondary = themeColor(materialR.attr.colorOnSecondary, fallback.onSecondary),
		secondaryContainer = themeColor(materialR.attr.colorSecondaryContainer, fallback.secondaryContainer),
		onSecondaryContainer = themeColor(materialR.attr.colorOnSecondaryContainer, fallback.onSecondaryContainer),
		tertiary = themeColor(materialR.attr.colorTertiary, fallback.tertiary),
		onTertiary = themeColor(materialR.attr.colorOnTertiary, fallback.onTertiary),
		tertiaryContainer = themeColor(materialR.attr.colorTertiaryContainer, fallback.tertiaryContainer),
		onTertiaryContainer = themeColor(materialR.attr.colorOnTertiaryContainer, fallback.onTertiaryContainer),
		error = themeColor(appcompatR.attr.colorError, fallback.error),
		onError = themeColor(materialR.attr.colorOnError, fallback.onError),
		errorContainer = themeColor(materialR.attr.colorErrorContainer, fallback.errorContainer),
		onErrorContainer = themeColor(materialR.attr.colorOnErrorContainer, fallback.onErrorContainer),
		background = themeColor(android.R.attr.colorBackground, fallback.background),
		onBackground = themeColor(materialR.attr.colorOnBackground, fallback.onBackground),
		surface = themeColor(materialR.attr.colorSurface, fallback.surface),
		onSurface = themeColor(materialR.attr.colorOnSurface, fallback.onSurface),
		surfaceVariant = themeColor(materialR.attr.colorSurfaceVariant, fallback.surfaceVariant),
		onSurfaceVariant = themeColor(materialR.attr.colorOnSurfaceVariant, fallback.onSurfaceVariant),
		outline = themeColor(materialR.attr.colorOutline, fallback.outline),
		outlineVariant = themeColor(materialR.attr.colorOutlineVariant, fallback.outlineVariant),
		inverseSurface = themeColor(materialR.attr.colorSurfaceInverse, fallback.inverseSurface),
		inverseOnSurface = themeColor(materialR.attr.colorOnSurfaceInverse, fallback.inverseOnSurface),
		surfaceTint = primary,
		scrim = Color.Black,
		surfaceDim = themeColor(materialR.attr.colorSurfaceDim, fallback.surfaceDim),
		surfaceBright = themeColor(materialR.attr.colorSurfaceBright, fallback.surfaceBright),
		surfaceContainerLowest = themeColor(materialR.attr.colorSurfaceContainerLowest, fallback.surfaceContainerLowest),
		surfaceContainerLow = themeColor(materialR.attr.colorSurfaceContainerLow, fallback.surfaceContainerLow),
		surfaceContainer = themeColor(materialR.attr.colorSurfaceContainer, fallback.surfaceContainer),
		surfaceContainerHigh = themeColor(materialR.attr.colorSurfaceContainerHigh, fallback.surfaceContainerHigh),
		surfaceContainerHighest = themeColor(materialR.attr.colorSurfaceContainerHighest, fallback.surfaceContainerHighest),
	)
}

private fun Context.themeColor(@AttrRes attr: Int, fallback: Color): Color =
	obtainStyledAttributes(intArrayOf(attr)).use { array ->
		Color(array.getColor(0, fallback.toArgb()))
	}
