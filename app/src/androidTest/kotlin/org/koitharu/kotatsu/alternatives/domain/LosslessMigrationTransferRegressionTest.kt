package org.koitharu.kotatsu.alternatives.domain

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.IsolatedPreferencesContext
import org.koitharu.kotatsu.details.data.ChapterPersonalEntity
import org.koitharu.kotatsu.details.data.MangaNotesRepository
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupEntity
import org.koitharu.kotatsu.favourites.groups.data.LibraryGroupMemberEntity
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.reader.ui.config.MangaReaderProfileStore
import org.koitharu.kotatsu.readerjourney.data.ReaderJourneyChapterEntity
import org.koitharu.kotatsu.stats.data.StatsEntity
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity

@RunWith(AndroidJUnit4::class)
class LosslessMigrationTransferRegressionTest {

	private val context = InstrumentationRegistry.getInstrumentation().targetContext

	@Test
	fun legacyNormalAndPrivateOverridesRemapAndRollBackIndependently() = runTest {
		IsolatedPreferencesContext(context).use { isolated ->
			val db = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
			try {
				val old = manga(985011L, "OLD", "/old", chapter(101L, 1f, "OLD", "/old/1"))
				val new = manga(985012L, "NEW", "/new", chapter(202L, 1f, "NEW", "/new/1"))
				val settings = AppSettings(isolated)
				val legacy = "chapter_read_overrides_${old.id}"
				check(isolated.defaultPreferences.edit().putStringSet(legacy, setOf("101:0")).commit())
				assertEquals(mapOf(101L to false), settings.getChapterReadOverrides(old.id))
				assertTrue(settings.getChapterReadOverrides(old.id, FavouriteSpace.PRIVATE).isEmpty())
				settings.setChapterReadOverride(old.id, 101L, true, FavouriteSpace.PRIVATE)
				assertEquals(setOf("101:0"), isolated.defaultPreferences.getStringSet(legacy, null))
				settings.setChapterReadOverride(new.id, 303L, false, FavouriteSpace.PRIVATE)
				val transfer = LosslessMigrationTransfer(db, settings,
					MangaNotesRepository(isolated), MangaReaderProfileStore(isolated))
				val plan = transfer.prepare(old, new)
				transfer.rollbackReadOverrides(plan, transfer.prepareReadOverrides(plan))
				assertTrue(settings.getChapterReadOverrides(new.id).isEmpty())
				assertEquals(mapOf(303L to false), settings.getChapterReadOverrides(new.id, FavouriteSpace.PRIVATE))
				assertTrue(transfer.prepareReadOverrides(plan))
				transfer.finishReadOverrides(plan)
				assertEquals(mapOf(202L to false), settings.getChapterReadOverrides(new.id))
				assertEquals(mapOf(303L to false, 202L to true), settings.getChapterReadOverrides(new.id, FavouriteSpace.PRIVATE))
				for (space in FavouriteSpace.entries) assertTrue(settings.getChapterReadOverrides(old.id, space).isEmpty())
			} finally {
				db.close()
			}
		}
	}

	@Test
	fun sourceReplacementPreservesAmbiguousOwnersWithoutRekeyingThem() = runTest {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val old = manga(985001L, "OLD", "/old", chapter(985101L, 1f, "OLD", "/old/1"))
			val new = manga(985002L, "NEW", "/new", chapter(985201L, 1f, "NEW", "/new/1"))
			persistManga(database, old)
			persistManga(database, new)
			val dao = database.getFavouriteDownloadIndexDao()
			val path = "/fixture/normal/private/downloads/book"
			for (space in FavouriteSpace.entries) {
				dao.upsert(FavouriteDownloadIndexEntity(old.id, space.dbValue, path))
			}
			val transfer = LosslessMigrationTransfer(database, AppSettings(context),
				MangaNotesRepository(context), MangaReaderProfileStore(context))
			val plan = transfer.prepare(old, new)
			database.withTransaction { transfer.applyRoom(plan) }
			assertEquals(2, dao.findEntries(listOf(old.id)).size)
			assertTrue(dao.findEntries(listOf(new.id)).isEmpty())
		} finally {
			database.close()
		}
	}

	@Test
	fun sourceReplacementRekeysDurableStateWithoutTouchingPhysicalDownload() = runTest {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		val settings = AppSettings(context)
		val oldId = 981_001L
		val newId = 981_002L
		settings.setChapterReadOverrides(oldId, emptyMap())
		settings.setChapterReadOverrides(newId, emptyMap())
		try {
			val oldChapter = chapter(id = 981_101L, number = 7f, sourceName = "MIGRATION_OLD", url = "/old/chapter-7")
			val newChapter = chapter(id = 981_201L, number = 7f, sourceName = "MIGRATION_NEW", url = "/new/chapter-7")
			val oldManga = manga(oldId, "MIGRATION_OLD", "/old/title", oldChapter)
			val newManga = manga(newId, "MIGRATION_NEW", "/new/title", newChapter)
			persistManga(database, oldManga)
			persistManga(database, newManga)

			database.getBookmarksDao().insert(
				BookmarkEntity(
					mangaId = oldId,
					pageId = 981_301L,
					chapterId = oldChapter.id,
					page = 3,
					scroll = 0,
					imageUrl = "https://fixture.invalid/page.jpg",
					createdAt = 10L,
					percent = 0.3f,
					note = "bookmark-note", space = 0),
			)
			database.getHistoryDao().insert(
				HistoryEntity(
					mangaId = oldId,
					createdAt = 20L,
					updatedAt = 30L,
					chapterId = oldChapter.id,
					page = 4,
					scroll = 0.5f,
					percent = 0.7f,
					deletedAt = 0L,
					chaptersCount = 1, space = 0,
				),
			)
			database.getStatsDao().upsert(
				StatsEntity(oldId, startedAt = 40L, duration = 50L, pages = 6, chapters = 1),
			)
			database.getTracksDao().upsert(
				TrackEntity(
					mangaId = oldId,
					lastChapterId = oldChapter.id,
					newChapters = 2,
					lastCheckTime = 60L,
					lastChapterDate = 70L,
					lastResult = TrackEntity.RESULT_HAS_UPDATE,
					lastError = null,
				),
			)
			database.getTrackLogsDao().insert(
				TrackLogEntity(
					id = 981_401L,
					mangaId = oldId,
					chapters = "Chapter 7",
					chapterIds = oldChapter.id.toString(),
					createdAt = 80L,
					isUnread = true,
				),
			)
			database.getChapterPersonalDao().upsert(
				ChapterPersonalEntity(
					mangaId = oldId,
					source = oldChapter.source.name,
					url = oldChapter.url,
					rating = 5,
					note = "chapter-note",
				),
			)
			database.getReaderJourneyDao().mergeChapterAward(
				ReaderJourneyChapterEntity(
					mangaId = oldId,
					chapterId = oldChapter.id,
					isNovel = false,
					readingUnits = 12,
					completionCount = 1,
					awardedXp = 13L,
					firstCompletedAt = 90L,
					lastCompletedAt = 90L,
				),
			)
			val physicalPath = "/storage/emulated/0/Miyorare/Downloads/fixture"
			database.getFavouriteDownloadIndexDao().upsert(
				FavouriteDownloadIndexEntity(oldId, FavouriteSpace.NORMAL.dbValue, physicalPath),
			)
			settings.setChapterReadOverrides(oldId, mapOf(oldChapter.id to true))

			val transfer = LosslessMigrationTransfer(
				database = database,
				settings = settings,
				notesRepository = MangaNotesRepository(context),
				readerProfileStore = MangaReaderProfileStore(context),
			)
			val plan = transfer.prepare(oldManga, newManga)
			val preparedOverrides = transfer.prepareReadOverrides(plan)
			database.withTransaction { transfer.applyRoom(plan) }
			transfer.finishReadOverrides(plan)

			assertTrue(preparedOverrides)
			assertTrue(database.getBookmarksDao().findAll(oldId, 0).isEmpty())
			assertEquals(newChapter.id, database.getBookmarksDao().findAll(newId, 0).single().chapterId)
			assertNull(database.getHistoryDao().find(oldId, 0))
			assertEquals(newChapter.id, database.getHistoryDao().find(newId, 0)?.chapterId)
			assertTrue(database.getStatsDao().findAll(oldId).isEmpty())
			assertEquals(50L, database.getStatsDao().findAll(newId).single().duration)
			assertNull(database.getTracksDao().find(oldId))
			assertEquals(newChapter.id, database.getTracksDao().find(newId)?.lastChapterId)
			assertTrue(database.getTrackLogsDao().findAllForManga(oldId).isEmpty())
			assertEquals(newChapter.id.toString(), database.getTrackLogsDao().findAllForManga(newId).single().chapterIds)
			assertTrue(database.getChapterPersonalDao().findAll(listOf(oldId)).isEmpty())
			val personal = database.getChapterPersonalDao().find(newId, newChapter.source.name, newChapter.url)
			assertEquals(5, personal?.rating)
			assertEquals("chapter-note", personal?.note)
			val journey = database.getReaderJourneyDao().getAllChapterAwards()
			assertFalse(journey.any { it.mangaId == oldId })
			assertTrue(journey.any { it.mangaId == newId && it.chapterId == newChapter.id && it.awardedXp == 13L })
			assertNull(database.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, oldId))
			assertEquals(
				physicalPath,
				database.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, newId)?.path,
			)
			assertTrue(settings.getChapterReadOverrides(oldId).isEmpty())
			assertEquals(mapOf(newChapter.id to true), settings.getChapterReadOverrides(newId))
		} finally {
			settings.setChapterReadOverrides(oldId, emptyMap())
			settings.setChapterReadOverrides(newId, emptyMap())
			database.close()
		}
	}

	@Test
    fun chapterMismatchWithSavedHistoryBlocksMigrationAndPreservesHistory() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        val settings = AppSettings(context)
        val oldId = 983_001L
        val newId = 983_002L
        settings.setChapterReadOverrides(oldId, emptyMap())
        settings.setChapterReadOverrides(newId, emptyMap())
        try {
            val oldChapter = chapter(983_101L, 7f, "MIGRATION_OLD", "/old/chapter-7")
            val newChapter = chapter(983_201L, 8f, "MIGRATION_NEW", "/new/chapter-8")
            val oldManga = manga(oldId, "MIGRATION_OLD", "/old/title", oldChapter)
            val newManga = manga(newId, "MIGRATION_NEW", "/new/title", newChapter)
            persistManga(database, oldManga)
            persistManga(database, newManga)
            database.getHistoryDao().insert(
                HistoryEntity(mangaId = oldId, createdAt = 1L, updatedAt = 2L,
                    chapterId = oldChapter.id, page = 3, scroll = 0.5f, percent = 0.4f,
                    deletedAt = 0L, chaptersCount = 1, space = 0),
            )
            val transfer = LosslessMigrationTransfer(
                database, settings, MangaNotesRepository(context), MangaReaderProfileStore(context),
            )
            val plan = transfer.prepare(oldManga, newManga)
            val failure = runCatching {
                database.withTransaction { transfer.applyRoom(plan) }
            }.exceptionOrNull()
            assertTrue(failure is LosslessMigrationConflictException)
            assertEquals(MigrationConflictReason.CHAPTER_MAPPING,
                (failure as LosslessMigrationConflictException).reason)
            assertEquals(oldChapter.id, database.getHistoryDao().find(oldId, 0)?.chapterId)
            assertNull(database.getHistoryDao().find(newId, 0))
        } finally {
            settings.setChapterReadOverrides(oldId, emptyMap())
            settings.setChapterReadOverrides(newId, emptyMap())
            database.close()
        }
    }

    @Test
    fun existingDifferentTargetHistoryIsReportedSeparatelyAndPreserved() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        val settings = AppSettings(context)
        val oldId = 984_001L
        val newId = 984_002L
        settings.setChapterReadOverrides(oldId, emptyMap())
        settings.setChapterReadOverrides(newId, emptyMap())
        try {
            val oldChapter = chapter(984_101L, 7f, "MIGRATION_OLD", "/old/chapter-7")
            val newChapter = chapter(984_201L, 7f, "MIGRATION_NEW", "/new/chapter-7")
            val oldManga = manga(oldId, "MIGRATION_OLD", "/old/title", oldChapter)
            val newManga = manga(newId, "MIGRATION_NEW", "/new/title", newChapter)
            persistManga(database, oldManga)
            persistManga(database, newManga)
            database.getHistoryDao().insert(
                HistoryEntity(mangaId = oldId, createdAt = 1L, updatedAt = 2L,
                    chapterId = oldChapter.id, page = 3, scroll = 0.5f, percent = 0.4f,
                    deletedAt = 0L, chaptersCount = 1, space = 0),
            )
            database.getHistoryDao().insert(
                HistoryEntity(mangaId = newId, createdAt = 4L, updatedAt = 5L,
                    chapterId = newChapter.id, page = 1, scroll = 0.1f, percent = 0.2f,
                    deletedAt = 0L, chaptersCount = 1, space = 0),
            )
            val transfer = LosslessMigrationTransfer(
                database, settings, MangaNotesRepository(context), MangaReaderProfileStore(context),
            )
            val plan = transfer.prepare(oldManga, newManga)
            val failure = runCatching {
                database.withTransaction { transfer.applyRoom(plan) }
            }.exceptionOrNull()
            assertTrue(failure is LosslessMigrationConflictException)
            assertEquals(MigrationConflictReason.DESTINATION_HISTORY,
                (failure as LosslessMigrationConflictException).reason)
            assertEquals(oldChapter.id, database.getHistoryDao().find(oldId, 0)?.chapterId)
            assertEquals(newChapter.id, database.getHistoryDao().find(newId, 0)?.chapterId)
        } finally {
            settings.setChapterReadOverrides(oldId, emptyMap())
            settings.setChapterReadOverrides(newId, emptyMap())
            database.close()
        }
    }

    @Test
	fun sourceReplacementRejectsDestinationAlreadyInDifferentLibraryGroup() = runTest {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		val settings = AppSettings(context)
		val oldId = 982_001L
		val newId = 982_002L
		settings.setChapterReadOverrides(oldId, emptyMap())
		settings.setChapterReadOverrides(newId, emptyMap())
		try {
			val oldChapter = chapter(id = 982_101L, number = 3f, sourceName = "MIGRATION_OLD", url = "/old/chapter-3")
			val newChapter = chapter(id = 982_201L, number = 3f, sourceName = "MIGRATION_NEW", url = "/new/chapter-3")
			val oldManga = manga(oldId, "MIGRATION_OLD", "/old/title", oldChapter)
			val newManga = manga(newId, "MIGRATION_NEW", "/new/title", newChapter)
			persistManga(database, oldManga)
			persistManga(database, newManga)

			val groupsDao = database.getLibraryGroupsDao()
			val sourceGroupId = groupsDao.insertGroup(
				LibraryGroupEntity(
					title = "Source group",
					coverUrl = null,
					createdAt = 1L,
					space = FavouriteSpace.NORMAL.dbValue,
				),
			)
			val destinationGroupId = groupsDao.insertGroup(
				LibraryGroupEntity(
					title = "Destination group",
					coverUrl = null,
					createdAt = 2L,
					space = FavouriteSpace.NORMAL.dbValue,
				),
			)
			groupsDao.insertMembers(
				listOf(
					LibraryGroupMemberEntity(sourceGroupId, oldId, position = 0),
					LibraryGroupMemberEntity(destinationGroupId, newId, position = 0),
				),
			)

			val transfer = LosslessMigrationTransfer(
				database = database,
				settings = settings,
				notesRepository = MangaNotesRepository(context),
				readerProfileStore = MangaReaderProfileStore(context),
			)
			val plan = transfer.prepare(oldManga, newManga)
			val error = runCatching {
				database.withTransaction { transfer.applyRoom(plan) }
			}.exceptionOrNull()

			assertTrue(error is LosslessMigrationConflictException)
			assertTrue(error?.message?.contains("different library group") == true)
			assertEquals(
				sourceGroupId,
				groupsDao.findMembersByMangaIds(listOf(oldId), FavouriteSpace.NORMAL.dbValue).single().groupId,
			)
			assertEquals(
				destinationGroupId,
				groupsDao.findMembersByMangaIds(listOf(newId), FavouriteSpace.NORMAL.dbValue).single().groupId,
			)
		} finally {
			settings.setChapterReadOverrides(oldId, emptyMap())
			settings.setChapterReadOverrides(newId, emptyMap())
			database.close()
		}
	}

	private suspend fun persistManga(database: MangaDatabase, manga: Manga) {
		val tags = manga.tags.toEntities()
		database.getTagsDao().upsert(tags)
		database.getMangaDao().upsert(manga.toEntity(), tags)
	}

	private fun manga(id: Long, sourceName: String, url: String, chapter: MangaChapter): Manga =
		SampleData.mangaDetails.copy(
			id = id,
			source = MissingMangaSource(sourceName),
			url = url,
			publicUrl = "https://fixture.invalid$url",
			chapters = listOf(chapter),
		)

	private fun chapter(id: Long, number: Float, sourceName: String, url: String) = MangaChapter(
		id = id,
		title = "Chapter $number",
		number = number,
		volume = 0,
		url = url,
		scanlator = null,
		uploadDate = 0L,
		branch = null,
		source = MissingMangaSource(sourceName),
	)
}
