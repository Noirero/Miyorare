package org.koitharu.kotatsu.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel

class NormalChoiceColorsTest {

	@Test fun nonPurpleChoicesRetainTonalSurfacesAndReadableContent() {
		val presets = listOf(
			MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD,
			MiyorareThemePreset.CYAN, MiyorareThemePreset.AMBER,
		)
		for (preset in presets) for (dark in listOf(false, true)) {
			for (amoled in if (dark) listOf(false, true) else listOf(false)) {
				val colors = resolveMiyorareThemeColors(
					paletteSource = MiyorareModernPaletteSource.MATCH_THEME,
					preset = preset,
					customAccent = "#D62232",
					darkTheme = dark,
					amoled = amoled,
					effectLevel = VisualEffectLevel.BALANCED,
				).colorScheme
				val mode = "$preset dark=$dark amoled=$amoled"
				assertNotEquals(mode, colors.primary, colors.primaryContainer)
				assertNotEquals(mode, colors.primaryContainer, colors.surfaceContainer)
				assertNotEquals(mode, colors.primary, colors.onSurfaceVariant)
				assertTrue(mode, contrast(colors.onPrimaryContainer, colors.primaryContainer) >= 4.5f)
				assertTrue(mode, contrast(colors.onSurfaceVariant, colors.surfaceContainer) >= 4.5f)
				assertTrue(mode, contrast(colors.onPrimary, colors.primary) >= 3f)
			}
		}
	}

	private fun contrast(a: Color, b: Color): Float {
		val first = a.luminance()
		val second = b.luminance()
		return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
	}
}
