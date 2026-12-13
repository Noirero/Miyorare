package org.koitharu.kotatsu.local.data.importer

import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ArchiveImportTest {
	@get:Rule val folder = TemporaryFolder()

	@Test fun interruptedInvalidCancelledAndFailedMoveKeepThePreviousBook() {
		val book = folder.newFile("book.cbz")
		writeArchive(book, "old")
		val original = book.readBytes()
		fun checkOldBook() {
			assertArrayEquals(original, book.readBytes())
			assertEquals("old", readArchive(book))
			assertEquals(listOf(book), folder.root.listFiles()!!.toList())
		}
		for (failure in listOf("copy", "parse", "move")) {
			assertThrows(IOException::class.java) {
				runBlocking {
					importArchive(folder.root, book.name) { staging, _ ->
						staging.writeText("partial")
						when (failure) {
							"copy" -> throw IOException("stream interrupted")
							"parse" -> readArchive(staging)
							else -> { writeArchive(staging, "new"); check(staging.delete()) }
						}
					}
				}
			}
			checkOldBook()
		}
		assertThrows(CancellationException::class.java) {
			runBlocking {
				importArchive(folder.root, book.name) { staging, _ ->
					writeArchive(staging, "new")
					cancel()
				}
			}
		}
		checkOldBook()
	}

	@Test fun publishOnlyAfterValidationAndKeepTheDestinationIdentity() = runBlocking {
		val book = folder.newFile("Book.ZIP")
		writeArchive(book, "old")
		val result = importArchive(folder.root, book.name) { staging, destination ->
			writeArchive(staging, "new")
			assertEquals("new", readArchive(staging))
			assertEquals("old", readArchive(destination))
			destination
		}
		assertEquals(book, result)
		assertEquals("new", readArchive(book))
		assertEquals(listOf(book), folder.root.listFiles()!!.toList())
	}

	@Test fun refuseNestedNamesAndOccupiedDirectoriesBeforeReading() {
		val dir = folder.newFolder("book.cbz")
		dir.resolve("page").writeText("keep")
		for (name in listOf("../escape.zip", "path/book.cbz", dir.name)) {
			assertThrows(IOException::class.java) {
				runBlocking { importArchive(folder.root, name) { _, _ -> error("must not copy") } }
			}
		}
		assertEquals("keep", dir.resolve("page").readText())
	}

	private fun writeArchive(file: File, text: String) = ZipOutputStream(file.outputStream()).use {
		it.putNextEntry(ZipEntry("page.png"))
		it.write(text.toByteArray())
	}

	private fun readArchive(file: File) = ZipFile(file).use {
		it.getInputStream(it.getEntry("page.png")).bufferedReader().use { reader -> reader.readText() }
	}
}
