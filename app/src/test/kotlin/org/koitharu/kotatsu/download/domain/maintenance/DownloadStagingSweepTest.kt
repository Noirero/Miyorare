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

	@Test fun inaccessibleSecondListingKeepsStagingAndContinuesWithOtherRoots() {
		val good = temp.newFolder("sd")
		val stage = file(good, "Chapter.cbz.tmp", 12, 2 * day)
		for (failure in listOf(SecurityException(), java.io.IOException(), null)) {
			val old = object : File(temp.newFolder().path) {
				override fun listFiles(): Array<File>? {
					if (failure != null) throw failure
					return null
				}
			}
			val failed = mutableListOf<File>()
			val result = DownloadStagingSweep.sweep(emptyList(), listOf(old, good), listOf(good),
				emptySet(), emptySet(), now, onUnavailable = { failed += it })
			assertEquals(listOf(old), failed)
			assertEquals(setOf(stage.canonicalPath), result.remainingStaleStagingPaths)
			assertEquals(0, result.sweptFiles)
			assertTrue(stage.exists())
		}
	}

	@Test fun stagingInventoryNeverFollowsLinksOrTreatsDirectoriesAsPartials() {
		val book = temp.newFolder("book")
		val original = file(book, "Chapter.cbz", 21, 2 * day)
		val link = java.nio.file.Files.createSymbolicLink(File(book, "fake.cbz.tmp").toPath(), original.toPath())
		val directory = File(book, "dir.cbz.tmp").apply { mkdir() }
		val other = file(book, "unknown.tmp", 11, 2 * day)
		val result = DownloadStagingSweep.sweep(listOf(book), listOf(temp.root), listOf(temp.root),
			emptySet(), emptySet(), now, deleteStale = false)
		assertTrue(result.remainingStaleStagingPaths.isEmpty())
		assertFalse(DownloadStagingSweep.isRegularStaging(link.toFile()))
		assertFalse(DownloadStagingSweep.isRegularStaging(directory))
		assertFalse(DownloadStagingSweep.isRegularStaging(other))
		assertEquals(21L, original.length())
		assertTrue(java.nio.file.Files.isSymbolicLink(link))
	}

	@Test fun siblingArchivesShareOneStagingListing() {
		var listings = 0
		val source = object : File(temp.newFolder("source").path) {
			override fun listFiles(): Array<File>? {
				listings++
				return super.listFiles()
			}
		}
		val archives = List(32) { i ->
			object : File(source, "$i.cbz") {
				override fun getParentFile(): File = source
			}.apply { createNewFile() }
		}
		DownloadStagingSweep.sweep(archives, listOf(temp.root), listOf(temp.root), emptySet(), emptySet(), now)
		assertEquals(1, listings)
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
			containers = listOf(manga, active),
			destinationRoots = listOf(temp.root),
			downloadAreas = listOf(temp.root),
			protectedContainerPaths = setOf(active.canonicalPath),
			protectedSourcePaths = emptySet(),
			nowMs = now,
		)

		assertEquals(1, result.sweptFiles)
		assertEquals(70L, result.remainingStaleStagingBytes)
		assertFalse(stale.exists())
		assertTrue(fresh.exists())
		assertTrue(chapter.exists())
		assertTrue(activeStale.exists())
	}

	@Test
	fun `sweep covers sibling source hidden novel and legacy staging but protects a first active download`() {
		val root = temp.newFolder("root")
		fun dir(path: String) = File(root, path).apply { mkdirs() }
		val source = dir("downloads/Source (EN)")
		val title = dir("downloads/Source (EN)/Title")
		val hidden = dir("downloads/Source (EN)/.Hidden Title")
		val novel = dir("downloads/00.Novel/Source (EN)/Novel")
		val legacy = dir("Source/Legacy")
		val stale = listOf(
			file(title, "Chapter 1.cbz.tmp", 10, ageMs = 2 * day),
			file(source, "Single.cbz.tmp", 11, ageMs = 2 * day),
			file(source, "Single.cbz.bak.tmp", 12, ageMs = 2 * day),
			file(hidden, "Chapter 1.cbz.tmp", 13, ageMs = 2 * day),
			file(novel, "Chapter 1.epub.tmp", 14, ageMs = 2 * day),
			file(legacy, "Chapter 1.cbz.tmp", 15, ageMs = 2 * day),
			file(File(root, "Source"), "Legacy Single.cbz.tmp", 16, ageMs = 2 * day),
		)
		val fresh = file(source, "Fresh.cbz.tmp", 20, ageMs = 60_000L)
		// The container of a first active download does not exist yet; only its
		// staging sibling does. The expected container path still protects it.
		val activeStaging = file(source, "Active.cbz.tmp", 21, ageMs = 2 * day)
		val exhentaiStaging = file(source, ".miyorare-exhentai-active.cbz.tmp", 22, ageMs = 2 * day)
		val outside = file(temp.newFolder("local"), "Imported.cbz.tmp", 23, ageMs = 2 * day)

		val result = DownloadStagingSweep.sweep(
			containers = emptyList(),
			destinationRoots = listOf(root),
			downloadAreas = listOf(File(root, "downloads")),
			protectedContainerPaths = setOf(File(source, "Active.cbz").canonicalPath),
			protectedSourcePaths = setOf(source.canonicalPath),
			nowMs = now,
		)

		assertEquals(stale.size, result.sweptFiles)
		assertEquals(43L, result.remainingStaleStagingBytes)
		stale.forEach { assertFalse(it.exists()) }
		assertTrue(fresh.exists())
		assertTrue(activeStaging.exists())
		assertTrue(exhentaiStaging.exists())
		assertTrue(outside.exists())
	}

	@Test
	fun `unknown active work inventories staging without deleting it`() {
		val root = temp.newFolder("root")
		val source = File(root, "downloads/Source (EN)").apply { mkdirs() }
		val stale = file(source, "Single.cbz.tmp", 30, ageMs = 2 * day)

		val result = DownloadStagingSweep.sweep(
			containers = emptyList(),
			destinationRoots = listOf(root),
			downloadAreas = listOf(File(root, "downloads")),
			protectedContainerPaths = emptySet(),
			protectedSourcePaths = emptySet(),
			nowMs = now,
			deleteStale = false,
		)

		assertEquals(0, result.sweptFiles)
		assertEquals(30L, result.remainingStaleStagingBytes)
		assertTrue(stale.exists())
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
	fun `resume cache prune is skipped when active work cannot be read`() {
		val cache = temp.newFolder("cache")
		val oldDir = File(cache, "download-resume/42/7").apply { mkdirs() }
		val old = file(oldDir, "0-1.ready", 10, ageMs = 8 * day)

		assertFalse(DownloadStagingSweep.pruneResumeCacheIfActiveKnown(cache, null, now))
		assertTrue(old.exists())

		assertTrue(DownloadStagingSweep.pruneResumeCacheIfActiveKnown(cache, emptySet(), now))
		assertFalse(old.exists())
	}

	@Test
	fun `unaccounted bytes count unverified containers and duplicate chapters only in downloads`() {
		val downloads = temp.newFolder("downloads")
		val manga = File(downloads, "Manga A").apply { mkdirs() }
		file(manga, "Chapter 1.cbz", 500, ageMs = day)
		file(manga, "Chapter 1 (1).cbz", 300, ageMs = day)
		assertEquals(
			300L,
			DownloadStagingSweep.unaccountedBytesOf(
				manga, DownloadMaintenanceStatus.HEALTHY, listOf(downloads), emptySet(),
			),
		)
		assertEquals(
			800L,
			DownloadStagingSweep.unaccountedBytesOf(
				manga, DownloadMaintenanceStatus.UNRESOLVED, listOf(downloads), emptySet(),
			),
		)
		assertEquals(
			0L,
			DownloadStagingSweep.unaccountedBytesOf(
				manga, DownloadMaintenanceStatus.UNAVAILABLE_STORAGE, listOf(downloads), emptySet(),
			),
		)

		val local = temp.newFolder("local")
		file(local, "Chapter 1.cbz", 500, ageMs = day)
		file(local, "Chapter 1 (1).cbz", 300, ageMs = day)
		assertEquals(
			0L,
			DownloadStagingSweep.unaccountedBytesOf(
				local, DownloadMaintenanceStatus.HEALTHY, listOf(downloads), emptySet(),
			),
		)
		assertEquals(
			0L,
			DownloadStagingSweep.unaccountedBytesOf(
				local, DownloadMaintenanceStatus.UNRESOLVED, listOf(downloads), emptySet(),
			),
		)
	}

	@Test
	fun `stale staging in an unverified or active container is counted exactly once`() {
		val root = temp.newFolder("root")
		val downloads = File(root, "downloads").apply { mkdirs() }
		val container = File(downloads, "Unresolved").apply { mkdirs() }
		file(container, "Chapter 1.cbz", 500, ageMs = day)
		file(container, "Chapter 1 (1).cbz", 300, ageMs = day)
		file(container, "Chapter 2.cbz.tmp", 100, ageMs = 2 * day)
		file(container, "Chapter 3.cbz.tmp", 40, ageMs = 60_000L)

		val sweep = DownloadStagingSweep.sweep(
			containers = listOf(container),
			destinationRoots = listOf(root),
			downloadAreas = listOf(downloads),
			protectedContainerPaths = setOf(container.canonicalPath),
			protectedSourcePaths = emptySet(),
			nowMs = now,
		)
		assertEquals(0, sweep.sweptFiles)
		assertEquals(100L, sweep.remainingStaleStagingBytes)

		val containerBytes = DownloadStagingSweep.unaccountedBytesOf(
			container,
			DownloadMaintenanceStatus.UNRESOLVED,
			listOf(downloads),
			sweep.remainingStaleStagingPaths,
		)
		// 500 + 300 duplicate + 40 fresh staging; the 100 stale staging bytes are
		// added once from the sweep result, for 940 total and no double count.
		assertEquals(840L, containerBytes)
		assertEquals(940L, containerBytes + sweep.remainingStaleStagingBytes)
	}
}
