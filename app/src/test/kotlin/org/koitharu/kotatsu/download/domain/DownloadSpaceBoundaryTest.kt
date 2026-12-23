package org.koitharu.kotatsu.download.domain

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class DownloadSpaceBoundaryTest {
	@get:Rule val temp = TemporaryFolder()

	@Test fun deepestDestinationWinsIncludingHistoricalRoots() {
		val normal = listOf("/books", "/old", "/old/private/normal")
		val restricted = listOf("/books/privyy", "/old/private")
		val boundary = DownloadSpaceBoundary(normal, restricted)
		assertFalse(boundary.allows("/books/privyy/downloads/a"))
		assertTrue(boundary.allows("/books/privyy2/downloads/a"))
		assertTrue(boundary.allows("/books/PRIVYY/downloads/a"))
		assertFalse(boundary.allows("/old/private/downloads/a"))
		assertTrue(boundary.allows("/old/private/normal/downloads/a"))
		assertFalse(DownloadSpaceBoundary(restricted, normal).allows("/old/private/normal/downloads/a"))
		assertFalse(boundary.allows("/other/downloads/a"))
	}

	@Test fun sharedDestinationNeedsIndependentEvidence() {
		val boundary = DownloadSpaceBoundary(listOf("/library"), listOf("/library"))
		assertFalse(boundary.allows("/library/downloads/a"))
		assertTrue(boundary.allows("/library/downloads/a", owned = true))
		assertFalse(DownloadSpaceBoundary(listOf("/library"), listOf("/library/private"))
			.allows("/library/private/downloads/a", owned = true))
	}

	@Test fun rejectEscapesMissingAndReclassifiedPathsWithoutChangingFiles() {
		val root = temp.newFolder("root")
		val nested = File(root, "nested").apply { mkdir() }
		val privateCopy = File(nested, "copy").apply { writeText("private") }
		val normalCopy = File(root, "copy").apply { writeText("normal") }
		val normal = DownloadSpaceBoundary.physical(listOf(root), listOf(nested))!!
		val restricted = DownloadSpaceBoundary.physical(listOf(nested), listOf(root))!!
		assertTrue(normal.allowsFile(normalCopy))
		assertTrue(restricted.allowsFile(privateCopy))
		assertFalse(normal.allowsFile(privateCopy, owned = true))
		assertFalse(normal.allowsFile(File(root, "missing")))
		assertTrue(normal.allowsTarget(File(root, "new/book"), owned = true))
		assertFalse(normal.allowsTarget(File(nested, "new/book"), owned = true))
		val directoryLink = Files.createSymbolicLink(File(root, "redirect").toPath(), nested.toPath())
		assertFalse(normal.allowsTarget(File(directoryLink.toFile(), "new"), owned = true))
		val link = Files.createSymbolicLink(File(root, "link").toPath(), privateCopy.toPath())
		assertFalse(normal.allowsFile(link.toFile(), owned = true))
		assertFalse(restricted.allowsFile(link.toFile()))
		assertEquals("normal", normalCopy.readText())
		assertEquals("private", privateCopy.readText())
	}
}
