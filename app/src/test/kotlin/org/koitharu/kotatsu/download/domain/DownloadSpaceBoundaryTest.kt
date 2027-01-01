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

	@Test fun downloadLookupUsesActiveDestinationsAndStillRejectsRedirects() {
		val root = temp.newFolder("library")
		val vault = File(root, "private").apply { mkdir() }
		val old = temp.newFolder("old")
		val folder = File(root, "Book").apply { mkdir() }
		val link = Files.createSymbolicLink(File(root, "alias").toPath(), folder.toPath()).toFile()
		val normal = DownloadSpaceBoundary.physical(listOf(root, old), listOf(vault, root, old), active = root to vault)!!
		assertTrue(normal.allowsFile(folder))
		assertTrue(normal.canPrepareTarget(folder, owned = false))
		assertFalse(normal.allowsFile(link))
		assertFalse(normal.allowsFile(vault, owned = true))
		assertFalse(normal.allowsFile(old))
		val shared = DownloadSpaceBoundary.physical(listOf(root), listOf(root), active = root to root)!!
		assertFalse(shared.allowsFile(folder))
		assertFalse(shared.canPrepareTarget(folder, owned = false))
	}

	@Test fun strictBoundaryStillProtectsOccupiedNamesEvenAfterPrivateMoves() {
		val root = temp.newFolder("books")
		val nested = File(root, "private").apply { mkdir() }
		val existing = File(root, "Book").apply { mkdir() }
		val pending = File(root, "Book_1.cbz")
		File(pending.path + ".bak.tmp").writeText("recoverable")
		for (other in listOf(listOf(root), listOf(nested, root))) {
			val normal = DownloadSpaceBoundary.physical(listOf(root), other)!!
			assertFalse(normal.allowsFile(existing))
			assertFalse(normal.canPrepareTarget(existing, owned = false))
			assertFalse(normal.canPrepareTarget(pending, owned = false))
			assertTrue(normal.canPrepareTarget(existing, owned = true))
			assertTrue(normal.canPrepareTarget(File(root, "Book_2"), owned = false))
		}
		val separate = DownloadSpaceBoundary.physical(listOf(root), listOf(nested))!!
		assertTrue(separate.allowsFile(existing))
		assertTrue(separate.canPrepareTarget(existing, owned = false))
		assertFalse(separate.canPrepareTarget(File(nested, "Book"), owned = true))
	}

	@Test fun platformCacheAliasDoesNotAuthorizeChildLinksOrPrivateFiles() {
		val cache = temp.newFolder("data")
		val alias = Files.createSymbolicLink(File(temp.root, "user").toPath(), cache.toPath()).toFile()
		val local = File(alias, "book").apply { writeText("local") }
		val restricted = File(cache, "private").apply { mkdir() }
		val hidden = File(restricted, "book").apply { writeText("private") }
		val link = Files.createSymbolicLink(File(alias, "link").toPath(), hidden.toPath()).toFile()
		val normal = DownloadSpaceBoundary.physical(emptyList(), listOf(restricted), alias)!!
		assertTrue(normal.allowsFile(local, allowUnmanaged = true))
		assertFalse(normal.allowsFile(link, allowUnmanaged = true))
		assertFalse(normal.allowsFile(File(alias, "private/book"), allowUnmanaged = true))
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
