package org.koitharu.kotatsu.core.ui

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.*

class SurfacePaletteTest {
	@Test fun customRedAndEmeraldUseTheActiveSchemeOnLightAndDarkArtwork() {
		for ((dark, amoled) in listOf(true to false, false to false, true to true)) {
			val identities = mutableSetOf<Int>()
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				val theme = resolveMiyorareThemeColors(
					paletteSource = MiyorareModernPaletteSource.MATCH_THEME, preset = preset,
					customAccent = "#FC0000", darkTheme = dark, amoled = amoled, effectLevel = VisualEffectLevel.BALANCED,
				)
				val scheme = theme.colorScheme
				val tokens = SurfaceTokens(scheme.surface.toArgb(), scheme.onSurface.toArgb(),
					scheme.primary.toArgb(), scheme.onPrimary.toArgb(), theme.visualPalette.borderHighlight.toArgb())
				for (part in SurfacePart.entries) for (style in SurfaceStyle.entries) {
					if (style == SurfaceStyle.DEFAULT) continue
					for (strength in listOf(0, 50, 100)) {
						val material = requireNotNull(SurfaceStyles(SurfaceChoice(style, strength))
							.material(part, tokens, true, false, true))
						val key = "$preset dark=$dark amoled=$amoled $part $style $strength"
						assertEquals(key, tokens.content, material.ink)
						assertEquals(key, dark, luma(material.body) < luma(material.ink))
						if (dark) assertTrue(key, luma(material.body) < .18)
						if (style == SurfaceStyle.RAISED && strength == 100 &&
							(part == SurfacePart.NAVIGATION || part == SurfacePart.SEARCH)) {
							assertNotEquals(key, material.body, material.selection)
							assertNotEquals(key, material.crest, material.recess)
						}
						assertTrue(key, minimumContrast(material.fill, material.ink) >= 4.5)
						assertTrue(key, minimumContrast(material.selection, material.selectedInk) >= 4.5)
						assertTrue(key, minimumContrast(material.body, material.ink) >= 4.5)
						assertTrue(key, minimumContrast(material.crest, material.ink) >= 4.5)
						assertTrue(key, minimumContrast(material.recess, material.ink) >= 4.5)
						assertTrue(key, minimumContrast(material.selectedCrest, material.selectedInk) >= 4.5)
						if (part != SurfacePart.CATEGORIES) {
							assertEquals(key, tokens.accent, material.selection)
							identities += material.selection
						}
					}
				}
			}
			assertEquals(2, identities.size)
		}
	}
}
