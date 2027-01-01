package org.koitharu.kotatsu.download.domain.maintenance

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadMaintenanceAbsenceTest {
	@get:Rule val temp = TemporaryFolder()

	@Test fun missingContainerInsideReadableRootIsStale() {
		val root = temp.newFolder("downloads")
		assertTrue(DownloadMaintenanceAbsence.isConfirmedMissing(
			File(root, "deleted").path, emptySet(), listOf(root),
		))
	}

	@Test fun existingCopyIsNeverRemoved() {
		val root = temp.newFolder("downloads")
		val copy = File(root, "chapter.cbz").apply { writeText("chapter") }
		assertFalse(DownloadMaintenanceAbsence.isConfirmedMissing(copy.path, emptySet(), listOf(root)))
	}

	@Test fun scannedCopyIsNotRemovedEvenIfMovedAfterScan() {
		val root = temp.newFolder("downloads")
		val path = File(root, "moved").canonicalPath
		assertFalse(DownloadMaintenanceAbsence.isConfirmedMissing(path, setOf(path), listOf(root)))
	}

	@Test fun verifiedEmptyContainerIsStale() {
		val root = temp.newFolder("downloads")
		val empty = File(root, "manga").apply { mkdir() }
		assertTrue(DownloadMaintenanceAbsence.isConfirmedMissing(
			empty.path, setOf(empty.canonicalPath), listOf(root), setOf(empty.canonicalPath),
		))
	}

	@Test fun unverifiedContainerIsNotRemoved() {
		val root = temp.newFolder("downloads")
		val unreadable = File(root, "unverified").apply { mkdir() }
		assertFalse(DownloadMaintenanceAbsence.isConfirmedMissing(
			unreadable.path, setOf(unreadable.canonicalPath), listOf(root),
		))
	}

	@Test fun chapterOrStagingPublishedAfterEmptyScanKeepsTheReference() {
		val root = temp.newFolder("downloads")
		val folder = File(root, "Book").apply { mkdir() }
		val snapshot = setOf(folder.canonicalPath)
		for (name in listOf("1.epub.tmp", "1.cbz.tmp", "1.cbz", "1.epub")) {
			val child = File(folder, name).apply { writeText("published") }
			assertFalse(DownloadMaintenanceAbsence.isConfirmedMissing(folder.path, snapshot, listOf(root), snapshot))
			child.delete()
		}
	}

	@Test fun recoverableArchiveIsNotMissing() {
		val root = temp.newFolder("downloads")
		val archive = File(root, "Book.cbz")
		File(root, "Book.cbz.bak.tmp").writeText("recoverable")
		assertFalse(DownloadMaintenanceAbsence.isConfirmedMissing(archive.path, emptySet(), listOf(root)))
	}

	@Test fun duplicateNeedsOneCopyInEachDistinctDownloadTree() {
		val a = temp.newFolder("a")
		val b = temp.newFolder("b")
		val first = File(a, "Book").canonicalPath
		val second = File(b, "Book").canonicalPath
		val copies = listOf(first, second)
		assertTrue(DownloadMaintenancePresence.separateCopies(first, a, b, copies))
		assertTrue(DownloadMaintenancePresence.separateCopies(second, b, a, copies))
		assertFalse(DownloadMaintenancePresence.separateCopies(first, a, a, copies))
		assertFalse(DownloadMaintenancePresence.separateCopies(first, a, b, copies + "${first}_1"))
		assertFalse(DownloadMaintenancePresence.separateCopies(first, a, b, listOf(first, "${first}_1")))
		assertFalse(DownloadMaintenancePresence.separateCopies(first, a, File(a, "nested"), copies))
	}

	@Test fun inaccessibleDestinationIsNotTreatedAsEmpty() {
		val unavailable = File(temp.root, "unmounted")
		assertFalse(DownloadMaintenanceAbsence.isConfirmedMissing(
			File(unavailable, "manga").path, emptySet(), listOf(unavailable),
		))
	}

	@Test fun unrelatedPathIsNotReconciled() {
		val root = temp.newFolder("downloads")
		val other = temp.newFolder("external")
		assertFalse(DownloadMaintenanceAbsence.isConfirmedMissing(
			File(other, "missing").path, emptySet(), listOf(root),
		))
	}
}
