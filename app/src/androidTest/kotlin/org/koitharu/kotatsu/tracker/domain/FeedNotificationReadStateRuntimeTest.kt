package org.koitharu.kotatsu.tracker.domain

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity

@RunWith(AndroidJUnit4::class)
class FeedNotificationReadStateRuntimeTest {

	private val db = Room.inMemoryDatabaseBuilder(
		InstrumentationRegistry.getInstrumentation().targetContext, MangaDatabase::class.java,
	).build()

	@Before fun seed() { runBlocking {
		db.getMangaDao().upsert(MangaEntity(
			10L, "Feed fixture", null, "https://example.invalid/manga/10",
			"https://example.invalid/manga/10", 0f, false, null, "", null,
			null, null, null, "LOCAL", null,
		))
		db.getTracksDao().upsert(track(4))
		db.getTrackLogsDao().insert(log(101L, unread = true))
		db.getTrackLogsDao().insert(log(102L, unread = true))
	}

	}

	@After fun close() { db.close() }

	private fun track(count: Int, lastCheck: Long = 10L) = TrackEntity(
		mangaId = 10L, lastChapterId = 12L, newChapters = count,
		lastCheckTime = lastCheck, lastChapterDate = 9L,
		lastResult = TrackEntity.RESULT_HAS_UPDATE, lastError = null,
	)

	private fun log(id: Long, unread: Boolean) = TrackLogEntity(
		space = 0,
		id = id, mangaId = 10L, chapters = "Chapter $id",
		chapterIds = id.toString(), createdAt = id, isUnread = unread,
	)

	private suspend fun unread(id: Long) = checkNotNull(db.getTrackLogsDao().findById(id)).isUnread
	private suspend fun counter() = db.getTracksDao().findNewChapters(10L)

	@Test fun protectedRowsNeverBecomeDeletionKeysOrMakeRoomForAnotherSpace() = runBlocking {
		val dao = db.getTrackLogsDao()
		dao.clear(0)
		val deleted = dao.deletions().toSet()
		for (owner in listOf(-1, 1)) {
			db.openHelper.writableDatabase.execSQL("DELETE FROM track_logs")
			db.withTransaction {
				for (i in 1..121) {
					dao.insert(TrackLogEntity(mangaId = 10, chapters = "same", createdAt = 1, isUnread = true, space = owner))
					if (i >= 119) assertEquals(i == 119, dao.trim(119, 0))
				}
			}
			val ids = dao.findAllForManga(10L).mapTo(HashSet()) { it.id }
			assertEquals(121, ids.size)
			assertNull(db.updateFeedReadState(ids, read = true, FeedAction.Normal))
			dao.clear(0)
			dao.gc()
			assertEquals(0, dao.count())
			assertEquals(0, dao.observeUnreadCount().first())
			assertTrue(dao.findAllForSync().isEmpty())
			assertEquals(deleted, dao.deletions().toSet())
			assertEquals(ids, dao.findAllForManga(10L).map { it.id }.toSet())
			assertTrue(dao.findAllForManga(10L).all { it.isUnread })
		}
	}

	@Test fun trimRetainsNewestLogsAtProductionLimit() = runBlocking {
		val dao = db.getTrackLogsDao()
		dao.clear(0)
		db.withTransaction {
			for (id in 1000L until 2000L) {
				dao.insert(TrackLogEntity(
					space = 0,
					id = id, mangaId = 10L, chapters = "Chapter $id",
					chapterIds = id.toString(), createdAt = id / 5L, isUnread = id % 2L == 0L,
				))
			}
		}
		dao.trim(120)
		val retained = dao.findAllForManga(10L)
		assertEquals((1880L until 2000L).toList(), retained.map { it.id })
		assertTrue(retained.all { it.isUnread == (it.id % 2L == 0L) })
		assertEquals(4, counter())
	}

	@Test fun trimAndFeedOrderingUseTimestampThenId() = runBlocking {
		val dao = db.getTrackLogsDao()
		for (id in 103L..105L) {
			dao.insert(TrackLogEntity(
				space = 0,
				id = id, mangaId = 10L, chapters = "Chapter $id",
				chapterIds = id.toString(), createdAt = 200L, isUnread = true,
			))
		}
		dao.insert(TrackLogEntity(
			space = 0,
			id = 106L, mangaId = 10L, chapters = "Older chapter",
			chapterIds = "106", createdAt = 1L, isUnread = false,
		))
		assertEquals(
			listOf(105L, 104L, 103L, 102L, 101L, 106L),
			dao.observeAll(10, emptySet()).first().map { it.trackLog.id },
		)
		dao.trim(2)
		assertEquals(listOf(104L, 105L), dao.findAllForManga(10L).map { it.id })
		assertEquals(listOf(105L, 104L), dao.observeAll(10, emptySet()).first().map { it.trackLog.id })
	}

	@Test fun trimAtOrAboveCountPreservesLogsAndZeroClearsLogs() = runBlocking {
		val dao = db.getTrackLogsDao()
		dao.trim(3)
		dao.trim(2)
		assertEquals(listOf(101L, 102L), dao.findAllForManga(10L).map { it.id })
		dao.trim(0)
		assertTrue(dao.findAllForManga(10L).isEmpty())
		assertEquals(4, counter())
	}

	@Test fun individualReadOnlyChangesTheChosenNotificationAndNeverAdvancesHistory() = runBlocking {
		val h = db.updateFeedReadState(setOf(101L), read = true, FeedAction.Normal)
		assertNotNull(h)
		assertFalse(unread(101L)); assertTrue(unread(102L))
		assertEquals(4, counter())
		assertNull(db.getHistoryDao().findIncludingDeleted(10L, 0))
		h!!.reverse()
		assertTrue(unread(101L)); assertTrue(unread(102L))
		assertEquals(4, counter())
	}

	@Test fun individualUnreadOnlyChangesTheChosenNotificationAndUndoRestoresIt() = runBlocking {
		val first = checkNotNull(db.updateFeedReadState(setOf(101L), read = true, FeedAction.Normal))
		val h = checkNotNull(db.updateFeedReadState(setOf(101L), read = false, FeedAction.Normal))
		assertTrue(unread(101L)); assertTrue(unread(102L))
		h.reverse()
		assertFalse(unread(101L)); assertTrue(unread(102L))
		first.reverse()
		assertTrue(unread(101L))
	}

	@Test fun explicitlySelectedBatchDoesNotAcknowledgeAnUnselectedLog() = runBlocking {
		db.getTrackLogsDao().insert(log(103L, unread = true))
		val h = checkNotNull(db.updateFeedReadState(setOf(101L, 102L), read = true, FeedAction.Normal))
		assertFalse(unread(101L)); assertFalse(unread(102L)); assertTrue(unread(103L))
		assertEquals(4, counter())
		h.reverse()
		assertTrue(unread(101L)); assertTrue(unread(102L)); assertTrue(unread(103L))
	}

	@Test fun finalAcknowledgementClearsCounterAndUndoSafelyRestoresIt() = runBlocking {
		val h = checkNotNull(db.updateFeedReadState(setOf(101L, 102L), read = true, FeedAction.Normal))
		assertFalse(unread(101L)); assertFalse(unread(102L))
		assertEquals(0, counter())
		h.reverse()
		assertTrue(unread(101L)); assertTrue(unread(102L))
		assertEquals(4, counter())
	}

	@Test fun undoNeverClobbersNewerTrackerCounterOrNewLog() = runBlocking {
		val h = checkNotNull(db.updateFeedReadState(setOf(101L, 102L), read = true, FeedAction.Normal))
		db.getTracksDao().upsert(track(7, lastCheck = 30L))
		db.getTrackLogsDao().insert(log(103L, unread = true))
		h.reverse()
		assertEquals(7, counter())
		assertTrue(unread(103L))
		assertFalse(unread(101L)); assertFalse(unread(102L))
	}


	@Test fun undoCannotReverseANewerTrackerAcknowledgement() = runBlocking {
		val h = checkNotNull(db.updateFeedReadState(setOf(101L, 102L), read = true, FeedAction.Normal))
		// External tracker updates metadata and affirms the acknowledged state.
		db.getTracksDao().upsert(track(0, lastCheck = 99L))
		db.getTrackLogsDao().markAsRead(10L, 0)
		h.reverse()
		assertFalse(unread(101L)); assertFalse(unread(102L))
		assertEquals(0, counter())
	}

	@Test fun undoDoesNotReopenLogOrCounterAfterReaderProgressChanges() = runBlocking {
		val h = checkNotNull(db.updateFeedReadState(setOf(101L, 102L), read = true, FeedAction.Normal))
		db.getHistoryDao().upsert(HistoryEntity(
			mangaId = 10L, createdAt = 50L, updatedAt = 51L, chapterId = 102L,
			page = 5, scroll = 0.2f, percent = 0.75f, deletedAt = 0L, chaptersCount = 2, space = 0,
		))
		h.reverse()
		assertFalse(unread(101L)); assertFalse(unread(102L))
		assertEquals(0, counter())
		assertEquals(5, db.getHistoryDao().find(10L, 0)?.page)
	}

	@Test fun noOpReadDoesNotClearCounterOrOfferUndo() = runBlocking {
		assertNull(db.updateFeedReadState(setOf(9999L), read = true, FeedAction.Normal))
		assertEquals(4, counter())
		val read = checkNotNull(db.updateFeedReadState(setOf(101L), read = true, FeedAction.Normal))
		assertNull(db.updateFeedReadState(setOf(101L), read = true, FeedAction.Normal))
		assertEquals(4, counter())
		read.reverse()
	}
}
