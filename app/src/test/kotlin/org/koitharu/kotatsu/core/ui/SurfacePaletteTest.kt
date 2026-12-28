package org.koitharu.kotatsu.core.ui

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.*
import org.koitharu.kotatsu.list.ui.config.shelfFill
import org.koitharu.kotatsu.list.ui.config.shelfInk
import org.koitharu.kotatsu.local.files.fileInk
import org.koitharu.kotatsu.local.files.fileSurface

class SurfacePaletteTest {
	@Test fun favouritesShelfPickerFollowsCustomRedAndEmerald() {
		for ((dark, amoled) in listOf(false to false, true to false, true to true)) {
			val selected = listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD).map { preset ->
				val scheme = resolveMiyorareThemeColors(
					paletteSource = MiyorareModernPaletteSource.MATCH_THEME, preset = preset,
					customAccent = "#FC0000", darkTheme = dark, amoled = amoled, effectLevel = VisualEffectLevel.BALANCED,
				).colorScheme
				assertEquals(scheme.primary, scheme.shelfFill(true))
				assertEquals(scheme.onPrimary, scheme.shelfInk(true))
				assertEquals(scheme.surfaceContainerHigh, scheme.shelfFill(false))
				assertEquals(scheme.onSurface, scheme.shelfInk(false))
				scheme.shelfFill(true)
			}
			assertNotEquals(selected.first(), selected.last())
		}
	}

	@Test fun fileManagerRowsUseCustomRedAndEmeraldRoles() {
		for (dark in listOf(true, false)) {
			val selections = listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD).map { preset ->
				val scheme = resolveMiyorareThemeColors(
					paletteSource = MiyorareModernPaletteSource.MATCH_THEME, preset = preset,
					customAccent = "#FC0000", darkTheme = dark, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
				).colorScheme
				assertEquals(scheme.surface, scheme.fileSurface(false))
				assertEquals(scheme.onSurface, scheme.fileInk(false))
				assertEquals(scheme.primaryContainer, scheme.fileSurface(true))
				assertEquals(scheme.onPrimaryContainer, scheme.fileInk(true))
				scheme.fileSurface(true)
			}
			assertNotEquals(selections.first(), selections.last())
		}
	}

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
						assertTrue(key, material.rimDp in 0f..0.85f)
						assertEquals(key, strength == 0 || style == SurfaceStyle.SOFT, material.rimDp == 0f)
						if (strength == 100) {
							assertEquals(key, style == SurfaceStyle.LUMINOUS, material.rimDp > .8f)
						}
						if (style == SurfaceStyle.ACRYLIC || style == SurfaceStyle.RAISED) {
							assertEquals(key, 0f, material.blurDp, 0f)
							for (color in listOf(material.glass, material.fill, material.crest, material.recess, material.selectedFace)) {
								assertEquals(key, 255, color ushr 24)
							}
							if (strength == 100) assertNotEquals(key, material.crest, material.recess)
						}
						assertEquals(key, tokens.accent, material.accent)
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
						assertTrue(key, minimumContrast(material.selectedFace, material.selectedInk) >= 4.5)
						if (part == SurfacePart.NAVIGATION) {
							val styles = SurfaceStyles(SurfaceChoice(style, strength))
							val header = requireNotNull(styles.material(SurfacePart.SEARCH, tokens, true, false, true))
							assertEquals(key, header.glass, material.glass)
							assertEquals(key, header.optics, material.optics)
							assertEquals(key, header.ink, material.ink)
							assertEquals(key, header.selectedFace, material.selectedFace)
							assertTrue(key, material.navigation && !header.navigation)
							val search = header.forSearchRow()
							assertEquals(key, header.ink, search.ink)
							if (strength > 0 && (style == SurfaceStyle.CALM || style == SurfaceStyle.SOFT)) {
								assertTrue(key, search.blurDp > 0f && search.blurDp < header.blurDp)
								assertTrue(key, search.glass ushr 24 <= header.glass ushr 24)
							} else assertEquals(key, header, search)
							if (strength > 0 && style !in listOf(SurfaceStyle.RAISED, SurfaceStyle.ACRYLIC)) {
								assertTrue(key, header.blurDp < material.blurDp)
							}
							assertEquals(key, strength > 0 && style != SurfaceStyle.RAISED && style != SurfaceStyle.ACRYLIC, material.blurDp > 0f)
							assertTrue(key, material.blurDp >= header.blurDp)
							val saving = requireNotNull(styles.copy(economy = true).material(part, tokens, true, false, true))
							assertEquals(key, 0f, saving.blurDp, 0f)
							assertEquals(key, 255, saving.glass ushr 24)
							if (strength == 100 && style == SurfaceStyle.LUMINOUS) {
							// Nearly opaque, so the diagonal reflection behind the
							// checked face cannot show as a blotch on the first tab.
							assertTrue(key, material.selectedFace ushr 24 >= 225)
						}
						if (strength == 100 && style == SurfaceStyle.LIQUID) {
								assertTrue(key, material.blurDp > header.blurDp)
								assertTrue(key, material.selectedFace ushr 24 < 255)
							}
						}
						if (strength == 100 && part != SurfacePart.PANELS) {
							val transmission = 255 - (material.glass ushr 24)
							val range = when (style) {
								SurfaceStyle.LIQUID -> 245..255
								SurfaceStyle.CALM -> 225..244
								SurfaceStyle.LUMINOUS -> 180..210
								SurfaceStyle.ACRYLIC -> 0..0
								SurfaceStyle.SOFT -> 128..160
								SurfaceStyle.RAISED -> 0..0
								SurfaceStyle.DEFAULT -> error("Default has no custom material")
							}
							assertTrue(key, transmission in range)
							if (part == SurfacePart.CATEGORIES) {
								assertEquals(key, material.ink, material.selectedInk)
								// Every finish, Calm included, marks the selected
								// category with a near-opaque pill that differs
								// from the rail and stays readable under the ink.
								assertTrue(key, material.categoryOverlay ushr 24 >= 235)
								assertNotEquals(key, material.body, material.categoryOverlay)
								assertTrue(key, minimumContrast(material.categoryOverlay, material.ink) >= 4.5)
							}
						}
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
