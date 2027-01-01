package org.koitharu.kotatsu.download.ui.worker

import androidx.work.Data
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koitharu.kotatsu.core.prefs.DownloadFormat
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import java.io.File

class DownloadTaskTest {

	@Test
	fun `retry replaces the previous network grant and clears the initial pause in both spaces`() {
		for (space in FavouriteSpace.entries) {
			for (allow in listOf(false, true)) {
				fun request(paused: Boolean, metered: Boolean) = task(
					chapters = longArrayOf(3L, 7L), space = space, format = DownloadFormat.MULTIPLE_CBZ,
					paused = paused, metered = metered, silent = true, appendGalleryId = true, separateCopy = true,
				)
				val previous = request(paused = true, metered = !allow)
				val retry = DownloadTask(previous.toData()).forRetry(allow)
				assertEquals(request(paused = false, metered = allow), DownloadTask(retry.toData()))
				assertEquals(previous.uniqueWorkName(), retry.uniqueWorkName())
			}
		}
	}

	@Test
	fun `retry does not inherit legacy metered default or a one time grant`() {
		val legacy = DownloadTask(Data.Builder().putLong("manga_id", 42L).build())
		val once = legacy.forRetry(true)
		for (previous in listOf(legacy, once)) {
			val retry = previous.forRetry(false)
			assertEquals(false, retry.allowMeteredNetwork)
			assertEquals(false, retry.isPaused)
			assertNull(retry.chaptersIds)
			assertEquals(previous.uniqueWorkName(), retry.uniqueWorkName())
		}
	}

	@Test
	fun `equivalent chapter requests share stable work identity`() {
		val first = task(
			chapters = longArrayOf(3L, 1L, 3L, 2L),
			paused = false,
			silent = false,
			metered = true,
		)
		val second = task(
			chapters = longArrayOf(2L, 1L, 3L),
			paused = true,
			silent = true,
			metered = false,
		)

		assertEquals(first.uniqueWorkName(), second.uniqueWorkName())
	}

	@Test
	fun `different physical download targets keep separate identities`() {
		val base = task(chapters = longArrayOf(7L))
		assertNotEquals(base.uniqueWorkName(), task(chapters = longArrayOf(8L)).uniqueWorkName())
		assertNotEquals(base.uniqueWorkName(), task(chapters = longArrayOf(7L), destination = File("/tmp/other")).uniqueWorkName())
		assertNotEquals(base.uniqueWorkName(), task(chapters = longArrayOf(7L), space = FavouriteSpace.PRIVATE).uniqueWorkName())
		assertNotEquals(base.uniqueWorkName(), task(chapters = longArrayOf(7L), format = DownloadFormat.SINGLE_CBZ).uniqueWorkName())
	}

	@Test
	fun `whole manga identity does not collide with chapter subset`() {
		assertNotEquals(task(chapters = null).uniqueWorkName(), task(chapters = longArrayOf(1L, 2L)).uniqueWorkName())
	}

	@Test
	fun `existing work data defaults to ordinary download behavior`() {
		val legacy = DownloadTask(Data.Builder().putLong("manga_id", 42L).build())
		assertNull(legacy.chaptersIds)
		assertNull(DownloadTask(Data.Builder().putLongArray("chapters", longArrayOf()).build()).chaptersIds)
		assertNull(DownloadTask(task(chapters = null).toData()).chaptersIds)
		assertEquals(false, legacy.appendGalleryIdToChapterFile)
		assertEquals(false, legacy.downloadSeparateCopy)
		assertEquals(false, legacy.allowDiagnosticExport)
	}

	@Test
	fun `diagnostics permission survives WorkManager reconstruction without changing download identity`() {
		val normal = task(chapters = longArrayOf(7L), allowDiagnosticExport = true)
		val incognito = task(chapters = longArrayOf(7L), allowDiagnosticExport = false)
		assertEquals(normal, DownloadTask(normal.toData()))
		assertEquals(incognito, DownloadTask(incognito.toData()))
		assertNotEquals(normal, incognito)
		assertEquals(normal.uniqueWorkName(), incognito.uniqueWorkName())
	}

	@Test
	fun `chapter filename and separate copy choices survive reconstruction`() {
		val regular = task(chapters = longArrayOf(7L))
		val named = task(chapters = longArrayOf(7L), appendGalleryId = true)
		val separate = task(chapters = longArrayOf(7L), separateCopy = true)
		val both = task(chapters = longArrayOf(7L), appendGalleryId = true, separateCopy = true)
		val requests = listOf(regular, named, separate, both)
		assertEquals(4, requests.map { it.uniqueWorkName() }.toSet().size)
		for (request in requests) {
			val restored = DownloadTask(request.toData())
			assertEquals(request, restored)
			assertEquals(request.uniqueWorkName(), restored.uniqueWorkName())
		}
	}
	private fun task(
		chapters: LongArray?,
		destination: File = File("/tmp/downloads"),
		space: FavouriteSpace = FavouriteSpace.NORMAL,
		format: DownloadFormat? = null,
		paused: Boolean = false,
		silent: Boolean = false,
		metered: Boolean = true,
		appendGalleryId: Boolean = false,
		separateCopy: Boolean = false,
		allowDiagnosticExport: Boolean = false,
	) = DownloadTask(
		mangaId = 42L,
		isPaused = paused,
		isSilent = silent,
		chaptersIds = chapters,
		destination = destination,
		format = format,
		allowMeteredNetwork = metered,
		favouriteSpace = space,
		appendGalleryIdToChapterFile = appendGalleryId,
		downloadSeparateCopy = separateCopy,
		allowDiagnosticExport = allowDiagnosticExport,
	)
}
