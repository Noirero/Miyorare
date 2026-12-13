package org.koitharu.kotatsu.reader.ui

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class PageExportTest {
	@get:Rule val folder = TemporaryFolder()

	@Test fun secondFailureReportsOnlyCompletedCopiesAndStopsTheBatch() {
		for (failAfterCreate in listOf(false, true)) {
			val dir = folder.newFolder()
			val error = IOException()
			val attempted = mutableListOf<Int>()
			var completed = emptyList<String>()
			val thrown = runCatching {
				savePageBatch(listOf(1, 2, 3), { saved: List<String>, cause -> completed = saved; cause }) {
					attempted.add(it)
					if (it == 2 && !failAfterCreate) throw error
					val file = dir.resolve("$it.png")
					file.createNewFile()
					if (it == 2) throw error
					file.writeText("saved")
					file.name
				}
			}.exceptionOrNull()
			assertSame(error, thrown)
			assertEquals(listOf(1, 2), attempted)
			assertEquals(listOf("1.png"), completed)
			assertEquals("saved", dir.resolve("1.png").readText())
		}
	}

	@Test fun successAndCancellationDoNotTriggerFailureFeedback() {
		val tasks = listOf(1, 2)
		assertEquals(tasks, savePageBatch(tasks, { _, _ -> error("unexpected failure") }) { it })
		val cancelled = CancellationException()
		assertSame(cancelled, runCatching {
			savePageBatch(tasks, { _, _ -> error("cancelled") }) { throw cancelled }
		}.exceptionOrNull())
	}

	@Test fun pickerKeepsEarlierResultsAndCleansUpOnlyItsFailedCopy() {
		fun pick(text: String) = savePickerPage(folder.root, "same-title-1", "png") {
			it.writeText(text)
			if (text == "partial") throw IOException()
		}
		val first = pick("A")
		val second = pick("B")
		assertThrows(IOException::class.java) { pick("partial") }
		assertEquals("A", first.readText())
		assertEquals("B", second.readText())
		assertEquals(setOf(first, second), folder.root.listFiles()!!.toSet())
	}
}
