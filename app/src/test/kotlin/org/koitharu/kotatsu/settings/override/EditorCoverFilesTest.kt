package org.koitharu.kotatsu.settings.override

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class EditorCoverFilesTest {
	@get:Rule val folder = TemporaryFolder()

	@Test fun resettingOrReplacingOneTitleKeepsOtherCopiesAndOriginal() {
		val dir = folder.newFolder()
		val original = folder.newFile().apply { writeText("first") }
		fun save(id: Long) = copyEditorCover(dir, id, "png") { it.writeBytes(original.readBytes()) }
		val a = save(1)
		val b = save(2)
		original.writeText("second")
		val replacement = save(1)
		assertEquals("first", a.readText())
		assertTrue(a.isEditorCover(dir, 1))
		assertFalse(b.isEditorCover(dir, 1))
		assertTrue(a.delete())
		assertEquals("first", b.readText())
		assertEquals("second", replacement.readText())
		assertTrue(replacement.delete())
		assertEquals("first", b.readText())
		assertEquals("second", original.readText())
	}

	@Test fun failedCopyLeavesNoPartialFileAndOnlyEditorFilesQualifyForCleanup() {
		val dir = folder.newFolder()
		assertThrows(IOException::class.java) {
			copyEditorCover(dir, 1, null) { it.writeText("partial"); throw IOException() }
		}
		assertTrue(dir.listFiles()!!.isEmpty())
		for (name in listOf("b80bb7740288fda1f201890375a60c8f.png", "sync_1_123.png", "edit_10_123.png")) {
			assertFalse(dir.resolve(name).apply { createNewFile() }.isEditorCover(dir, 1))
		}
		assertFalse(folder.newFile("edit_1_123.png").isEditorCover(dir, 1))
	}
}
