package org.koitharu.kotatsu.download.domain.maintenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadStagingSweepTest {

	@get:Rule
	val temp = TemporaryFolder()

	private val now = 1_800_000_000_000L
	private val day = 24L * 60L * 60L * 1_000L

	private fun file(dir: File, name: String, bytes: Int, ageMs: Long): File {
		return File(dir, name).apply {
			writeBytes(ByteArray(bytes))
			setLastModified(now - ageMs)
		}
	}

	@Test
	fun `only stale staging files are swept and active containers are skipped`() {
		val manga = temp.newFolder("Manga A")
		val stale = file(manga, "Chapter 1.cbz.tmp", 100, ageMs = 2 * day)
		val fresh = file(manga, "Chapter 2.cbz.tmp", 50, ageMs = 60_000L)
		val chapter = file(manga, "Chapter 1.cbz", 500, ageMs = 30 * day)
		val active = temp.newFolder("Manga B")
		val activeStale = file(active, "Chapter 1.bak.tmp", 70, ageMs = 2 * day)

		val result = DownloadStagingSweep.sweep(
			listOf(manga, active), setOf(active.canonicalPath), now,
		)

		assertEquals(1, result.sweptFiles)
		assertEquals(50L, result.remainingStagingBytes)
		assertFalse(stale.exists())
		assertTrue(fresh.exists())
		assertTrue(chapter.exists())
		assertTrue(activeStale.exists())
	}

	@Test
	fun `resume cache ages out except for active downloads`() {
		val cache = temp.newFolder("cache")
		val oldDir = File(cache, "download-resume/42/7").apply { mkdirs() }
		val old = file(oldDir, "0-1.ready", 10, ageMs = 8 * day)
		val activeDir = File(cache, "download-resume/43/7").apply { mkdirs() }
		val kept = file(activeDir, "0-1.ready", 10, ageMs = 8 * day)

		DownloadStagingSweep.pruneResumeCache(cache, setOf(43L), now)

		assertFalse(old.exists())
		assertTrue(kept.exists())
	}

	@Test
	fun `unaccounted bytes count unverified containers and duplicate chapters only`() {
		val manga = temp.newFolder("Manga A")
		file(manga, "Chapter 1.cbz", 500, ageMs = day)
		file(manga, "Chapter 1 (1).cbz", 300, ageMs = day)
		assertEquals(
			300L,
			DownloadStagingSweep.unaccountedBytesOf(manga, DownloadMaintenanceStatus.HEALTHY),
		)
		assertEquals(
			800L,
			DownloadStagingSweep.unaccountedBytesOf(manga, DownloadMaintenanceStatus.UNRESOLVED),
		)
		assertEquals(
			0L,
			DownloadStagingSweep.unaccountedBytesOf(manga, DownloadMaintenanceStatus.UNAVAILABLE_STORAGE),
		)
	}
}
