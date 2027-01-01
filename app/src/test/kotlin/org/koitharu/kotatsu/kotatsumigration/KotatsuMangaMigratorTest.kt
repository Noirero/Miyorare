package org.koitharu.kotatsu.kotatsumigration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.kotatsumigration.domain.KotatsuMigrationManager
import org.koitharu.kotatsu.kotatsumigration.domain.MigrationState
import org.koitharu.kotatsu.kotatsumigration.domain.MigrationSummary
import org.koitharu.kotatsu.kotatsumigration.domain.forMihonSource
import org.koitharu.kotatsu.mihon.model.mihonChapterId
import org.koitharu.kotatsu.parsers.model.MangaChapter

class KotatsuMangaMigratorTest {

	@Test
	fun `cancellation clears running and stale events before a fresh retry`() = runTest {
		val manager = KotatsuMigrationManager()
		val summary = MigrationSummary(1, 1, 0, emptySet())
		manager.runMigration { summary }
		assertNotNull(manager.onCompleted.value)
		val job = launch(start = CoroutineStart.UNDISPATCHED) {
			manager.runMigration {
				manager.onStart(3)
				manager.onProgress(1, 3, 1)
				awaitCancellation()
			}
		}
		assertTrue(manager.isRunning)
		assertEquals(MigrationState.Running(1, 3, 1), manager.state.value)
		assertNull(manager.onCompleted.value)
		job.cancelAndJoin()
		assertTrue(job.isCancelled)
		assertFalse(manager.isRunning)
		assertEquals(MigrationState.Cancelled, manager.state.value)
		assertNull(manager.onStarted.value)
		assertNull(manager.onCompleted.value)
		manager.runMigration { summary }
		assertEquals(MigrationState.Finished(summary), manager.state.value)
		assertNotNull(manager.onCompleted.value)
	}

	@Test
	fun `late cancellation cannot publish a successful summary`() = runTest {
		val manager = KotatsuMigrationManager()
		var notified = false
		launch {
			manager.runMigration {
				cancel()
				MigrationSummary(1, 1, 0, emptySet())
			}
			notified = true
		}.join()
		assertFalse(notified)
		assertEquals(MigrationState.Cancelled, manager.state.value)
		assertNull(manager.onCompleted.value)
	}

	@Test
	fun `scan cancellation failure and empty retry leave no running or completion event`() = runTest {
		val manager = KotatsuMigrationManager()
		val scan = launch(start = CoroutineStart.UNDISPATCHED) { manager.runMigration { awaitCancellation() } }
		assertTrue(manager.isRunning)
		scan.cancelAndJoin()
		assertEquals(MigrationState.Cancelled, manager.state.value)
		val failure = runCatching { manager.runMigration { error("scan failed") } }.exceptionOrNull()
		assertTrue(failure is IllegalStateException)
		assertEquals(MigrationState.Idle, manager.state.value)
		val empty = MigrationSummary(0, 0, 0, emptySet())
		manager.runMigration { empty }
		assertEquals(MigrationState.Finished(empty), manager.state.value)
		assertNull(manager.onCompleted.value)
	}

	@Test
	fun `migrated chapter uses the live Mihon identity`() {
		val legacySource = MissingMangaSource("MANGADEX")
		val mihonSource = MissingMangaSource("MIHON_2499283573021220255")
		val chapter = MangaChapter(
			id = 123L,
			title = "Chapter 100",
			number = 100f,
			volume = 0,
			url = "/chapter/100",
			scanlator = null,
			uploadDate = 0L,
			branch = null,
			source = legacySource,
		)

		val migrated = chapter.forMihonSource(mihonSource)

		assertNotEquals(chapter.id, migrated.id)
		assertEquals(mihonChapterId(mihonSource.name, chapter.url), migrated.id)
		assertEquals(mihonSource, migrated.source)
	}
}
