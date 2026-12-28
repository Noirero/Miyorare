package org.koitharu.kotatsu.settings

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.MiyorareSettingsIconStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.classicMiyorareVisualPalette
import org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors
import org.koitharu.kotatsu.settings.compose.CategoryPalette
import org.koitharu.kotatsu.settings.compose.forSettingsIconSurface
import org.koitharu.kotatsu.settings.compose.settingsIconColors

class SettingsIconStyleRegressionTest {
	@Test fun detailTilesFollowCustomRedEmeraldAndViolet() {
		for (dark in listOf(false, true)) {
			val tiles = listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD, MiyorareThemePreset.VIOLET).map {
				val theme = resolveMiyorareThemeColors(
					MiyorareModernPaletteSource.MATCH_THEME, it, "#FF0000",
					darkTheme = dark, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
				)
				val scheme = theme.colorScheme
				val bubble = scheme.settingsIconColors()
				assertEquals(scheme.primaryContainer, bubble.container)
				assertEquals(scheme.onPrimaryContainer, bubble.onContainer)
				val directory = CategoryPalette.forKey("appearance", scheme.surface)
				assertEquals(if (dark) Color(0xFF4F378B) else CategoryPalette.Appearance.container, directory.container)
				assertNotEquals(directory, bubble)
				val surface = theme.visualPalette.forSettingsIconSurface(scheme)
				assertEquals(theme.visualPalette, surface)
				assertFalse(directory.container in listOf(
					surface.iconGradientStart, surface.selectedSurface, surface.iconGradientEnd, bubble.onContainer,
				))
				Triple(surface.iconGradientStart, surface.selectedSurface, surface.iconGradientEnd)
			}
			assertEquals(3, tiles.distinct().size)
		}
	}

	@Test fun followThemePreservesLegacySettingsIconTreatment() {
		assertFalse(MiyorareSettingsIconStyle.FOLLOW_THEME.usesModernIcons(false))
		assertTrue(MiyorareSettingsIconStyle.FOLLOW_THEME.usesModernIcons(true))
	}

	@Test fun forcedStylesAreIndependentOfTheme() {
		for (modern in listOf(false, true)) {
			assertTrue(MiyorareSettingsIconStyle.MIYORARE.usesModernIcons(modern))
			assertFalse(MiyorareSettingsIconStyle.MATERIAL_3.usesModernIcons(modern))
		}
	}

	@Test fun manualModernIconsHaveVisibleSurfaceEvenWithClassicTheme() {
		for (colors in listOf(lightColorScheme(), darkColorScheme())) {
			val classicPalette = classicMiyorareVisualPalette(colors, VisualEffectLevel.BALANCED)
			assertFalse(classicPalette.isModern)
			val forced = classicPalette.forSettingsIconSurface(colors)
			assertTrue(forced.isModern)
			assertEquals(colors.primaryContainer, forced.iconGradientStart)
			assertEquals(colors.secondaryContainer, forced.iconGradientEnd)
			assertEquals(colors.outlineVariant, forced.borderHighlight)
		}
	}

	@Test fun customIsNotAnIncompletePersistedChoice() {
		assertEquals(listOf("FOLLOW_THEME", "MIYORARE", "MATERIAL_3"), MiyorareSettingsIconStyle.entries.map { it.name })
	}
}
