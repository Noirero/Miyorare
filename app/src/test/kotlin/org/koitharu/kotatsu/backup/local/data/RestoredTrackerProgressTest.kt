package org.koitharu.kotatsu.backup.local.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.core.db.entity.ChapterEntity
import org.koitharu.kotatsu.details.data.ChapterPersonalKey
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.countReadChapters
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class RestoredTrackerProgressTest {
	private val chapters = (1..5).map {
		ChapterEntity(it.toLong(), 7, "Chapter $it", it.toFloat(), 0, "/$it", null, 0, null, "TEST", it - 1)
	}
	private val cursor = HistoryEntity(7, 1, 2, 3, 9, 0f, 0.6f, 0, 5, space = 0)

	private fun rate(service: Int, status: String?, chapter: Int) =
		ScrobblingEntity(service, 12, 7, 32, status, chapter, null, 0f)

	@Test
	fun bothProvidersRepairEarlierChaptersEvenWhenResumeAlreadyMatches() {
		assertEquals(1, countReadChapters(chapters, emptySet(), emptyMap(), cursor.chapterId))
		for (link in listOf(rate(2, "CURRENT", 3), rate(5, "reading", 3))) {
			val read = trackedChapters(chapters, "TEST", cursor, link.readThrough())
			assertEquals(listOf(1L, 2L, 3L), read.map { it.chapterId })
			val keys = read.mapTo(mutableSetOf()) { ChapterPersonalKey(it.source, it.url) }
			assertEquals(2, chapters.size - countReadChapters(chapters, keys, emptyMap(), cursor.chapterId))
			assertEquals(3, chapters.size - countReadChapters(chapters, keys, mapOf(2L to false), cursor.chapterId))
		}
	}

	@Test
	fun localPageAndLaterChapterWinRegardlessOfTimestamp() {
		assertTrue(keepLocalCursor(cursor, cursor.copy(updatedAt = 999, page = 1), chapters))
		assertTrue(keepLocalCursor(cursor, cursor.copy(chapterId = 1, updatedAt = 999), chapters))
		assertFalse(keepLocalCursor(cursor, cursor.copy(chapterId = 4), chapters))
		assertTrue(keepLocalCursor(cursor, cursor.copy(chapterId = 99), chapters))
		assertEquals(listOf(1L, 2L), trackedChapters(chapters, "TEST", cursor, 2).map { it.chapterId })
	}

	@Test
	fun privateDeletedAndUnknownCursorsCannotSupplyABranch() {
		for (history in listOf(cursor.copy(space = FavouriteSpace.PRIVATE.dbValue), cursor.copy(deletedAt = 1),
			cursor.copy(chapterId = 99))) {
			assertTrue(trackedChapters(chapters, "TEST", history, 5).isEmpty())
			assertTrue(keepLocalCursor(history, cursor, chapters))
		}
	}

	@Test
	fun skipUnnumberedAndFractionalExtrasAndRejectAmbiguousMappings() {
		val extras = chapters.map { if (it.chapterId == 2L) it.copy(number = 1.5f) else it }
		assertEquals(listOf(1L, 3L), trackedChapters(extras, "TEST", cursor, 3).map { it.chapterId })
		assertTrue(trackedChapters(chapters.map { it.copy(number = 0f) }, "TEST", cursor, 3).isEmpty())
		assertTrue(trackedChapters(chapters.reversed(), "TEST", cursor, 3).isEmpty())
		assertTrue(trackedChapters(chapters, "OTHER", cursor, 3).isEmpty())
		val other = chapters[0].copy(chapterId = 6, url = "/other", branch = "other")
		assertTrue(trackedChapters(chapters + other, "TEST", null, 3).isEmpty())
		assertEquals(chapters.take(3), trackedChapters(chapters + other, "TEST", cursor, 3))
	}

	@Test
	fun absentUnknownOrPlannedProgressIsNotEvidenceOfReading() {
		assertFalse(RestoredLink(2, 1, 0).supported)
		assertFalse(RestoredLink(99, 1, 2).supported)
		for (rate in listOf(rate(2, "PLANNING", 4), rate(5, "plan_to_read", 4), rate(2, null, 4),
			rate(99, "CURRENT", 4), rate(5, "reading", -1))) {
			assertTrue(trackedChapters(chapters, "TEST", cursor, rate.readThrough()).isEmpty())
		}
	}

	@Test
	fun androidBackupAndTransferExcludeTrackerSessionsAndPendingLinks() {
		val xml = listOf(File("src/main/res/xml"), File("app/src/main/res/xml")).first { it.isDirectory }
		val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
		val modern = parser.parse(File(xml, "diagnostic_backup_rules.xml"))
		val legacy = parser.parse(File(xml, "diagnostic_legacy_backup_rules.xml"))
		for (policy in listOf(legacy.documentElement, modern.getElementsByTagName("cloud-backup").item(0),
			modern.getElementsByTagName("device-transfer").item(0))) {
			val rules = (policy as Element).getElementsByTagName("exclude")
			val paths = (0 until rules.length).map { rules.item(it) as Element }
				.filter { it.getAttribute("domain") == "sharedpref" }.map { it.getAttribute("path") }
			for (name in listOf("ANILIST", "MANGABAKA", "restored_tracker_links")) {
				assertTrue("$name missing in ${policy.nodeName}", "$name.xml" in paths && "$name.xml.bak" in paths)
			}
		}
	}
}
