package org.koitharu.kotatsu.core.logs

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.core.diagnostics.DiagnosticJournal
import org.koitharu.kotatsu.core.diagnostics.PublicScreen
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import javax.xml.parsers.DocumentBuilderFactory

class DiagnosticRecordingTest {
	@get:Rule val folder = TemporaryFolder()

	@Test fun onlyOptInCanResumeAndRestartCannotExtendADay() {
		val directory = folder.newFolder()
		val period = RecordingWindow(1_000_000, 2_000)
		val store = VerboseLogStore(directory)
		assertNull(store.window())
		store.prepare(false, period)
		assertNull(store.window())
		store.checkpoint("session 1")
		val restart = VerboseLogStore(directory)
		assertEquals(period, restart.window())
		restart.prepare(true, period)
		restart.checkpoint("session 2")
		val recovered = requireNotNull(restart.window())
		val day = RecordingWindow.DAY
		assertEquals(1L, recovered.remaining(period.start + day - 1, period.elapsed + day - 1))
		assertEquals(0L, recovered.remaining(period.start + day, period.elapsed + 1))
		assertEquals(0L, recovered.remaining(period.start + 1, period.elapsed + day))
		assertEquals(0L, recovered.remaining(period.start - 1, period.elapsed))
		assertEquals(0L, recovered.remaining(period.start + 1, 0))
		assertFalse(recovered.reachedLimit(period.start + 1, 0))
		assertFalse(recovered.reachedLimit(period.start - 1, period.elapsed))
		assertTrue(recovered.reachedLimit(period.start + day, 0))
		assertTrue(recovered.reachedLimit(period.start + 1, period.elapsed + day))
		restart.revokeResumePermission()
		assertNull(restart.window())
		assertTrue(restart.hasStoppedCheckpoint)
		restart.sealExpiredCheckpoint()
		assertTrue(restart.stoppedAtLimit())
		assertTrue(restart.savedIsPartial())
		assertTrue(export(restart).contains("session 2"))
		assertFalse(restart.canResume)
		assertNull(RecordingWindow.parse("allowed\n"))
		assertNull(RecordingWindow.parse("-10 20"))
	}

	@Test fun realMetadataAndSanitizedNotesDoNotMutateTheSavedFile() {
		val directory = folder.newFolder()
		val store = VerboseLogStore(directory)
		assertNull(store.info())
		assertFalse(store.export { error("No destination may be opened") })
		store.finish("finished_ms=1000\nstop_reason=limit\nHello · world", false)
		assertTrue(store.stoppedAtLimit())
		val info = requireNotNull(store.info())
		assertEquals(4, info.lines)
		assertEquals(File(directory, "last.txt").length(), info.bytes)
		assertEquals("miyorare-diagnostik-1970-01-01-000001.txt", info.filename(ZoneOffset.UTC))
		assertTrue(export(store, "Grid froze").startsWith("capture_status=complete\nuser_note=Grid froze\n"))
		assertTrue(export(store, "kata sandi saya hunter2").contains("user_note=[redacted]"))
		assertFalse(export(store, "https://user.secret").contains("user.secret"))
		assertFalse(export(store).contains("user_note="))
		assertEquals(info, store.info())
		store.deleteSaved()
		assertNull(store.info())
	}

	@Test fun sanitizeLegacyExportsWithoutChangingTheOriginalOrDroppingSafeLines() {
		val directory = folder.newFolder()
		val text = "capture_status=partial\nframes=8\naccess_token=hidden\npassword: hidden\n" +
			"https://hidden.io/path\n192.168.0.9 hidden\nuser@hidden.net\n/data/user/hidden\n"
		val file = File(directory, "last.txt").apply { writeText(text) }
		val store = VerboseLogStore(directory)
		val result = export(store)
		assertTrue(result.startsWith("capture_status=partial\nframes=8\n"))
		assertFalse(result.contains("hidden"))
		assertEquals(6, result.lines().count { it == "[redacted]" })
		assertEquals(text, file.readText())
		store.deleteSaved()
		assertFalse(file.exists())
	}

	@Test fun previousProcessIsPartialWithCombinedCountsAndLastFinishTime() {
		val directory = folder.newFolder()
		val store = VerboseLogStore(directory)
		val journal = DiagnosticJournal { 10L }
		journal.mark()
		journal.failure(PublicScreen.Settings, IllegalArgumentException("personal data"))
		store.prepare(false, RecordingWindow(1, 0))
		store.checkpoint("finished_ms=100\n" + journal.snapshot())
		store.prepare(true)
		store.checkpoint("finished_ms=200\nsegment_errors=1 network_failures=1 markers=2\n")
		store.prepare(true)
		store.revokeResumePermission()
		store.finish("finished_ms=300\nsegment_errors=2 network_failures=1 markers=0\n", false)
		val text = export(store)
		assertTrue(text.startsWith("capture_status=partial\nerrors=4 network_failures=2 markers=3\n"))
		assertTrue(text.contains("Previous process checkpoint (partial)"))
		assertTrue(text.contains("1970-01-01T00:00:00.010Z MARK #1"))
		assertFalse(text.contains("personal data"))
		assertEquals(300L, store.info()?.finished)
	}

	@Test fun englishAndIndonesianExposeTheSameControlsAndWarnings() {
		fun labels(values: String): Map<String, String> {
			val file = File("src/main/res/$values/about_redesign.xml")
			val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
			return (0 until nodes.length).associate {
				val node = nodes.item(it)
				node.attributes.getNamedItem("name").nodeValue to node.textContent
			}.filterKeys { it.startsWith("diagnostics_") || it.startsWith("about_verbose_logging") }
		}
		val en = labels("values")
		val id = labels("values-in")
		assertEquals(en.keys, id.keys)
		assertEquals("Diagnostics", en["diagnostics_title"])
		assertEquals("Diagnostik", id["diagnostics_title"])
		assertEquals("Pencatatan diagnostik", id["about_verbose_logging_title"])
		for (strings in listOf(en, id)) {
			assertTrue(strings.values.none { it.isBlank() || it.contains("verbose", true) })
			for (field in listOf("share", "mark", "hidden", "note", "empty", "info", "warning")) {
				assertTrue(strings.getValue("diagnostics_$field").isNotBlank())
			}
			assertTrue(strings.getValue("diagnostics_warning").contains("token", true))
			assertTrue(strings.getValue("diagnostics_auto_stop").contains("24"))
		}
	}

	private fun export(store: VerboseLogStore, note: String = ""): String {
		val output = ByteArrayOutputStream()
		assertTrue(store.export(note = note) { output })
		return output.toString("UTF-8")
	}
}
