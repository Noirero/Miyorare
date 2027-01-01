package org.koitharu.kotatsu.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import androidx.compose.ui.graphics.toArgb
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.miyorareColorForViewAttr
import org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors
import org.koitharu.kotatsu.download.ui.floating.DownloadBadgeColors
import org.koitharu.kotatsu.download.ui.floating.DownloadBadgeStatus
import org.koitharu.kotatsu.download.ui.floating.FloatingDownloadState
import org.koitharu.kotatsu.download.ui.floating.TransferProgress
import org.koitharu.kotatsu.download.ui.floating.TransferState
import org.koitharu.kotatsu.download.ui.floating.nextDownloadPercent

class DownloadChapterFinalizationRegressionTest {

	@Test
	fun `floating download badge sums actual pages and approaches a new total one point at a time`() {
		val queue = FloatingDownloadState()
		val first = TransferProgress(UUID.randomUUID(), TransferState.ACTIVE, 65, 100)
		val new = TransferProgress(UUID.randomUUID(), TransferState.ACTIVE, 0, 30)
		assertEquals(65, queue.update(listOf(first))?.percent)
		val next = checkNotNull(queue.update(listOf(first, new)))
		assertEquals(50, next.percent)
		assertEquals(2, next.count)
		val down = generateSequence(65) { if (it == 50) null else nextDownloadPercent(it, 50) }
		assertEquals((65 downTo 50).toList(), down.toList())
		val up = generateSequence(65) { if (it == 68) null else nextDownloadPercent(it, 68) }
		assertEquals(listOf(65, 66, 67, 68), up.toList())
		assertEquals(68, nextDownloadPercent(68, 68))
		assertNull(queue.update(listOf(first, new.copy(totalPages = 0)))?.percent)
	}

	@Test
	fun `floating download badge ignores historic results and reports observed terminal states`() {
		val queue = FloatingDownloadState()
		val first = TransferProgress(UUID.randomUUID(), TransferState.ACTIVE, 25, 100)
		val second = TransferProgress(UUID.randomUUID(), TransferState.PAUSED, 0, 0)
		assertNull(queue.update(listOf(first.copy(state = TransferState.FAILED))))
		assertEquals(DownloadBadgeStatus.PAUSED, queue.update(listOf(second))?.status)
		assertEquals(DownloadBadgeStatus.FAILED, queue.update(listOf(second.copy(state = TransferState.FAILED)))?.status)
		assertNull(queue.update(emptyList()))
		queue.update(listOf(first))
		assertEquals(DownloadBadgeStatus.COMPLETE, queue.update(listOf(first.copy(state = TransferState.SUCCEEDED)))?.status)
		queue.update(listOf(first))
		assertNull(queue.update(listOf(first.copy(state = TransferState.CANCELLED))))
	}

	@Test
	fun `floating download colors use Custom red and Emerald semantic roles in day and night`() {
		for (dark in listOf(false, true)) {
			fun colors(preset: MiyorareThemePreset): Int {
				val scheme = resolveMiyorareThemeColors(
					paletteSource = MiyorareModernPaletteSource.MATCH_THEME,
					preset = preset, customAccent = "#D62232", adaptivePalette = null,
					darkTheme = dark, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
				).colorScheme
				val badge = DownloadBadgeColors.resolve { requireNotNull(scheme.miyorareColorForViewAttr(it)) }
				assertEquals(scheme.primary.toArgb(), badge.accent)
				assertEquals(scheme.onPrimary.toArgb(), badge.onAccent)
				assertEquals(scheme.surface.toArgb(), badge.surface)
				assertEquals(scheme.onSurface.toArgb(), badge.content)
				assertEquals(scheme.error.toArgb(), badge.error)
				assertEquals(scheme.outlineVariant.toArgb(), badge.track)
				return badge.accent
			}
			assertTrue(colors(MiyorareThemePreset.CUSTOM) != colors(MiyorareThemePreset.EMERALD))
		}
	}

	@Test
	fun `multiple cbz chapter finalization closes archive only once`() {
		val source = File(
			"src/main/kotlin/org/koitharu/kotatsu/local/data/output/LocalMangaDirOutput.kt",
		).readText()

		val finalizer = source.substringAfter("private suspend fun ZipOutput.flushAndFinish()")
			.substringBefore("private fun chapterFileName")
		val executable = finalizer
			.lineSequence()
			.map { it.substringBefore("//") }
			.joinToString("")
			.replace(Regex("\\s+"), "")

		assertTrue(
			"Closing ZipOutput must be the single terminal operation for a completed chapter",
			executable.contains("try{close()null}"),
		)
		assertFalse(
			"Do not finish and then close the same ZipOutput; close already finalizes ZipOutputStream",
			executable.contains("finish()"),
		)
		assertTrue(
			"A chapter is complete only after its final CBZ exists and is non-empty",
			executable.contains("check(resFile.isFile&&resFile.length()>0L)"),
		)
	}
}
