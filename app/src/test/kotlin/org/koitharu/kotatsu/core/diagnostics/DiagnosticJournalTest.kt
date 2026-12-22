package org.koitharu.kotatsu.core.diagnostics

import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class DiagnosticJournalTest {
	@Test fun privateAndUnknownWindowsCannotProduceVisits() {
		for (name in listOf("MainActivity", "FavouritesContainerFragment", "MangaListActivity", "SettingsActivity")) {
			assertNull(PublicScreen.destination(name, normal = false))
		}
		for (name in listOf("PrivateFavouritesActivity", "FavouritesActivity", "ReaderActivity", "Secret title")) {
			assertNull(PublicScreen.destination(name, normal = true))
		}
		assertEquals(PublicScreen.Favourites, PublicScreen.destination("FavouritesContainerFragment", true))
		assertNull(PerformanceDiagnostics.journal)
		assertNull(ExtensionObservation.update("Demo", "3.2", "en"))
	}

	@Test fun publicQueueRequiresEveryPrivacyCondition() {
		assertTrue(DiagnosticPrivacy.publicDownload(normal = true, optedIn = true, privateMember = false))
		assertFalse(DiagnosticPrivacy.publicDownload(normal = false, optedIn = true, privateMember = true))
		assertFalse(DiagnosticPrivacy.publicDownload(normal = true, optedIn = true, privateMember = true))
		assertFalse(DiagnosticPrivacy.publicDownload(normal = true, optedIn = false, privateMember = false))
		assertFalse(DiagnosticPrivacy.publicDownload(normal = false, optedIn = true, privateMember = false))
	}

	@Test fun oneRecordPerScreenMergesVisitsAndUsesTheWorstFrameContext() {
		val journal = DiagnosticJournal { 1L }
		val page = PublicScreen.Favourites
		journal.visit(page)
		journal.frame(page, 16_000_000, 16_000_000, ActivityKind.opening)
		journal.visit(PublicScreen.Settings)
		journal.visit(page)
		journal.frame(page, 180_000_000, 16_000_000, ActivityKind.scrolling)
		journal.frame(page, 30_000_000, 16_000_000, ActivityKind.animation)
		journal.input(page, 99)
		journal.input(page, 100)
		journal.stall(page, 320)
		journal.stall(page, 100)
		val lines = journal.snapshot().lines().filter { "activity_at_worst" in it }
		assertEquals(2, lines.size)
		assertEquals("screen=Favourites activity_at_worst=scrolling frames=3 janky=2 worst_frame_ms=180 " +
			"late_touch_dispatch_100ms=1 longest_stall_ms=320", lines.single { "Favourites" in it })
	}

	@Test fun messagesUrlsFilenamesAndUnknownPreferencesAreNeverCopied() {
		val journal = DiagnosticJournal { 12L }
		val error = IllegalArgumentException("hidden title, token=secret").apply {
			stackTrace = arrayOf(
				StackTraceElement("org.koitharu.kotatsu.Test", "run", "/home/hidden", 71),
				StackTraceElement("com.hidden.Title", "hidden", "hidden", 1),
			)
		}
		journal.failure(PublicScreen.Diagnostics, error)
		journal.changed("amoled_theme")
		journal.changed("private_genre_hidden")
		val text = journal.snapshot()
		assertTrue(text.contains("IllegalArgumentException at org.koitharu.kotatsu.Test.run:71"))
		assertTrue(text.contains("setting=amoled_theme"))
		assertFalse(text.contains("hidden"))
		assertFalse(text.contains("secret"))
		assertEquals("source=[unknown] version=unknown language=unknown",
			DiagnosticPrivacy.extension("https://secret", "name@example.org", "token=value"))
	}

	@Test fun sensitiveNotesAreRejectedAsAWhole() {
		for (input in listOf(
			"token xyz", "kata sandi xxx", "Password hello", "http://example.org?a=x", "Authorization Bearer xxx",
			"header\nmarkers=333", "127.0.0.1", "fd12::3", "alice@example.net", "file:///sdcard/title",
			"private favourites", "a".repeat(48), "Cookie value", "https%3A%2F%2Fexample.org",
		)) assertEquals(input, "[redacted]", DiagnosticPrivacy.note(input))
		assertEquals("", DiagnosticPrivacy.note("  "))
		assertEquals("Gulir macet", DiagnosticPrivacy.note(" Gulir macet "))
	}

	@Test fun sourceVersionsFailuresAndMarkersAgreeWithSummary() {
		val journal = DiagnosticJournal { 123L }
		val source = DiagnosticPrivacy.extension("Test Source", "1.2.3", "id")
		journal.mark()
		for (code in listOf(403, 404, 429)) {
			journal.extension(PublicScreen.Extensions, ExtensionStep.update, source, httpStatus = code)
		}
		for (error in listOf(SocketTimeoutException(), UnknownHostException("secret.io"), SSLException("secret"))) {
			journal.extension(PublicScreen.Catalogue, ExtensionStep.list, source, error)
		}
		journal.extension(PublicScreen.Extensions, ExtensionStep.load_failed, source)
		val text = journal.snapshot()
		assertTrue(text.contains("segment_errors=7 network_failures=6 markers=1"))
		assertTrue(text.contains("1970-01-01T00:00:00.123Z MARK #1"))
		assertTrue(text.contains("source=[Test Source] version=1.2.3 language=id"))
		for (kind in listOf("dns", "tls", "timeout", "http")) assertTrue("network=$kind" in text)
		for (code in listOf(403, 404, 429)) assertTrue("http=$code" in text)
		assertFalse(text.contains("secret"))
	}

	@Test fun aBurstDoesNotLoseMarkersOrCreateAnUnboundedTimeline() {
		val journal = DiagnosticJournal { 44L }
		journal.mark()
		repeat(500) { journal.visit(PublicScreen.Catalogue) }
		val text = journal.snapshot()
		assertTrue("MARK #1" in text)
		assertTrue("omitted_events=372" in text)
		assertEquals(128, text.lines().count { "action=open" in it })
	}
}
