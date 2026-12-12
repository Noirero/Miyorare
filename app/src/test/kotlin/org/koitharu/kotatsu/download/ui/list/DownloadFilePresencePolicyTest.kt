package org.koitharu.kotatsu.download.ui.list

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadFilePresencePolicyTest {

	@get:Rule
	val temp = TemporaryFolder()

	@Test
	fun `recorded path missing on readable storage is missing without task or destination`() {
		val root = temp.newFolder("root")
		val source = File(root, "downloads/Source (EN)").apply { mkdirs() }
		val recorded = File(source, "Title")

		assertEquals(
			DownloadFilePresence.MISSING_OR_MOVED,
			DownloadFilePresencePolicy.evaluate(listOf(recorded), emptyList()),
		)
	}

	@Test
	fun `legacy recorded path missing under a readable root is missing`() {
		val root = temp.newFolder("root")
		File(root, "Source").mkdirs()
		val recorded = File(root, "Source/Title")

		assertEquals(
			DownloadFilePresence.MISSING_OR_MOVED,
			DownloadFilePresencePolicy.evaluate(listOf(recorded), listOf(root)),
		)
		assertEquals(
			DownloadFilePresence.MISSING_OR_MOVED,
			DownloadFilePresencePolicy.evaluate(listOf(recorded), emptyList()),
		)
	}

	@Test
	fun `unmounted or unreadable storage is never reported as missing`() {
		val missingRoot = File(temp.root, "disconnected")
		val recorded = File(missingRoot, "downloads/Source (EN)/Title")
		assertEquals(
			DownloadFilePresence.UNKNOWN,
			DownloadFilePresencePolicy.evaluate(listOf(recorded), listOf(missingRoot)),
		)

		// An empty directory can be an unmounted mountpoint; it proves nothing.
		val emptyMountpoint = temp.newFolder("mountpoint")
		val recordedOnMountpoint = File(emptyMountpoint, "downloads/Source (EN)/Title")
		assertEquals(
			DownloadFilePresence.UNKNOWN,
			DownloadFilePresencePolicy.evaluate(listOf(recordedOnMountpoint), listOf(emptyMountpoint)),
		)
	}

	@Test
	fun `existing recorded path is present and no recorded path is unknown`() {
		val existing = temp.newFolder("Title")
		assertEquals(
			DownloadFilePresence.PRESENT,
			DownloadFilePresencePolicy.evaluate(listOf(existing), emptyList()),
		)
		assertEquals(
			DownloadFilePresence.UNKNOWN,
			DownloadFilePresencePolicy.evaluate(emptyList(), emptyList()),
		)
	}
}
