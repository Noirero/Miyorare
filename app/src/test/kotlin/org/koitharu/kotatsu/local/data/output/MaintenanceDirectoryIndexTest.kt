package org.koitharu.kotatsu.local.data.output

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MaintenanceDirectoryIndexTest {
	@get:Rule val temp = TemporaryFolder()

	@Test fun strictSuffixRecoveryListsEachParentOnceAndKeepsEveryCopy() {
		val children = listOf("Book_1.cbz", "Book_127", "Book_0", "Book_128.cbz", "Book_01", "Book_1.CBZ",
			"Book_+1", "Book_3.zip", "Book_2_1.cbz", "Other_2").map { File(temp.root, it) }
		var listings = 0
		val parent = object : File(temp.root.path) {
			override fun listFiles(): Array<File> {
				listings++
				return children.toTypedArray()
			}
		}
		val index = MaintenanceDirectoryIndex()
		assertEquals(children.take(2), index.numberedCopies(parent, setOf("Book"), 128))
		assertEquals(children.drop(8), index.numberedCopies(parent, setOf("Book_2", "Other"), 128))
		assertEquals(emptyList<File>(), index.numberedCopies(parent, setOf("Missing"), 128))
		assertEquals(1, listings)
	}

	@Test fun shallowMatchesExcludeHiddenAndForeignFoldersAndRetainLegacyNames() {
		val visible = temp.newFolder("Series_1")
		val foreign = temp.newFolder("Series_2")
		temp.newFolder(".Series")
		val index = MaintenanceDirectoryIndex(temp.root) { it != foreign }
		assertEquals(listOf(visible), index.find(temp.root, setOf("series")) { it.lowercase() })
		assertEquals(emptyList<File>(), index.find(temp.root, setOf(".Series")))
	}

	@Test fun largeDirectoryIsClassifiedOncePerScan() {
		var visits = 0
		val children = Array<File>(11_086) { i ->
			object : File(temp.root, "Book $i") {
				override fun isDirectory(): Boolean {
					visits++
					return true
				}
			}
		}
		val parent = object : File(temp.root.path) {
			override fun listFiles() = children
		}
		val index = MaintenanceDirectoryIndex()
		for (child in children) assertEquals(listOf(child), index.find(parent, setOf(child.name)))
		assertEquals(children.size, visits)
	}

	@Test fun keepsLiteralAndNumberedCopiesWithinTheirParent() {
		val first = temp.newFolder("first")
		val second = temp.newFolder("second")
		val folder = File(first, "Series_2").apply { mkdir() }
		val copies = listOf("Series.zip", "Series_1.CBZ", "Series_03.pdf", "Series_4.epub")
			.map { File(first, it).apply { createNewFile() } }
		for (name in listOf("Series_0.zip", "Series_-1.pdf", "Series.txt", "Series_2147483648.cbz", "Series_2_1.zip")) {
			File(first, name).createNewFile()
		}
		val index = MaintenanceDirectoryIndex()
		assertEquals((copies + folder).toSet(), index.find(first, setOf("Series")).toSet())
		assertEquals(setOf(folder, File(first, "Series_2_1.zip")), index.find(first, setOf("Series_2")).toSet())
		assertEquals(emptyList<File>(), index.find(second, setOf("Series")))
	}
}
