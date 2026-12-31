package org.koitharu.kotatsu.local.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException

class LocalDownloadScannerTest {
	@get:Rule val temp = TemporaryFolder()

	@Test fun interruptedLegacyProbeReportsTheRootAndRecoversOnRescan() {
		val root = temp.newFolder("library")
		val source = temp.newFolder("library", "source")
		val book = temp.newFolder("library", "source", "Book")
		val chapter = File(book, "Chapter.cbz").apply { writeText("original") }
		val offline = File(temp.root, "offline")
		val other = temp.newFolder("other")
		val archive = File(other, "Other.zip").apply { createNewFile() }
		val roots = listOf(root, other)
		val unavailable = mutableListOf<File>()

		val found = LocalDownloadScanner.scanVisible(roots, { entry ->
			if (entry == book) {
				// Make the NIO iterator wrap a real missing-directory error during the probe.
				Files.newDirectoryStream(source.toPath()) {
					Files.move(source.toPath(), offline.toPath())
					Files.getLastModifiedTime(source.toPath())
					true
				}.use { it.iterator().hasNext() }
			}
			true
		}, unavailable::add)
		assertEquals(listOf(root), unavailable)
		assertEquals(listOf(archive), found)

		Files.move(offline.toPath(), source.toPath())
		assertEquals(listOf(book, archive), LocalDownloadScanner.scan(roots) { error("Unexpected failure") })
		assertEquals("original", chapter.readText())
	}

	@Test fun detachedSourceIsIncompleteEvenIfTheIteratorEndsNormally() {
		val root = temp.newFolder("library")
		val source = temp.newFolder("library", "source")
		val book = temp.newFolder("library", "source", "Book")
		val unavailable = mutableListOf<File>()
		val found = LocalDownloadScanner.scanVisible(listOf(root), { entry ->
			if (entry == book) Files.move(source.toPath(), File(temp.root, "offline").toPath())
			true
		}, unavailable::add)
		assertEquals(listOf(root), unavailable)
		assertEquals(emptyList<File>(), found)
	}

	@Test fun failedRootsCannotPublishPartialResultsOrBlockHealthyRoots() {
		val root = temp.newFolder("partial")
		File(root, "One.cbz").createNewFile()
		File(root, "Two.cbz").createNewFile()
		val broken = object : File(temp.root, "broken") {
			override fun getCanonicalPath(): String = throw IOException()
		}.apply { mkdir() }
		val other = temp.newFolder("other")
		val archive = File(other, "Other.cbz").apply { createNewFile() }
		val unavailable = mutableListOf<File>()
		var count = 0
		val found = LocalDownloadScanner.scanVisible(listOf(root, broken, other), { entry ->
			if (entry.parentFile == root && ++count == 2) throw SecurityException()
			true
		}, unavailable::add)
		assertEquals(setOf(root, broken), unavailable.toSet())
		assertEquals(listOf(archive), found)
	}

	@Test fun cancellationAndProgrammingErrorsEscape() {
		temp.newFile("Book.cbz")
		for (error in listOf(CancellationException(), IllegalArgumentException())) {
			assertThrows(error.javaClass) {
				LocalDownloadScanner.scanVisible(listOf(temp.root), {
					if (it != temp.root) throw error
					true
				}, { error("Unexpected storage failure") })
			}
		}
	}
}
