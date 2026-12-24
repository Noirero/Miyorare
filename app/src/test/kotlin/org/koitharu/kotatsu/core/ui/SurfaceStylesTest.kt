package org.koitharu.kotatsu.core.ui

import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.*

class SurfaceStylesTest {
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
			assertEquals(level == 0 || style == SurfaceStyle.RAISED, material.blurDp == 0f)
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
			if (style == SurfaceStyle.RAISED) {
				assertTrue(finish.raised)
				assertEquals(255, finish.glass ushr 24)
			} else {
				assertTrue(finish.glass ushr 24 < half.glass ushr 24)
				assertTrue(finish.blurDp > half.blurDp && half.blurDp > 0f)
			}
		}
		assertEquals(6, full.values.map { it.glass ushr 24 }.distinct().size)
		assertEquals(SurfaceStyle.LIQUID, full.minBy { it.value.glass ushr 24 }.key)
		assertEquals(SurfaceStyle.LUMINOUS, full.maxBy { it.value.shine ushr 24 }.key)
		assertEquals(SurfaceStyle.ACRYLIC, full.maxBy { it.value.blurDp }.key)
		val liquid = full.getValue(SurfaceStyle.LIQUID)
		val luminous = full.getValue(SurfaceStyle.LUMINOUS)
		val calm = full.getValue(SurfaceStyle.CALM)
		val soft = full.getValue(SurfaceStyle.SOFT)
		assertTrue((luminous.glass ushr 24) - (liquid.glass ushr 24) >= 60)
		assertTrue((soft.glass ushr 24) - (calm.glass ushr 24) >= 90)
		assertTrue(full.getValue(SurfaceStyle.ACRYLIC).glass ushr 24 >= 200)
		assertEquals(SurfaceStyle.RAISED, full.maxBy { it.value.shade ushr 24 }.key)
		for (style in styles) {
			val fallback = requireNotNull(SurfaceStyles(SurfaceChoice(style, 100))
				.material(nav, colors, true, false, true, solid = true))
			assertNotEquals(style.name, fallback.crest, fallback.recess)
			assertEquals(255, fallback.crest ushr 24)
			assertEquals(255, fallback.recess ushr 24)
		}
		assertEquals(colors.surface, full.getValue(SurfaceStyle.SOFT).ink)
		assertEquals(colors.content, full.getValue(SurfaceStyle.LIQUID).ink)
	}
}
