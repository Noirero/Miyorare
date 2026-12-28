package org.koitharu.kotatsu.core.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.ColorScheme as ClassicColorScheme
import org.koitharu.kotatsu.core.prefs.MiyorareAppearance
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class MiyorareClassicDerivedPaletteTest {

	@Test
	fun warningTagsMeetTextContrastOnCustomRedAndEmerald() {
		val root = File("src/main/res").takeIf { it.isDirectory } ?: File("app/src/main/res")
		val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
		val warnings = listOf("values", "values-night").map { folder ->
			val colors = parser.parse(File(root, "$folder/colors.xml")).getElementsByTagName("color")
			val token = (0 until colors.length).map { colors.item(it) as Element }
				.single { it.getAttribute("name") == "miyorare_palette_warning" }
			Color(token.textContent.removePrefix("#").toInt(16) or 0xFF000000.toInt())
		}
		for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
			for (level in VisualEffectLevel.entries) for (dark in listOf(false, true)) {
				for (amoled in if (dark) listOf(false, true) else listOf(false)) {
					val scheme = resolveMiyorareThemeColors(
						MiyorareModernPaletteSource.MATCH_THEME, preset, "#D62232",
						darkTheme = dark, amoled = amoled, effectLevel = level,
					).colorScheme
					// Private may force a dark surface while resources are still in day mode.
					for (warning in warnings) {
						val colors = warningTagColors(scheme.surface, scheme.onSurface, warning)
						for (stop in listOf(colors.fill, colors.end)) {
							assertEquals(1f, stop.alpha, 0f)
							assertTrue("$preset $dark $level", semanticContrastRatio(colors.text, stop) >= 4.5f)
						}
					}
				}
			}
		}
	}

	@Test
	fun `Classic round trips every authored role through Compose in both modes`() {
		for (dark in listOf(false, true)) {
			// Distinct colors catch swapped roles even when the XML uses similar shades.
			val authored = mutableMapOf<Int, Color>()
			val scheme = classicSemanticColorScheme(dark) { attr, _ ->
				authored.getOrPut(attr) { Color(0xFF004000.toInt() + authored.size) }
			}
			assertEquals(34, authored.size)
			for ((attr, color) in authored) {
				assertEquals("attr=$attr dark=$dark", color.toArgb(), scheme.miyorareColorForViewAttr(attr))
			}
			assertEquals(scheme.primary, scheme.surfaceTint)
			assertEquals(Color.Black, scheme.scrim)
		}
	}

	@Test
	fun `each Classic scheme has a distinct Modern palette source identity`() {
		assertEquals(17, ClassicColorScheme.entries.size)
		assertEquals(listOf(null) + ClassicColorScheme.entries, MiyorareModernPaletteSource.entries.map { it.classicScheme })
		assertEquals(
			listOf("SKY", "MONOCHROME", "BLOOD_ECLIPSE", "OCEAN_TRENCH"),
			ClassicColorScheme.entries.takeLast(4).map { it.name },
		)
		for (classic in ClassicColorScheme.entries) {
			val source = MiyorareModernPaletteSource.fromClassicScheme(classic)
			checkNotNull(source)
			assertEquals(classic, source.classicScheme)
		}
		assertEquals(ClassicColorScheme.SAKURA, MiyorareModernPaletteSource.CLASSIC_SAKURA.classicScheme)
		assertEquals(ClassicColorScheme.AMBER, MiyorareModernPaletteSource.CLASSIC_AMBER.classicScheme)
	}

	@Test
	fun `shared gradients round to sRGB only after interpolation`() {
		fun stops(source: MiyorareModernPaletteSource, dark: Boolean, level: VisualEffectLevel) =
			resolveMiyorareThemeColors(
				source, MiyorareThemePreset.VIOLET, MiyorareAppearance.DEFAULT_CUSTOM_ACCENT,
				darkTheme = dark, amoled = false, effectLevel = level, classicDerivedColorScheme = readPalette(source, dark),
			).visualPalette
		val mono = stops(MiyorareModernPaletteSource.CLASSIC_MONOCHROME, false, VisualEffectLevel.BALANCED)
		assertEquals(Color(0xFFDADADA), mono.surfaceGradientEnd)
		val eclipse = stops(MiyorareModernPaletteSource.CLASSIC_BLOOD_ECLIPSE, false, VisualEffectLevel.FULL)
		assertEquals(Color(0xFFD78B8A), eclipse.iconGradientStart)
		assertEquals(Color(0xFFE2B5B5), eclipse.iconGradientEnd)
		val ocean = stops(MiyorareModernPaletteSource.CLASSIC_OCEAN_TRENCH, true, VisualEffectLevel.FULL)
		assertEquals(Color(0xFF80C9DB), ocean.accentGradientMiddle)
	}

	@Test
	fun `shared XML palettes preserve semantic contrast and neutral gradients`() {
		for (dark in listOf(false, true)) {
			for (source in MiyorareModernPaletteSource.entries.takeLast(3)) {
				val scheme = readPalette(source, dark)
				for ((ink, fill) in listOf(
					scheme.onPrimary to scheme.primary, scheme.onPrimaryContainer to scheme.primaryContainer,
					scheme.onSecondary to scheme.secondary, scheme.onTertiary to scheme.tertiary,
					scheme.onSurface to scheme.surface, scheme.onSurfaceVariant to scheme.surfaceVariant,
					scheme.error to scheme.surface, scheme.onError to scheme.error,
					scheme.onErrorContainer to scheme.errorContainer,
				)) {
					assertTrue("$source dark=$dark $ink / $fill", semanticContrastRatio(ink, fill) >= 4.5f)
				}
				assertTrue(semanticContrastRatio(scheme.outline, scheme.surface) >= 3f)
				if (source == MiyorareModernPaletteSource.CLASSIC_BLOOD_ECLIPSE) {
					assertEquals(if (dark) Color(0xFFFF5363) else Color(0xFF970E24), scheme.primary)
					assertEquals(if (dark) Color(0xFFFFB36B) else Color(0xFF9C3800), scheme.error)
				}
				if (source == MiyorareModernPaletteSource.CLASSIC_OCEAN_TRENCH && dark) {
					assertEquals(Color(0xFF03101E), scheme.surface)
					assertEquals(Color(0xFF7CF2CF), scheme.tertiary)
				}
				for (level in VisualEffectLevel.entries) for (preset in MiyorareThemePreset.entries) {
					for (amoled in if (dark) listOf(false, true) else listOf(false)) {
						val theme = resolveMiyorareThemeColors(
							source, preset, "#FF0000", darkTheme = dark, amoled = amoled,
							effectLevel = level, classicDerivedColorScheme = scheme,
						)
						assertEquals(if (amoled) Color.Black else scheme.surface, theme.colorScheme.surface)
						val v = theme.visualPalette
						assertEquals(scheme.primary, v.primary)
						assertEquals(scheme.tertiary, v.accent)
						if (source == MiyorareModernPaletteSource.CLASSIC_MONOCHROME) {
							listOf(
								v.backgroundGradientStart, v.backgroundGradientMiddle, v.backgroundGradientEnd,
								v.surfaceGradientStart, v.surfaceGradientMiddle, v.surfaceGradientEnd,
								v.iconGradientStart, v.selectedSurface, v.iconGradientEnd,
								v.accentGradientStart, v.accentGradientMiddle, v.accentGradientEnd,
								v.activeGradientStart, v.activeGradientEnd, v.border, v.borderHighlight,
								v.glow, v.chip, v.button, v.onButton,
							).forEach(::assertNeutral)
						}
					}
				}
			}
		}
	}

	private fun assertNeutral(color: Color) {
		assertEquals(color.red, color.green, 0f)
		assertEquals(color.red, color.blue, 0f)
	}

	private fun readPalette(source: MiyorareModernPaletteSource, dark: Boolean): ColorScheme {
		val root = File("src/main/res").takeIf { it.isDirectory } ?: File("app/src/main/res")
		val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
		val values = if (dark) "values-night" else "values"
		val colors = parser.parse(File(root, "$values/colors_themed.xml")).getElementsByTagName("color")
		val resources = (0 until colors.length).associate {
			val color = colors.item(it) as Element
			color.getAttribute("name") to color.textContent
		}
		assertEquals(colors.length, resources.size)
		val styles = parser.parse(File(root, "values/themes_colored.xml")).getElementsByTagName("style")
		val name = checkNotNull(source.classicScheme).name.lowercase()
		val suffix = name.split('_').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
		val overlay = (0 until styles.length).map { styles.item(it) as Element }.single {
			it.getAttribute("name") == "ThemeOverlay.Kotatsu.$suffix"
		}
		val items = overlay.getElementsByTagName("item")
		val roles = (0 until items.length).associate {
			val item = items.item(it) as Element
			val resource = item.textContent.removePrefix("@color/")
			assertTrue(resource.startsWith("${name}_"))
			item.getAttribute("name") to Color(resources.getValue(resource).removePrefix("#").toInt(16) or 0xFF000000.toInt())
		}
		assertEquals(46, roles.size)
		assertEquals(12, roles.keys.count { "Fixed" in it })
		if (source == MiyorareModernPaletteSource.CLASSIC_MONOCHROME) {
			roles.filterKeys { "Error" !in it }.values.forEach(::assertNeutral)
		}
		val attributes = roles.filterKeys { "Fixed" !in it }.mapKeys { (attr, _) ->
			when (attr) {
				"android:colorBackground" -> android.R.attr.colorBackground
				"colorPrimary" -> androidx.appcompat.R.attr.colorPrimary
				"colorError" -> androidx.appcompat.R.attr.colorError
				else -> com.google.android.material.R.attr::class.java.getField(attr).getInt(null)
			}
		}
		return classicSemanticColorScheme(dark) { attr, _ -> attributes.getValue(attr) }
	}

	@Test
	fun `unavailable Expressive stored source falls back to Match Theme`() {
		val availableWithoutDynamic = ClassicColorScheme.entries.filterNot {
			it == ClassicColorScheme.EXPRESSIVE
		}.toSet()
		assertEquals(
			MiyorareModernPaletteSource.MATCH_THEME,
			MiyorareModernPaletteSource.CLASSIC_EXPRESSIVE.normalizeForAvailableClassic(availableWithoutDynamic),
		)
		assertEquals(
			MiyorareModernPaletteSource.CLASSIC_KANADE,
			MiyorareModernPaletteSource.CLASSIC_KANADE.normalizeForAvailableClassic(availableWithoutDynamic),
		)
	}

	@Test
	fun `Classic semantic source recolours Modern visual tokens while preserving mechanics`() {
		val authored = resolve(
			paletteSource = MiyorareModernPaletteSource.MATCH_THEME,
			preset = MiyorareThemePreset.MIYORARE,
		)
		val classicScheme = lightColorScheme(
			primary = Color(0xFF8D352C),
			onPrimary = Color.White,
			primaryContainer = Color(0xFFFFDAD4),
			secondary = Color(0xFF755651),
			secondaryContainer = Color(0xFFFFDAD4),
			tertiary = Color(0xFF6F5C2E),
			background = Color(0xFFFFF8F6),
			surface = Color(0xFFFFF8F6),
			surfaceContainer = Color(0xFFFCEAE6),
			surfaceContainerHigh = Color(0xFFF6E4E0),
			outline = Color(0xFF85736F),
		)
		val asuka = resolve(
			paletteSource = MiyorareModernPaletteSource.CLASSIC_ASUKA,
			preset = MiyorareThemePreset.MIYORARE,
			classicScheme = classicScheme,
		)
		val visual = asuka.visualPalette

		assertEquals(classicScheme.primary, asuka.colorScheme.primary)
		assertEquals(classicScheme.background, asuka.colorScheme.background)
		assertNotEquals(authored.colorScheme.primary, asuka.colorScheme.primary)
		assertNotEquals(authored.visualPalette, visual)
		assertEquals(classicScheme.primary, visual.primary)
		assertEquals(classicScheme.secondary, visual.secondary)
		assertEquals(classicScheme.tertiary, visual.accent)
		assertEquals(classicScheme.primaryContainer, visual.selectedSurface)
		assertEquals(classicScheme.secondaryContainer, visual.chip)
		assertEquals(classicScheme.outline, visual.border)
		assertEquals(classicScheme.primary, visual.button)
		assertEquals(classicScheme.onPrimary, visual.onButton)
		assertEquals(classicScheme.primary, visual.accentGradientStart)
		assertNotEquals(authored.visualPalette.surfaceGradientStart, visual.surfaceGradientStart)
		assertEquals(authored.visualPalette.isModern, visual.isModern)
		assertEquals(authored.visualPalette.effectLevel, visual.effectLevel)
		assertEquals(authored.visualPalette.gradientStrength, visual.gradientStrength)
		assertEquals(authored.visualPalette.adaptiveCustomBackground, visual.adaptiveCustomBackground)
	}

	@Test
	fun `Classic-derived dark visual tokens follow the resolved dark scheme`() {
		val classicDark = darkColorScheme(
			primary = Color(0xFF8AD6C8),
			onPrimary = Color(0xFF003731),
			primaryContainer = Color(0xFF145047),
			secondary = Color(0xFFB3CCC5),
			secondaryContainer = Color(0xFF344B46),
			tertiary = Color(0xFFD2C08E),
			background = Color(0xFF0F1513),
			surface = Color(0xFF0F1513),
			surfaceContainer = Color(0xFF1B211F),
			surfaceContainerHigh = Color(0xFF252B29),
			outline = Color(0xFF89938F),
		)
		val resolved = resolve(
			paletteSource = MiyorareModernPaletteSource.CLASSIC_MIKU,
			preset = MiyorareThemePreset.MIYORARE,
			classicScheme = classicDark,
			darkTheme = true,
		)
		val visual = resolved.visualPalette

		assertEquals(classicDark.primary, visual.primary)
		assertEquals(classicDark.secondary, visual.secondary)
		assertEquals(classicDark.tertiary, visual.accent)
		assertEquals(classicDark.primaryContainer, visual.selectedSurface)
		assertEquals(classicDark.secondaryContainer, visual.chip)
		assertEquals(classicDark.outline, visual.border)
		assertEquals(classicDark.primary, visual.accentGradientStart)
	}

	@Test
	fun `switching back to Match Theme restores authored Modern semantics`() {
		val foreign = lightColorScheme(primary = Color(0xFF010203))
		val expected = resolve(
			paletteSource = MiyorareModernPaletteSource.MATCH_THEME,
			preset = MiyorareThemePreset.SAKURA,
		)
		val restored = resolveMiyorareThemeColors(
			paletteSource = MiyorareModernPaletteSource.MATCH_THEME,
			preset = MiyorareThemePreset.SAKURA,
			customAccent = MiyorareAppearance.DEFAULT_CUSTOM_ACCENT,
			darkTheme = false,
			amoled = false,
			effectLevel = VisualEffectLevel.BALANCED,
			classicDerivedColorScheme = foreign,
		)
		assertThemeSemanticallyEquals(expected, restored)
	}

	@Test
	fun `missing Classic resolution safely falls back to authored Modern palette`() {
		val expected = resolve(
			paletteSource = MiyorareModernPaletteSource.MATCH_THEME,
			preset = MiyorareThemePreset.AMBER,
		)
		val fallback = resolve(
			paletteSource = MiyorareModernPaletteSource.CLASSIC_AMBER,
			preset = MiyorareThemePreset.AMBER,
			classicScheme = null,
		)
		assertThemeSemanticallyEquals(expected, fallback)
	}

	@Test
	fun `Classic-derived AMOLED preserves Modern true-black foundation`() {
		val classicDark = darkColorScheme(
			primary = Color(0xFFA6C8FF),
			background = Color(0xFF111318),
			surface = Color(0xFF111318),
			surfaceContainer = Color(0xFF1D2024),
			surfaceContainerHigh = Color(0xFF272A2F),
		)
		val resolved = resolveMiyorareThemeColors(
			paletteSource = MiyorareModernPaletteSource.CLASSIC_TOTORO,
			preset = MiyorareThemePreset.MIYORARE,
			customAccent = MiyorareAppearance.DEFAULT_CUSTOM_ACCENT,
			darkTheme = true,
			amoled = true,
			effectLevel = VisualEffectLevel.BALANCED,
			classicDerivedColorScheme = classicDark,
		)
		val scheme = resolved.colorScheme
		val visual = resolved.visualPalette

		assertEquals(Color.Black, scheme.background)
		assertEquals(Color.Black, scheme.surface)
		assertEquals(Color.Black, scheme.surfaceDim)
		assertEquals(Color.Black, scheme.surfaceContainerLowest)
		assertEquals(Color.Black, scheme.surfaceContainerLow)
		assertEquals(Color.Black, scheme.surfaceContainer)
		assertEquals(Color(0xFF080808), scheme.surfaceContainerHigh)
		assertEquals(Color(0xFF101010), scheme.surfaceContainerHighest)
		assertEquals(classicDark.primary, scheme.primary)
		assertEquals(Color.Black, visual.backgroundGradientStart)
		assertEquals(Color.Black, visual.backgroundGradientMiddle)
		assertEquals(Color.Black, visual.backgroundGradientEnd)
		assertEquals(classicDark.primary, visual.primary)
	}

	private fun resolve(
		paletteSource: MiyorareModernPaletteSource,
		preset: MiyorareThemePreset,
		classicScheme: ColorScheme? = null,
		darkTheme: Boolean = false,
		amoled: Boolean = false,
	) = resolveMiyorareThemeColors(
		paletteSource = paletteSource,
		preset = preset,
		customAccent = MiyorareAppearance.DEFAULT_CUSTOM_ACCENT,
		darkTheme = darkTheme,
		amoled = amoled,
		effectLevel = VisualEffectLevel.BALANCED,
		classicDerivedColorScheme = classicScheme,
	)

	private fun assertThemeSemanticallyEquals(expected: MiyorareThemeColors, actual: MiyorareThemeColors) {
		assertEquals(expected.visualPalette, actual.visualPalette)
		assertEquals(semanticRoles(expected.colorScheme), semanticRoles(actual.colorScheme))
	}

	private fun semanticRoles(scheme: ColorScheme): List<Color> = listOf(
		scheme.primary,
		scheme.onPrimary,
		scheme.primaryContainer,
		scheme.onPrimaryContainer,
		scheme.inversePrimary,
		scheme.secondary,
		scheme.onSecondary,
		scheme.secondaryContainer,
		scheme.onSecondaryContainer,
		scheme.tertiary,
		scheme.onTertiary,
		scheme.tertiaryContainer,
		scheme.onTertiaryContainer,
		scheme.error,
		scheme.onError,
		scheme.errorContainer,
		scheme.onErrorContainer,
		scheme.background,
		scheme.onBackground,
		scheme.surface,
		scheme.onSurface,
		scheme.surfaceVariant,
		scheme.onSurfaceVariant,
		scheme.outline,
		scheme.outlineVariant,
		scheme.inverseSurface,
		scheme.inverseOnSurface,
		scheme.surfaceTint,
		scheme.scrim,
		scheme.surfaceBright,
		scheme.surfaceDim,
		scheme.surfaceContainerLowest,
		scheme.surfaceContainerLow,
		scheme.surfaceContainer,
		scheme.surfaceContainerHigh,
		scheme.surfaceContainerHighest,
	)
}
