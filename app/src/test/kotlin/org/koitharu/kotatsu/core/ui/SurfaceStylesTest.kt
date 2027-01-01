package org.koitharu.kotatsu.core.ui

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.*

class SurfaceStylesTest {
	@Test fun navigationRespectsBothMotionLimitsAfterRestoringPreferences() {
		for (reduce in listOf(false, true)) for (economy in listOf(false, true)) {
			val style = SurfaceStyles(reduceMotion = reduce, economy = economy)
			assertEquals(reduce || economy, checkNotNull(SurfaceStyles.parse(style.encode())).minimalNavigationMotion)
		}
	}

	private val nav = SurfacePart.NAVIGATION
	private val glass = SurfaceChoice(SurfaceStyle.LIQUID)
	private val soft = SurfaceChoice(SurfaceStyle.SOFT, 80)
	private val colors = SurfaceTokens(0xff151515.toInt(), 0xfffafafa.toInt(), 0xffb70000.toInt(),
		0xffffffff.toInt(), 0xffeeaaaa.toInt())

	@Test fun globalStyleOverridesCopyLockAndReset() {
		val mix = SurfaceStyles(glass).choose(nav, soft)
		assertEquals(soft, mix.resolve(nav))
		assertEquals(glass, mix.resolve(SurfacePart.SEARCH))
		val copied = mix.choose(SurfacePart.SEARCH, mix.resolve(nav))
		assertEquals(soft, copied.resolve(SurfacePart.SEARCH))
		val pinned = mix.lock(SurfacePart.PANELS, true).lock(nav, true)
		for (preset in SurfacePreset.entries) {
			val updated = pinned.preset(preset)
			assertEquals(soft, updated.resolve(nav))
			assertEquals(glass, updated.resolve(SurfacePart.PANELS))
			assertEquals(updated.main, updated.follow(nav).resolve(nav))
			assertFalse(nav in updated.follow(nav).locked)
		}
		assertEquals(glass, SurfaceStyles().preset(SurfacePreset.NAVIGATION).resolve(nav))
		assertEquals(SurfaceStyles(), mix.preset(SurfacePreset.DEFAULT))
	}

	@Test fun backupRoundTripIncludesAllSectionsAndRemainsBounded() {
		for (style in SurfaceStyle.entries) {
			var value = SurfaceStyles(SurfaceChoice(style), economy = true, reduceMotion = true)
			for (part in SurfacePart.entries) value = value.choose(part, SurfaceChoice(style, 100)).lock(part, true)
			assertEquals(value, SurfaceStyles.parse(value.encode()))
		}
		for (raw in listOf(null, 1, "", "1|UNKNOWN:60|true|true", "2|SOFT:10|true|false",
			"1|LIQUID:101|false|true", "1|SOFT:50|true|true|PANELS:SOFT:-1:true",
			"1|SOFT:50|true|true|PANELS:CALM:30:true|PANELS:CALM:30:true", "x".repeat(257))) {
			assertNull(SurfaceStyles.parse(raw))
		}
		assertEquals(SurfaceStyle.DEFAULT, (SurfaceStyles.parse(null) ?: SurfaceStyles()).main.style)
	}

	@Test fun allFinishesRespectIntensityContrastMotionAndIsolation() {
		val finishes = mutableSetOf<SurfaceMaterial>()
		for (style in SurfaceStyle.entries) for (level in listOf(0, 50, 100)) {
			val settings = SurfaceStyles(SurfaceChoice(style, level), reduceMotion = true)
			assertNull(settings.material(nav, colors, false, false, true))
			assertNull(settings.material(nav, colors, true, true, true))
			val material = settings.material(nav, colors, true, false, true)
			if (style == SurfaceStyle.DEFAULT) {
				assertNull(material)
				continue
			}
			requireNotNull(material)
			if (level == 50) finishes += material
			assertTrue(material.reduceMotion)
			assertEquals(level == 0 || style == SurfaceStyle.RAISED || style == SurfaceStyle.ACRYLIC, material.blurDp == 0f)
			assertTrue(minimumContrast(material.fill, material.ink) >= 4.5)
			for (fallback in listOf(settings.material(nav, colors, true, false, false),
				settings.copy(economy = true).material(nav, colors, true, false, true),
				settings.material(nav, colors, true, false, true, solid = true))) {
				assertEquals(255, requireNotNull(fallback).fill ushr 24)
				assertEquals(0f, fallback.blurDp, 0f)
			}
		}
		assertEquals(6, finishes.size)
		assertEquals(7, SurfaceStyle.entries.map { it.symbol }.distinct().size)
	}

	@Test fun fullStrengthGlassHasDistinctOpticsEvenOnAmoled() {
		val styles = SurfaceStyle.entries.filter { it != SurfaceStyle.DEFAULT }
		fun material(style: SurfaceStyle, strength: Int, economy: Boolean = false) = requireNotNull(
			SurfaceStyles(SurfaceChoice(style, strength), economy = economy)
				.material(nav, colors, true, false, true),
		)
		val full = styles.associateWith { material(it, 100) }
		for ((style, finish) in full) {
			val zero = material(style, 0)
			val half = material(style, 50)
			val saving = material(style, 100, true)
			assertEquals(255, zero.glass ushr 24)
			assertEquals(0, zero.shine ushr 24)
			assertEquals(255, saving.glass ushr 24)
			assertTrue(saving.depth <= .4f)
			assertTrue(saving.shine ushr 24 < finish.shine ushr 24)
			if (style == SurfaceStyle.RAISED || style == SurfaceStyle.ACRYLIC) {
				assertEquals(style == SurfaceStyle.RAISED, finish.raised)
				assertEquals(0f, finish.blurDp)
				assertEquals(0f, half.blurDp)
				assertEquals(255, half.glass ushr 24)
				assertEquals(255, finish.glass ushr 24)
			} else {
				assertTrue(finish.glass ushr 24 < half.glass ushr 24)
				assertTrue(finish.blurDp > half.blurDp && half.blurDp > 0f)
			}
		}
		assertEquals(6, full.values.map { (it.glass ushr 24) to it.raised }.distinct().size)
		assertEquals(setOf(SurfaceStyle.RAISED, SurfaceStyle.ACRYLIC), full.filterValues { it.glass ushr 24 == 255 }.keys)
		assertEquals(SurfaceStyle.LIQUID, full.minBy { it.value.glass ushr 24 }.key)
		assertEquals(SurfaceStyle.LUMINOUS, full.maxBy { it.value.shine ushr 24 }.key)
		assertEquals(SurfaceStyle.CALM, full.maxBy { it.value.blurDp }.key)
		assertEquals(SurfaceStyle.LIQUID, full.filterValues { it.blurDp > 0f }.minBy { it.value.blurDp }.key)
		val liquid = full.getValue(SurfaceStyle.LIQUID)
		val luminous = full.getValue(SurfaceStyle.LUMINOUS)
		val calm = full.getValue(SurfaceStyle.CALM)
		val soft = full.getValue(SurfaceStyle.SOFT)
		assertTrue((luminous.glass ushr 24) - (liquid.glass ushr 24) >= 60)
		assertTrue((soft.glass ushr 24) - (calm.glass ushr 24) >= 90)
		assertEquals(255, full.getValue(SurfaceStyle.ACRYLIC).glass ushr 24)
		assertEquals(SurfaceStyle.RAISED, full.maxBy { it.value.shade ushr 24 }.key)
		for (style in styles) {
			val fallback = requireNotNull(SurfaceStyles(SurfaceChoice(style, 100))
				.material(nav, colors, true, false, true, solid = true))
			assertNotEquals(style.name, fallback.crest, fallback.recess)
			assertEquals(255, fallback.crest ushr 24)
			assertEquals(255, fallback.recess ushr 24)
		}
		// Milk glass must keep the dark host's light foreground in night mode.
		assertEquals(colors.content, full.getValue(SurfaceStyle.SOFT).ink)
		assertEquals(colors.content, full.getValue(SurfaceStyle.LIQUID).ink)
	}

	@Test fun opticalTreatmentsAreIndependentAndScaleWithMotionAndPowerSettings() {
		fun render(style: SurfaceStyle, strength: Int, economy: Boolean = false, reduce: Boolean = false) =
			requireNotNull(SurfaceStyles(SurfaceChoice(style, strength), economy = economy, reduceMotion = reduce)
				.material(nav, colors, true, false, true))
		val full = SurfaceStyle.entries.filter { it != SurfaceStyle.DEFAULT }.associateWith { render(it, 100) }
		assertEquals(6, full.values.map { it.optics }.distinct().size)
		assertEquals(1f, full.getValue(SurfaceStyle.LIQUID).optics.refraction)
		assertTrue(full.getValue(SurfaceStyle.CALM).optics.desaturation > .8f)
		assertEquals(1f, full.getValue(SurfaceStyle.LUMINOUS).optics.reflection)
		assertEquals(1f, full.getValue(SurfaceStyle.ACRYLIC).optics.grain)
		assertEquals(1f, full.getValue(SurfaceStyle.SOFT).optics.diffusion)
		assertEquals(SurfaceOptics(), full.getValue(SurfaceStyle.RAISED).optics)
		for ((style, finish) in full) {
			val balanced = render(style, 50)
			val zero = render(style, 0)
			val saving = render(style, 100, economy = true)
			assertEquals(SurfaceOptics(), zero.optics)
			assertEquals(colors.surface, zero.body)
			assertEquals(0f, saving.blurDp)
			assertEquals(0f, saving.optics.refraction)
			assertEquals(0f, saving.optics.grain)
			assertTrue(saving.optics.reflection <= .4f)
			assertTrue((zero.shine ushr 24) < (balanced.shine ushr 24))
			assertTrue((balanced.shine ushr 24) < (finish.shine ushr 24))
			assertEquals(colors.content, finish.ink)
			assertTrue(luma(finish.body) < .18)
		}
		assertEquals(0f, render(SurfaceStyle.LIQUID, 100, reduce = true).optics.refraction)
		assertTrue(render(SurfaceStyle.LUMINOUS, 100, reduce = true).optics.reflection < .5f)
	}
}
