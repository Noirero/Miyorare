package org.koitharu.kotatsu.details.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.MangaDetailsVisualStyle
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.prefs.forContent

class MangaDetailsMaterialTest {
	@Test
	fun storedIdsAreStableAndFutureValuesUseClassic() {
		val ids = listOf("classic", "signature", "aurora", "titanium", "obsidian", "cinematic",
			"manga_ink", "nexus", "royal", "atelier", "bloom")
		assertEquals(ids, MangaDetailsVisualStyle.entries.map { it.id })
		for (style in MangaDetailsVisualStyle.entries) {
			assertEquals(style, MangaDetailsVisualStyle.fromStoredValue(style.id))
		}
		for (unknown in listOf(null, "future-material", "COMPACT", 3)) {
			assertEquals(MangaDetailsVisualStyle.CLASSIC, MangaDetailsVisualStyle.fromStoredValue(unknown))
		}
	}

	@Test
	fun privateUnknownAndNonMangaContentKeepTheExistingRenderer() {
		val style = MangaDetailsVisualStyle.AURORA
		assertEquals(style, style.forContent(isNormal = true, isManga = true))
		assertEquals(MangaDetailsVisualStyle.CLASSIC, style.forContent(isNormal = false, isManga = true))
		assertEquals(MangaDetailsVisualStyle.CLASSIC, style.forContent(isNormal = true, isManga = false))
	}

	@Test
	fun firstEligibleContentWaitsForItsOwnMembershipAndPreferenceInEitherOrder() {
		val selected = MangaDetailsVisualStyle.MANGA_INK
		val classic = MangaDetailsVisualStyle.CLASSIC
		val checking = DetailsMembership(12)
		val normal = DetailsMembership(12, PrivateContentState.NORMAL, pending = false)
		val inaccessible = DetailsMembership(12, PrivateContentState.UNKNOWN, pending = false)
		val privateItem = DetailsMembership(12, PrivateContentState.PRIVATE, pending = false)
		assertNull(checking.presentationStyle(12, true, selected, false))
		assertNull(normal.presentationStyle(12, true, null, false))
		assertNull(normal.presentationStyle(13, true, selected, false))
		assertEquals(selected, normal.presentationStyle(12, true, selected, false))
		assertEquals(classic, checking.presentationStyle(12, true, classic, false))
		assertEquals(classic, checking.presentationStyle(12, true, selected, true))
		assertEquals(classic, normal.presentationStyle(12, false, selected, false))
		assertEquals(classic, inaccessible.presentationStyle(12, true, selected, false))
		assertEquals(classic, privateItem.presentationStyle(12, true, selected, false))
	}

	@Test
	fun allStylesResolveBothModesAndKeepReadableSolidColorRoles() {
		val neutral = listOf(Color.Black, Color.White, Color(0xFF767676), Color(0xFF3542E8))
		val effects = VisualEffectLevel.BALANCED
		for (dark in listOf(false, true)) {
			assertNull(resolveMangaDetailsMaterial(MangaDetailsVisualStyle.CLASSIC, dark, Color.Red, effects))
			val surfaces = MangaDetailsVisualStyle.entries.drop(1).map { style ->
				for (themeAccent in neutral) {
					val p = requireNotNull(resolveMangaDetailsMaterial(style, dark, themeAccent, effects))
					assertTrue("$style foreground", detailsContrast(p.ink, p.surface) >= 4.5f)
					assertTrue("$style selected foreground", detailsContrast(p.ink, p.selected) >= 4.5f)
					assertTrue("$style theme accent", detailsContrast(p.accent, p.surface) >= 4.5f)
					assertTrue("$style Read label", detailsContrast(p.onAccent, p.accent) >= 4.5f)
				}
				requireNotNull(resolveMangaDetailsMaterial(style, dark, Color.Red, effects)).surface
			}
			assertEquals(10, surfaces.toSet().size)
		}
		for (style in MangaDetailsVisualStyle.entries.drop(1)) {
			val dark = requireNotNull(resolveMangaDetailsMaterial(style, true, Color.Cyan, effects))
			val light = requireNotNull(resolveMangaDetailsMaterial(style, false, Color.Cyan, effects))
			val amoled = requireNotNull(resolveMangaDetailsMaterial(style, true, Color.Cyan, effects, amoled = true))
			assertNotEquals(dark.surface, light.surface)
			assertEquals(Color.Black, amoled.background)
			assertEquals(dark.surface, amoled.surface)
		}
	}

	@Test
	fun refinedAccentsRemainReadableOnRepresentativeTintedSurfaces() {
		val accents = listOf(Color(0xFF21876D), Color.Black, Color.White, Color(0xFF767676))
		for (style in MangaDetailsVisualStyle.entries.filter {
			it != MangaDetailsVisualStyle.CLASSIC && it != MangaDetailsVisualStyle.SIGNATURE &&
				it != MangaDetailsVisualStyle.TITANIUM
		}) for (dark in listOf(false, true)) for (accent in accents) {
			val material = requireNotNull(resolveMangaDetailsMaterial(style, dark, accent, VisualEffectLevel.FULL))
			val backings = listOf(
				material.background,
				material.edge.copy(alpha = 0.24f).compositeOver(material.surface),
				material.decoration.copy(alpha = 0.24f).compositeOver(material.surface),
			)
			for (backing in backings) {
				assertTrue("$style $dark accent on tinted material", detailsContrast(material.accent, backing) >= 4.5f)
			}
		}
	}

	@Test
	fun refinedMajorSurfacesKeepRepresentativeContrast() {
		val cases = listOf(
			MangaDetailsVisualStyle.OBSIDIAN to true,
			MangaDetailsVisualStyle.CINEMATIC to false,
			MangaDetailsVisualStyle.CINEMATIC to true,
			MangaDetailsVisualStyle.NEXUS to true,
			MangaDetailsVisualStyle.ROYAL to true,
			MangaDetailsVisualStyle.BLOOM to false,
			MangaDetailsVisualStyle.BLOOM to true,
		)
		val accents = listOf(Color(0xFF21876D), Color.Black, Color.White, Color(0xFF767676), Color(0xFF3542E8))
		for ((style, dark) in cases) for (effect in VisualEffectLevel.entries) for (accent in accents) {
			val material = requireNotNull(resolveMangaDetailsMaterial(style, dark, accent, effect))
			val panel = material.surface.copy(alpha = 0.80f).compositeOver(if (dark) Color.White else Color.Black)
			val backings = when (style) {
				MangaDetailsVisualStyle.OBSIDIAN -> listOf(Color.White.copy(alpha = 0.22f).compositeOver(material.surface))
				MangaDetailsVisualStyle.CINEMATIC -> listOf(panel, material.decoration.copy(alpha = if (dark) 0.12f else 0.22f).compositeOver(panel))
				MangaDetailsVisualStyle.NEXUS -> listOf(material.edge.copy(alpha = 0.32f).compositeOver(material.surface))
				MangaDetailsVisualStyle.BLOOM -> {
					val peach = Color(0xFFF5B68E)
					val samples = listOf(
						peach.copy(alpha = 0.20f).compositeOver(material.surface),
						peach.copy(alpha = 0.20f).compositeOver(material.background),
						material.edge.copy(alpha = 0.23f).compositeOver(material.background),
					)
					if (dark) samples + listOf(
						material.decoration.copy(alpha = 0.06f).compositeOver(
							material.edge.copy(alpha = 0.26f).compositeOver(material.background)),
						peach.copy(alpha = 0.26f).compositeOver(
							material.edge.copy(alpha = 0.06f).compositeOver(material.background)),
					) else samples
				}
				else -> listOf(material.surface, material.decoration.copy(alpha = 0.24f).compositeOver(material.surface))
			}
			for (backing in backings) {
				assertTrue("$style $dark $effect foreground", detailsContrast(material.ink, backing) >= 4.5f)
				assertTrue("$style $dark $effect accent", detailsContrast(material.accent, backing) >= 4.5f)
				if ((style == MangaDetailsVisualStyle.OBSIDIAN && dark) ||
					(style == MangaDetailsVisualStyle.CINEMATIC && !dark) ||
					(style == MangaDetailsVisualStyle.BLOOM && dark)) {
					assertTrue("$style $dark $effect muted foreground", detailsContrast(material.mutedInk, backing) >= 4.5f)
				}
			}
			assertTrue("$style $dark selected foreground", detailsContrast(material.ink, material.selected) >= 4.5f)
			assertTrue("$style $dark Read foreground", detailsContrast(material.onAccent, material.accent) >= 4.5f)
		}
	}
}
