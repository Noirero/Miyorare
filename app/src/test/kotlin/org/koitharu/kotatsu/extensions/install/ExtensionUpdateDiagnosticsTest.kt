package org.koitharu.kotatsu.extensions.install

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionUpdateDiagnosticsTest {

	@Test
	fun `only debug build type enables diagnostics even when preview is debuggable`() {
		assertTrue(isBulkDiagnosticEnabled(true, "debug"))
		assertFalse(isBulkDiagnosticEnabled(true, "preview"))
		assertFalse(isBulkDiagnosticEnabled(false, "release"))
		assertFalse(isBulkDiagnosticEnabled(true, "release"))
		assertFalse(isBulkDiagnosticEnabled(false, "debug"))
	}

	@Test
	fun `queued downloads and active IO have separate peaks and drain independently`() {
		val metrics = DiagnosticDownloads()
		repeat(3) { metrics.scheduled() }
		repeat(2) { metrics.started() }
		metrics.finished()
		metrics.completed()
		assertEquals(DiagnosticDownloads.Snapshot(3, 1, 2, 3, 1, 2), metrics.snapshot())
		// A job cancelled before reaching IO still completes, without an IO decrement.
		metrics.completed()
		metrics.finished()
		metrics.completed()
		assertEquals(DiagnosticDownloads.Snapshot(3, 3, 0, 3, 0, 2), metrics.snapshot())
	}

	@Test
	fun `timing distinguishes incomplete spans and main thread starts`() {
		val timing = DiagnosticTiming()
		timing.start(true)
		timing.start(false)
		timing.finish(7_000_000)
		assertEquals(DiagnosticTiming.Snapshot(2, 1, 1, 7_000_000, 7_000_000), timing.snapshot())
		timing.finish(2_000_000)
		assertEquals(DiagnosticTiming.Snapshot(2, 2, 1, 9_000_000, 7_000_000), timing.snapshot())
	}
}
