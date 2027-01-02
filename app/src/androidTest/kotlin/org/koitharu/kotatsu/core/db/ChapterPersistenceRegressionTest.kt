package org.koitharu.kotatsu.core.db

import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import org.koitharu.kotatsu.alternatives.domain.moveScopedNotes
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import androidx.lifecycle.ProcessLifecycleOwner
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import android.os.SystemClock
import android.content.Intent
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Rule
import org.koitharu.kotatsu.list.ui.MangaCardStatus
import org.koitharu.kotatsu.list.ui.MangaIndicatorsView
import org.koitharu.kotatsu.list.ui.MangaSelectionDecoration
import org.koitharu.kotatsu.core.db.entity.toEntities
import org.koitharu.kotatsu.details.ui.mapChapters
import org.koitharu.kotatsu.details.data.ChapterPersonalMetadata
import org.koitharu.kotatsu.details.ui.ChapterNoteSearch
import org.koitharu.kotatsu.details.ui.ChapterPersonalEditor
import org.koitharu.kotatsu.details.ui.InlineChapterCard
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.details.ui.pager.filterChapterSearch
import org.koitharu.kotatsu.history.data.HistoryEntity
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.CompletableDeferred
import org.koitharu.kotatsu.readerjourney.domain.launchJourneyCommit
import androidx.preference.PreferenceManager
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.explore.data.ExploreContentFilter
import org.koitharu.kotatsu.explore.data.ExploreContentPreferences
import org.koitharu.kotatsu.explore.data.ExploreContentState
import org.koitharu.kotatsu.explore.domain.ExploreContinue
import org.koitharu.kotatsu.explore.domain.ExploreVisibility
import org.koitharu.kotatsu.explore.domain.MangaShowcase
import org.koitharu.kotatsu.explore.domain.ShowcaseOptions
import org.koitharu.kotatsu.explore.domain.PicksInput
import org.koitharu.kotatsu.explore.domain.ShowcaseGenre
import org.koitharu.kotatsu.core.model.MangaSourceInfo
import org.koitharu.kotatsu.kotatsu.model.KotatsuMangaSource
import org.koitharu.kotatsu.stats.data.StatsEntity
import org.koitharu.kotatsu.explore.data.ExploreContentClass
import org.koitharu.kotatsu.core.db.entity.TagEntity
import org.koitharu.kotatsu.favourites.domain.FavouriteUnreadCounter
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.migrations.Migration45To46
import org.koitharu.kotatsu.core.db.migrations.Migration46To47
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.local.data.LegacyChapterDownloadCompat
import org.koitharu.kotatsu.local.data.importer.importArchive
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.nav.MangaIntent
import org.koitharu.kotatsu.core.os.AppShortcutManager
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.favourites.domain.FavouriteDownloadOwnershipIndex
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaLinkResolver
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.parser.SourceHealthRepository
import org.koitharu.kotatsu.details.domain.ProgressUpdateUseCase
import org.koitharu.kotatsu.history.data.HistoryLocalObserver
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.details.ui.pager.ChapterSortDirectionTestFixture
import org.koitharu.kotatsu.details.ui.pager.ChapterSortMode
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.domain.CheckNewChaptersUseCase
import org.koitharu.kotatsu.tracker.domain.FeedAction
import org.koitharu.kotatsu.tracker.domain.GetTracksUseCase
import org.koitharu.kotatsu.tracker.domain.SmartUpdatePolicy
import org.koitharu.kotatsu.tracker.domain.TrackingRepository
import org.koitharu.kotatsu.tracker.domain.updateFeedReadState
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Provider
import kotlin.system.measureTimeMillis

/**
 * Regression coverage for the cold-start chapter path.
 *
 * These tests deliberately use a file-backed Room database and close/reopen it so a passing
 * result cannot be explained by MemoryContentCache, DetailsNavigationCache, or a still-live
 * Room instance. This is the closest deterministic instrumentation analogue to Android killing
 * and recreating the Miyorare process.
 */
@RunWith(AndroidJUnit4::class)
@HiltAndroidTest
class ChapterPersistenceRegressionTest {
	@get:Rule val hiltRule = HiltAndroidRule(this)
	@javax.inject.Inject lateinit var imageLoaderProvider: Provider<coil3.ImageLoader>
	@javax.inject.Inject lateinit var chapterSortFixture: Provider<ChapterSortDirectionTestFixture>
	@javax.inject.Inject lateinit var trackerMangaFactory: Provider<MangaRepository.Factory>
	@javax.inject.Inject lateinit var trackerLocalRepository: Provider<LocalMangaRepository>
	@javax.inject.Inject lateinit var trackerHistoryObserver: Provider<HistoryLocalObserver>
	@javax.inject.Inject lateinit var trackerNetworkState: Provider<NetworkState>

	private val context = InstrumentationRegistry.getInstrumentation().targetContext

	@Test
	fun delayedJourneyCommitSurvivesReaderScopeCancellation() = runBlocking {
		val db = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		val entered = CompletableDeferred<Unit>()
		val release = CompletableDeferred<Unit>()
		val committed = CompletableDeferred<Unit>()
		try {
			val reader = launch {
				val pending = launchJourneyCommit {
					db.withTransaction {
						entered.complete(Unit)
						release.await()
						db.getReaderJourneyDao().awardCompletion(71, 8, false, 0, 10, 100)
					}
					committed.complete(Unit)
				}
				pending.start()
				pending.join()
			}
			withTimeout(10_000) {
				entered.await()
				reader.cancel()
				reader.join()
				release.complete(Unit)
				committed.await()
			}
			assertEquals(10L, db.getReaderJourneyDao().getProfile()?.totalXp)
			assertEquals(1, db.getReaderJourneyDao().getAllChapterAwards().single().completionCount)
		} finally {
			release.complete(Unit)
			db.close()
		}
	}

	/** Default PR Android 15 DB suite must exercise newly added per-chapter regressions. */
	@Test
    fun widgetHistoryResumeIsNotAnExplicitBookmarkPage() {
        val manga = remoteDetails()
        val chapterId = requireNotNull(manga.chapters).first().id
        val explicit = org.koitharu.kotatsu.core.nav.ReaderIntent.Builder(context)
            .manga(manga).state(org.koitharu.kotatsu.reader.ui.ReaderState(chapterId, 70, 0))
            .build().intent
        assertEquals(false, explicit.getBooleanExtra(
            org.koitharu.kotatsu.core.nav.ReaderIntent.EXTRA_HISTORY_RESUME, false,
        ))

        val history = org.koitharu.kotatsu.core.model.MangaHistory(
            createdAt = java.time.Instant.EPOCH,
            updatedAt = java.time.Instant.EPOCH,
            chapterId = chapterId,
            page = 70,
            scroll = 0,
            percent = 0.1f,
            chaptersCount = requireNotNull(manga.chapters).size,
        )
        val widget = org.koitharu.kotatsu.widget.common.WidgetIntents.readerIntent(context, manga, history)
        assertEquals(0, widget.getIntExtra(org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE, -1))
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val tap = org.koitharu.kotatsu.widget.common.WidgetIntents.continueReading(context, manga.id)
            assertTrue(tap.isBroadcast && tap.isImmutable)
        }
        assertEquals(true, widget.getBooleanExtra(
            org.koitharu.kotatsu.core.nav.ReaderIntent.EXTRA_HISTORY_RESUME, false,
        ))
    }

	@Test
	fun exploreContinueUsesUnreadChaptersAndLastCheckWithoutAcknowledgingFeed() = runBlocking {
		val isolated = object : ContextWrapper(context) {
			override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
				super.getSharedPreferences("explore-continue-$name", mode)
		}
		val prefs = PreferenceManager.getDefaultSharedPreferences(isolated)
		check(prefs.edit().clear().putBoolean(AppSettings.KEY_TRACKER_ENABLED, true)
			.putStringSet(AppSettings.KEY_TRACK_SOURCES, setOf(AppSettings.TRACK_HISTORY)).commit())
		try {
			withDatabase { db ->
				val settings = AppSettings(isolated)
				val reading = ExploreContinue(db, settings, ExploreContentPreferences(context), FavouriteUnreadCounter(db, settings))
				val visibility = ExploreVisibility(0L, ExploreContentState(ExploreContentFilter.ALL, true), emptyMap(), false)
				assertTrue(reading.read(visibility).isEmpty())
				suspend fun seed(id: Long, lastCheck: Long, count: Int, space: Int = 0) {
					val manga = remoteDetails().copy(id = id)
					db.getMangaDao().upsert(manga.toEntity())
					val first = requireNotNull(manga.chapters).first()
					val chapters = List(count) { index ->
						first.copy(id = index + 1L, title = "Chapter " + (index + 1), url = "chapter/$index")
					}
					db.getChaptersDao().replaceAll(id, chapters.withIndex().toEntities(id))
					db.getHistoryDao().upsert(HistoryEntity(id, 1L, 1L, 1L, 0, 0f, 0.25f, 0L, count, space))
					db.getTracksDao().upsert(TrackEntity(id, 1L, 9, lastCheck, 1L, TrackEntity.RESULT_NO_UPDATE, null))
				}
				seed(65001, 10, 3)
				seed(65002, 100, 1)
				seed(65003, 20, 2)
				seed(65004, 110, 4, FavouriteSpace.PRIVATE.dbValue)
				seed(65005, 20, 3)
				val cards = reading.read(visibility)
				assertEquals(listOf(65005L, 65003L, 65001L), cards.map { it.manga.id })
				assertEquals(listOf(2, 1, 2), cards.map { it.unread })
				assertEquals("Chapter 1", cards.first().chapter)
				assertEquals(9, db.getTracksDao().findNewChapters(65002))
				val category = FavouriteCategoryEntity(
					categoryId = 1, createdAt = 1L, sortKey = 0, title = "Followed", order = "NEWEST",
					track = true, downloadNewChapters = false, isVisibleInLibrary = true, deletedAt = 0L,
				)
				db.getFavouriteCategoriesDao().upsert(category)
				db.getFavouriteCategoriesDao().upsert(category.copy(categoryId = 2, space = FavouriteSpace.PRIVATE.dbValue))
				db.getFavouritesDao().insert(FavouriteEntity(65001L, 1L, 0, false, 1L, 0L))
				val logs = db.getTrackLogsDao()
				logs.insert(TrackLogEntity(1L, 65003L, "old", "2", 1L, true))
				check(prefs.edit().putStringSet(AppSettings.KEY_TRACK_SOURCES, setOf(AppSettings.TRACK_FAVOURITES)).commit())
				suspend fun ids() = reading.read(visibility).map { it.manga.id }
				assertEquals(listOf(65001L), ids())
				assertEquals(1, logs.findAllForManga(65003L).size)
				db.getPrivateFavouritesDao().insert(PrivateFavouriteEntity(65001L, 2L, 0, false, 1L, 0L))
				assertTrue(ids().isEmpty())
				check(prefs.edit().putStringSet(AppSettings.KEY_TRACK_SOURCES, setOf(AppSettings.TRACK_HISTORY)).commit())
				assertEquals(listOf(65005L, 65003L), ids())
				db.getPrivateFavouritesDao().delete(65001L)
				assertEquals(listOf(65005L, 65003L, 65001L), ids())
				check(prefs.edit().putStringSet(AppSettings.KEY_TRACK_SOURCES, setOf(AppSettings.TRACK_FAVOURITES)).commit())
				db.getFavouriteCategoriesDao().upsert(category.copy(track = false))
				assertTrue(ids().isEmpty())
				db.getFavouriteCategoriesDao().upsert(category.copy(track = false, downloadNewChapters = true))
				assertEquals(listOf(65001L), ids())
				check(prefs.edit().putBoolean(AppSettings.KEY_TRACKER_ENABLED, false).commit())
				assertTrue(ids().isEmpty())
				check(prefs.edit().putBoolean(AppSettings.KEY_TRACKER_ENABLED, true).commit())
				db.getTracksDao().clear()
				assertTrue(reading.read(visibility).isEmpty())
			}
		} finally {
			prefs.edit().clear().commit()
		}
	}

	@Test
	fun genrePicksRejectRestrictedSourcesAndPrivateTitlesIncludingOtherSourceCopies() = runBlocking {
		withDatabase { db ->
			val showcase = MangaShowcase(db, AppSettings(context), ExploreContentPreferences(context))
			val adult = KotatsuMangaSource("restricted", "Restricted", "en", "HENTAI")
			val input = PicksInput(listOf(MangaSourceInfo(adult, isEnabled = true, isPinned = true)), "en")
			suspend fun load(filter: ExploreContentFilter) = showcase.load(
				ShowcaseOptions(
					ExploreVisibility(0L, ExploreContentState(filter, true), emptyMap(), false),
					suggestions = false, hideLibrary = false, excludeAdult = false, excludedTags = emptySet(),
				), input,
			)
			val category = FavouriteCategoryEntity(
				categoryId = 1, createdAt = 1L, sortKey = 0, title = "Normal", order = "NEWEST",
				track = true, downloadNewChapters = false, isVisibleInLibrary = true, deletedAt = 0L,
			)
			db.getFavouriteCategoriesDao().upsert(category)
			db.getFavouriteCategoriesDao().upsert(category.copy(categoryId = 2, space = FavouriteSpace.PRIVATE.dbValue))
			for (id in 65201L..65203L) {
				val source = "fixture$id"
				val tag = TagEntity(id, "Drama", "drama", source, false)
				db.getTagsDao().upsert(listOf(tag))
				db.getMangaDao().upsert(remoteDetails().toEntity().copy(
					id = id, source = source, isNsfw = false, contentRating = null,
					title = if (id == 65203L) "Visible" else "Same book",
				), listOf(tag))
				db.getTracksDao().upsert(TrackEntity(id, 1L, 0, 1L, 1L, TrackEntity.RESULT_NO_UPDATE, null))
				db.getHistoryDao().upsert(HistoryEntity(id, 1L, 1L, 1L, 0, 0f, 0.25f, 0L, 1, 0))
				db.getStatsDao().upsert(StatsEntity(id, 1L, 20L, 1))
			}
			val genre = ShowcaseGenre.DRAMA
			val all = load(ExploreContentFilter.ALL)
			assertTrue(all.picks.getValue(genre).state.value.hasMore)
			assertEquals(2, all.groups.getValue(genre).size)
			db.getFavouritesDao().insert(FavouriteEntity(65201L, 1L, 0, false, 1L, 0L))
			db.getPrivateFavouritesDao().insert(PrivateFavouriteEntity(65201L, 2L, 0, false, 1L, 0L))
			val sfw = load(ExploreContentFilter.SFW)
			assertEquals(false, sfw.picks.getValue(genre).state.value.hasMore)
			assertEquals(listOf(65203L), sfw.groups.getValue(genre).map { it.id })
			assertEquals(setOf("fixture65202", "fixture65203"), db.getMangaDao().findPicksUsage().map { it.source }.toSet())
		}
	}

	@Test
	fun sfwShowcaseFiltersSourceIdentityBeforeRankingTasteAndSelectingCards() = runBlocking {
		withDatabase { db ->
			val showcase = MangaShowcase(db, AppSettings(context), ExploreContentPreferences(context))
			suspend fun manga(id: Long, source: String) {
				val tag = TagEntity(id, "Drama", "drama", source, false)
				db.getTagsDao().upsert(listOf(tag))
				db.getMangaDao().upsert(
					remoteDetails().toEntity().copy(id = id, source = source, isNsfw = false, contentRating = null),
					listOf(tag),
				)
				db.getTracksDao().upsert(TrackEntity(id, 1L, 0, 1L, 1L, TrackEntity.RESULT_NO_UPDATE, null))
			}
			manga(65101L, "restricted")
			manga(65102L, "ordinary")
			db.getHistoryDao().upsert(HistoryEntity(65101L, 1L, 1L, 1L, 0, 0f, 0.25f, 0L, 1, 0))
			suspend fun load(filter: ExploreContentFilter) = showcase.load(ShowcaseOptions(
				ExploreVisibility(0L, ExploreContentState(filter, true),
					mapOf("source:restricted" to ExploreContentClass.NSFW), false),
				suggestions = false, hideLibrary = false, excludeAdult = false, excludedTags = emptySet(),
			))
			val sfw = load(ExploreContentFilter.SFW)
			assertEquals(listOf(65102L), sfw.top.map { it.id })
			assertTrue(sfw.taste.isEmpty())
			assertEquals(setOf(65101L, 65102L), load(ExploreContentFilter.ALL).taste.map { it.id }.toSet())
			assertEquals(listOf(65101L), load(ExploreContentFilter.NSFW).taste.map { it.id })
			db.getHistoryDao().upsert(HistoryEntity(65102L, 1L, 1L, 1L, 0, 0f, 0.25f, 0L, 1, 0))
			assertEquals(listOf(65102L), load(ExploreContentFilter.SFW).taste.map { it.id })
		}
	}

	@Test
	fun queuedTrackerSnapshotDoesNotRepublishAChapterAlreadyRecordedByDetails() = runBlocking {
		assertQueuedTrackerUpdates(workerChapterIds = listOf(10L, 11L), expectedWorkerChapterIds = emptyList())
	}

	@Test
	fun queuedTrackerSnapshotPublishesOnlyChaptersAddedAfterDetails() = runBlocking {
		assertQueuedTrackerUpdates(workerChapterIds = listOf(10L, 11L, 12L), expectedWorkerChapterIds = listOf(12L))
	}

	@Test
	fun queuedTrackerSnapshotDoesNotRecreateRemovedTracker() = runBlocking {
		assertQueuedTrackerUpdates(
			workerChapterIds = listOf(10L, 11L, 12L),
			expectedWorkerChapterIds = emptyList(),
			removeTrackBeforeWorker = true,
		)
	}

	@Test
	fun feedRemovalRollsBackTheSelectionAndUndoPreservesReusedIds() = runBlocking {
		withDatabase { database ->
			val repository = TrackingRepository(
				database, AppSettings(context), ProgressUpdateUseCase(
					trackerMangaFactory.get(), database, trackerLocalRepository.get(), trackerNetworkState.get(),
				),
			)
			val manga = remoteDetails()
			database.getMangaDao().upsert(manga.toEntity())
			val dao = database.getTrackLogsDao()
			fun row(id: Long, text: String) = TrackLogEntity(id, manga.id, text, "$id", 10L, isUnread = id != 1L, space = 0)
			for (id in 1L..3L) dao.insert(row(id, "entry $id"))
			val sql = database.openHelper.writableDatabase
			sql.execSQL("CREATE TRIGGER fail_second BEFORE DELETE ON track_logs WHEN OLD.id = 2 BEGIN SELECT RAISE(ABORT, 'test failure'); END")
			val selection = linkedSetOf(1L, 99L, 2L)
			val failure = runCatching { repository.removeLogs(selection, FeedAction.Normal) }.exceptionOrNull()
			assertTrue(failure is android.database.sqlite.SQLiteException)
			assertTrue(dao.deletions().isEmpty())
			assertEquals(listOf(1L, 2L, 3L), dao.findAllForManga(manga.id).map { it.id })
			sql.execSQL("DROP TRIGGER fail_second")
			val undo = checkNotNull(repository.removeLogs(selection, FeedAction.Normal))
			assertEquals(2, dao.deletions().size)
			assertEquals(listOf(3L), dao.findAllForManga(manga.id).map { it.id })
			assertNull(repository.removeLogs(selection, FeedAction.Normal))
			dao.insert(row(2, "replacement"))
			undo.reverse()
			assertEquals(1, dao.deletions().size)
			assertEquals(false, dao.findById(1)?.isUnread)
			assertEquals("replacement", dao.findById(2)?.chapters)
			assertEquals("entry 3", dao.findById(3)?.chapters)
			assertNull(dao.findById(99))

			val stale = checkNotNull(repository.removeLogs(setOf(3L), FeedAction.Normal))
			database.getHistoryDao().upsert(HistoryEntity(manga.id, 1L, 1L, 1L, 0, 0f, .25f, 0L, 1,
				FavouriteSpace.PRIVATE.dbValue))
			stale.reverse()
			assertNull(dao.findById(3))
			assertEquals(2, dao.deletions().size)
		}
	}

	@Test
	fun trackerWritesBoundFeedAcrossSpacesWithoutChangingAcknowledgementOrImportPaths() = runBlocking {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val repository = TrackingRepository(
				database, AppSettings(context), ProgressUpdateUseCase(
					trackerMangaFactory.get(), database, trackerLocalRepository.get(), trackerNetworkState.get(),
				),
			)
			val normal = remoteDetails().copy(id = 9011L)
			val privateManga = normal.copy(id = 9012L, url = normal.url + "-private", publicUrl = normal.publicUrl + "-private")
			val template = requireNotNull(normal.chapters).first()
			val dao = database.getTrackLogsDao()
			database.getMangaDao().upsert(normal.toEntity())
			database.getMangaDao().upsert(privateManga.toEntity())
			database.getFavouriteCategoriesDao().upsert(FavouriteCategoryEntity(
				categoryId = 2, createdAt = 1L, sortKey = 0, title = "Private retention fixture", order = "NEWEST",
				track = true, downloadNewChapters = false, isVisibleInLibrary = true, deletedAt = 0L,
				space = FavouriteSpace.PRIVATE.dbValue,
			))
			database.getPrivateFavouritesDao().insert(PrivateFavouriteEntity(
				mangaId = privateManga.id, categoryId = 2L, sortKey = 0, isPinned = false, createdAt = 1L, deletedAt = 0L,
			))

			fun chapter(id: Long) = template.copy(id = id, branch = null, title = "Chapter $id")
			suspend fun save(id: Long) {
				val manga = if (id % 2L == 0L) privateManga else normal
				val chapter = chapter(id)
				val space = if (manga.id == normal.id) FavouriteSpace.NORMAL else FavouriteSpace.PRIVATE
				val request = checkNotNull(repository.request(manga.id, space, { true }))
				repository.saveUpdates(MangaUpdates.Success(manga.copy(chapters = listOf(chapter)), null, listOf(chapter), true), request)
			}
			suspend fun allLogs() = (dao.findAllForManga(normal.id) + dao.findAllForManga(privateManga.id))
				.sortedWith(compareBy<TrackLogEntity> { it.createdAt }.thenBy { it.id })
			val expected = ArrayList<TrackLogEntity>()
			for (id in 1L..200L) {
				save(id)
				val mangaId = if (id % 2L == 0L) privateManga.id else normal.id
				val inserted = dao.findAllForManga(mangaId).single { it.chapterIds == id.toString() }
				if (id % 7L == 0L) dao.markLogAsRead(inserted.id, inserted.space)
				expected += checkNotNull(dao.findById(inserted.id))
				val retained = expected.sortedWith(compareBy<TrackLogEntity> { it.createdAt }.thenBy { it.id }).takeLast(120)
				assertEquals("Physical retention after tracker write $id", retained.map { it.id }, allLogs().map { it.id })
			}
			val retained = allLogs()
			assertEquals(120, retained.size)
			assertTrue(retained.all { it.isUnread == (it.chapterIds.toLong() % 7L != 0L) })
			assertEquals(100, repository.getNewChaptersCount(normal.id))
			assertEquals(0, repository.getNewChaptersCount(privateManga.id))
			assertEquals(100, repository.getNewChaptersCount(privateManga.id, FavouriteSpace.PRIVATE))
			assertNull(database.getHistoryDao().findIncludingDeleted(normal.id, 0))
			assertNull(database.getHistoryDao().findIncludingDeleted(privateManga.id, 1))

			val normalRows = retained.filter { it.mangaId == normal.id }
			val privateRows = retained.filter { it.mangaId == privateManga.id }
			assertEquals(normalRows.map { it.id }.reversed(), dao.observeAll(200, emptySet()).first().map { it.trackLog.id })
			assertEquals(privateRows.map { it.id }.reversed(), dao.observeAllPrivate(200, emptySet()).first().map { it.trackLog.id })
			assertEquals(normalRows.size, dao.count())
			assertEquals(normalRows.count { it.isUnread }, repository.observeUnreadUpdatesCount().first())

			// Generic insertion (used by import/sync/migration) and removal Undo are not tracker writes.
			val importedId = dao.insert(TrackLogEntity(
				space = 0,
				mangaId = normal.id, chapters = "Imported entry", chapterIds = "999", createdAt = 1L, isUnread = false,
			))
			assertEquals(121, allLogs().size)
			val undo = checkNotNull(repository.removeLogs(setOf(importedId), FeedAction.Normal))
			assertNull(dao.findById(importedId))
			undo.reverse()
			assertEquals(121, allLogs().size)
			assertEquals(false, dao.findById(importedId)?.isUnread)
			val beforeNoUpdate = allLogs().map { it.id }
			val details = normal.copy(chapters = listOf(chapter(199L)))
			val request = checkNotNull(repository.request(normal.id, FavouriteSpace.NORMAL, { true }))
			repository.saveUpdates(MangaUpdates.Success(details, null, emptyList(), true), request)
			repository.saveUpdates(MangaUpdates.Success(details, null, listOf(chapter(199L)), false), request)
			repository.saveUpdates(MangaUpdates.Failure(details, null), request)
			assertEquals(beforeNoUpdate, allLogs().map { it.id })
			assertEquals(100, repository.getNewChaptersCount(normal.id))

			save(201L)
			assertEquals(120, allLogs().size)
			assertNull(dao.findById(importedId))
			assertEquals(101, repository.getNewChaptersCount(normal.id))
			assertEquals(100, repository.getNewChaptersCount(privateManga.id, FavouriteSpace.PRIVATE))

			// A blocked write must not advance the tracker or duplicate its delta on retry.
			dao.clear(0)
			while (dao.physicalSize() < 120) {
				dao.insert(TrackLogEntity(mangaId = privateManga.id, chapters = "protected", createdAt = 1, isUnread = true, space = 1))
			}
			save(203)
			assertEquals(201L, repository.getTrackOrNull(normal)?.lastChapterId)
			assertEquals(101, repository.getNewChaptersCount(normal.id))
			assertEquals(1, dao.delete(dao.findAllForManga(privateManga.id).first().id, 1))
			save(203)
			save(203)
			assertEquals(203L, repository.getTrackOrNull(normal)?.lastChapterId)
			assertEquals(102, repository.getNewChaptersCount(normal.id))
			assertEquals(listOf("203"), dao.findAllForManga(normal.id).map { it.chapterIds })
			assertEquals(120, dao.physicalSize())
			val last = dao.findAllForManga(normal.id).single()
			val fullUndo = checkNotNull(repository.removeLogs(setOf(last.id), FeedAction.Normal))
			dao.insert(TrackLogEntity(mangaId = privateManga.id, chapters = "held", createdAt = 1, isUnread = true))
			fullUndo.reverse()
			assertNull(dao.findEvent(last.eventId))
			assertEquals(120, dao.physicalSize())
			val sql = database.openHelper.writableDatabase
			for (owner in listOf(-1, 1)) {
				sql.execSQL("DELETE FROM track_logs")
				repeat(119) {
					dao.insert(TrackLogEntity(mangaId = privateManga.id, chapters = "held", createdAt = 1, isUnread = true, space = owner))
				}
				val accepted = if (owner == -1) 205L else 209L
				save(accepted)
				assertEquals(accepted, repository.getTrackOrNull(normal)?.lastChapterId)
				assertEquals(120, dao.physicalSize())
				sql.execSQL("UPDATE track_logs SET space=$owner WHERE space=0")
				val before = repository.getNewChaptersCount(normal.id)
				for (size in 120..121) {
					if (size == 121) dao.insert(TrackLogEntity(mangaId = privateManga.id, chapters = "held", createdAt = 2, isUnread = true, space = owner))
					repeat(2) { save(accepted + 2) }
					assertEquals(size, dao.physicalSize())
					assertEquals(accepted, repository.getTrackOrNull(normal)?.lastChapterId)
					assertEquals(before, repository.getNewChaptersCount(normal.id))
				}
			}
		} finally {
			database.close()
		}
	}

	@Test
	fun feedUnreadFilterAppliesBeforeLimitAndPreservesSpacesAndAcknowledgement() = runBlocking {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val normal = remoteDetails().copy(id = 9021L).toEntity().copy(isNsfw = false)
			val privateManga = normal.copy(id = 9022L, url = normal.url + "-private", publicUrl = normal.publicUrl + "-private")
			val nsfw = normal.copy(id = 9023L, url = normal.url + "-nsfw", publicUrl = normal.publicUrl + "-nsfw", isNsfw = true)
			for (manga in listOf(normal, privateManga, nsfw)) {
				database.getMangaDao().upsert(manga)
				database.getTracksDao().upsert(TrackEntity(
					mangaId = manga.id, lastChapterId = 12L, newChapters = 4,
					lastCheckTime = 10L, lastChapterDate = 9L,
					lastResult = TrackEntity.RESULT_HAS_UPDATE, lastError = null,
				))
			}
			database.getFavouriteCategoriesDao().upsert(FavouriteCategoryEntity(
				categoryId = 2, createdAt = 1L, sortKey = 0, title = "Private unread fixture", order = "NEWEST",
				track = true, downloadNewChapters = false, isVisibleInLibrary = true, deletedAt = 0L,
				space = FavouriteSpace.PRIVATE.dbValue,
			))
			database.getPrivateFavouritesDao().insert(PrivateFavouriteEntity(
				mangaId = privateManga.id, categoryId = 2L, sortKey = 0, isPinned = false, createdAt = 1L, deletedAt = 0L,
			))
			val dao = database.getTrackLogsDao()
			suspend fun insert(id: Long, mangaId: Long, time: Long, unread: Boolean) {
				dao.insert(TrackLogEntity(id = id, mangaId = mangaId, chapters = "Chapter $id",
					space = if (mangaId == privateManga.id) 1 else 0,
					chapterIds = id.toString(), createdAt = time, isUnread = unread))
			}
			insert(1L, normal.id, 1L, true)
			insert(2L, normal.id, 1L, true)
			for (id in 100L..120L) insert(id, normal.id, id, false)
			insert(3L, privateManga.id, 1L, true)
			insert(4L, privateManga.id, 2L, false)
			insert(5L, nsfw.id, 2L, true)

			val unreadOnly = setOf<ListFilterOption>(ListFilterOption.Macro.FEED_UNREAD)
			val safeUnread = unreadOnly + ListFilterOption.SFW
			suspend fun normalIds(limit: Int, filters: Set<ListFilterOption>) =
				dao.observeAll(limit, filters).first().map { it.trackLog.id }
			suspend fun privateIds(filters: Set<ListFilterOption>) =
				dao.observeAllPrivate(20, filters).first().map { it.trackLog.id }

			assertEquals((101L..120L).reversed().toList(), normalIds(20, emptySet()))
			assertEquals(listOf(5L, 2L, 1L), normalIds(20, unreadOnly))
			assertEquals(listOf(2L), normalIds(1, safeUnread))
			assertEquals(listOf(2L, 1L), normalIds(20, safeUnread))
			assertEquals(listOf(4L, 3L), privateIds(emptySet()))
			assertEquals(listOf(3L), privateIds(unreadOnly))
			assertEquals(24, dao.count())
			assertEquals(3, dao.observeUnreadCount().first())
			assertEquals(4, database.getTracksDao().findNewChapters(normal.id))
			assertNull(database.getHistoryDao().findIncludingDeleted(normal.id, 0))

			val undo = checkNotNull(database.updateFeedReadState(setOf(1L, 2L), read = true, FeedAction.Normal))
			assertTrue(normalIds(20, safeUnread).isEmpty())
			assertEquals(listOf(3L), privateIds(unreadOnly))
			assertEquals(0, database.getTracksDao().findNewChapters(normal.id))
			undo.reverse()
			assertEquals(listOf(2L, 1L), normalIds(20, safeUnread))
			assertEquals(4, database.getTracksDao().findNewChapters(normal.id))
			assertEquals(3, dao.observeUnreadCount().first())
			assertNull(database.getHistoryDao().findIncludingDeleted(normal.id, 0))
			assertEquals((101L..120L).reversed().toList(), normalIds(20, emptySet()))
		} finally {
			database.close()
		}
	}

	@Test
	fun chapterProgressDurabilityAcrossDatabaseReopen() {
		org.koitharu.kotatsu.details.data.ChapterProgressRuntimeTest()
			.lastPageForEachChapterSurvivesReopenAndCanMoveBackwards()
	}

	@Test
    fun chapterManualUnreadResetIsDurableAcrossQuickToggleAndCallerCancellation() {
        org.koitharu.kotatsu.details.data.ChapterProgressRuntimeTest()
            .manualUnreadClearsOnlyItsChapterAndRejectsDelayedReaderWrites()
    }

	@Test
	fun chapterProgressSchemaUpgradePreservesLegacyHistory() {
		ChapterProgressMigrationTest()
			.migrationAddsEmptyProgressTableWithoutTouchingExistingHistory()
	}

    @Test
    fun chapterSwipeBookmarkOwnershipAndOriginMigration() {
        BookmarkOriginMigrationTest().migrationPreservesLegacyRowsAsReaderOwned()
        org.koitharu.kotatsu.bookmarks.domain.ChapterSwipeBookmarkRuntimeTest()
            .swipeRemovalPreservesReaderBookmarksInSameChapter()
        org.koitharu.kotatsu.bookmarks.domain.ChapterSwipeBookmarkRuntimeTest()
            .samePageReaderBookmarkCannotBeHijacked()
        org.koitharu.kotatsu.bookmarks.domain.ChapterSwipeBookmarkRuntimeTest()
            .annotatingSwipeBookmarkPromotesItToReaderOwnership()
        org.koitharu.kotatsu.bookmarks.domain.ChapterSwipeBookmarkRuntimeTest()
            .backupRoundTripKeepsGestureOriginAndLegacyDefaultsToReader()
        org.koitharu.kotatsu.bookmarks.domain.ChapterSwipeBookmarkRuntimeTest()
            .simultaneousAddsCannotCreateTwoGestureBookmarks()
    }

	@Test
	fun openingNewestChapterDoesNotMarkOlderChaptersRead() {
		// Use a remote-source fixture: the LOCAL seed points to a relative path and is
		// intentionally rejected by the on-device LocalManga URL parser.
		val remote = remoteDetails()
		val chapters = (200..218).map { number ->
			SampleData.chapter.copy(
				source = remote.source,
				id = number.toLong(), number = number.toFloat(),
				url = "/chapter/$number", branch = null,
			)
		}
		val details = org.koitharu.kotatsu.details.data.MangaDetails(
			remote.copy(chapters = chapters),
		)
		val mapped = details.mapChapters(
			currentChapterId = 218L, newCount = 0, branch = null,
			bookmarks = emptyList(), isGrid = false, isDownloadedOnly = false,
		)
		assertEquals(19, mapped.size)
		assertEquals(1, mapped.count { !it.isUnread })
		assertTrue(mapped.all { it.chapter.id == 218L || it.isUnread })
		val older = mapped.first { it.chapter.id == 217L }
		val saved = org.koitharu.kotatsu.details.data.ChapterProgressEntity(
			mangaId = 123L, source = older.personalKey.source, url = older.personalKey.url,
			space = 0, page = 11, scroll = 0, totalPages = 38,
		)
		val updated = details.mapChapters(
			currentChapterId = 218L, newCount = 0, branch = null,
			bookmarks = emptyList(), isGrid = false, isDownloadedOnly = false,
			readOverrides = mapOf(218L to false),
			progressByKey = mapOf(older.personalKey to saved),
		)
		assertTrue(updated.first { it.chapter.id == 218L }.isUnread)
		assertTrue(updated.first { it.chapter.id == 200L }.isUnread)
		val persisted = updated.first { it.chapter.id == 217L }
		assertTrue(!persisted.isUnread)
		assertEquals(11, persisted.lastReadPage)
		assertEquals(38, persisted.lastReadTotalPages)

		// A manual unread must hide the saved label even before the async DAO reset commits,
		// including on the current History chapter that still has a live page number.
		val unread = details.mapChapters(
			currentChapterId = 218L, newCount = 0, branch = null,
			bookmarks = emptyList(), isGrid = false, isDownloadedOnly = false,
			readOverrides = mapOf(217L to false, 218L to false),
			progressByKey = mapOf(older.personalKey to saved),
			currentPage = 70,
		)
		assertTrue(unread.first { it.chapter.id == 217L }.isUnread)
		assertNull(unread.first { it.chapter.id == 217L }.lastReadPage)
		assertNull(unread.first { it.chapter.id == 217L }.lastReadTotalPages)
		assertNull(unread.first { it.chapter.id == 218L }.lastReadPage)

        // Quick-toggle unread -> read before cleanup must not reveal the old page.
        val quickRead = details.mapChapters(
            currentChapterId = 218L, newCount = 0, branch = null,
            bookmarks = emptyList(), isGrid = false, isDownloadedOnly = false,
            readOverrides = mapOf(218L to true),
            progressByKey = mapOf(older.personalKey to saved),
            currentPage = 70,
            pageResetPending = { id -> id == 218L },
        )
        assertTrue(!quickRead.first { it.chapter.id == 218L }.isUnread)
        assertNull(quickRead.first { it.chapter.id == 218L }.lastReadPage)
	}

	@Test
	fun novelChapterStatusAndPageLabelsRetainLegacyBehaviour() {
		val novelSource = org.koitharu.kotatsu.core.model.MissingMangaSource("LN_REGRESSION")
		val novelChapters = (200..218).map { number ->
			SampleData.chapter.copy(
				id = number.toLong(), number = number.toFloat(),
				source = novelSource, url = "/novel/$number", branch = null,
			)
		}
		val novel = org.koitharu.kotatsu.details.data.MangaDetails(
			remoteDetails().copy(source = novelSource, chapters = novelChapters),
		)
		val rows = novel.mapChapters(
			currentChapterId = 210L, newCount = 0, branch = null,
			bookmarks = emptyList(), isGrid = false, isDownloadedOnly = false,
			currentPage = 256,
		)
		assertEquals(19, rows.size)
		assertEquals(11, rows.count { !it.isUnread }) // original novel order semantics
		assertTrue(rows.first { it.chapter.id == 211L }.isUnread)
		assertNull(rows.first { it.chapter.id == 210L }.lastReadPage) // never use EPUB offsets as manga pages

		// Novel 'new chapter' flag still follows existing history-position semantics,
		// not the new manga visited-state/manual-override projection.
		val withManualRead = novel.mapChapters(
			currentChapterId = 210L, newCount = 4, branch = null,
			bookmarks = emptyList(), isGrid = false, isDownloadedOnly = false,
			readOverrides = mapOf(218L to true),
		)
		assertTrue(withManualRead.first { it.chapter.id == 218L }.isNew)
	}

	@Test
	fun favouriteCoverStatusesCompactAndRecycle() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			org.koitharu.kotatsu.list.ui.FavouriteCoverOverlayRuntimeChecks.compactStatusesAndRecycle(context)
		}
	}

	@Test
	fun favouriteCoverResizesWithoutCollisionsOrChangingCardHeight() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			org.koitharu.kotatsu.list.ui.FavouriteCoverOverlayRuntimeChecks.sizeChangesStayInsideCover(context)
		}
	}

	@Test
	fun adaptiveCoverOverlayRespectsCompactGridCoverageAndCollision() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			org.koitharu.kotatsu.list.ui.FavouriteCoverOverlayRuntimeChecks.compactGridCoverageAndCollision(context)
		}
	}

	@Test
	fun modernCoverProjectsOnlyHostAuthorizedState() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			org.koitharu.kotatsu.list.ui.ModernCoverRuntimeChecks.projectionAndRecycling(context)
			org.koitharu.kotatsu.list.ui.ModernCoverRuntimeChecks.counterCompactionAndThemes(context)
		}
	}

	@Test
	fun favouritesBorderPickerPersistsOnlyAppliedStyles() {
		org.koitharu.kotatsu.settings.appearance.checkFavouritesBorderPicker(context)
	}

	@Test
	fun modernCoverAdapterSeparatesBorderAndUsesModernProgress() {
		// HiltTestApplication omits BaseApp's background warm-up; use the existing fixture pattern.
		imageLoaderProvider.get()
		// The real card inflates a Hilt-injected CoverImageView, so it needs an EntryPoint Activity.
		androidx.test.core.app.ActivityScenario.launch(
			org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity::class.java,
		).use { scenario ->
			scenario.onActivity { activity ->
				org.koitharu.kotatsu.list.ui.ModernCoverRuntimeChecks.actualAdapterGatingAndProgress(activity)
			}
		}
	}

	@Before
	fun setUp() {
		hiltRule.inject()
		context.deleteDatabase(DB_NAME)
		context.deleteDatabase(MIGRATION_DB_NAME)
	}

	@After
	fun tearDown() {
		context.deleteDatabase(DB_NAME)
		context.deleteDatabase(MIGRATION_DB_NAME)
	}

	@Test
    fun savedManualReadOverrideIsVisibleWhenDetailsViewModelIsRecreated() = withChapterSortOptions {
        // The chapter has no visit record; the read state must come from persisted preferences,
        // not the default mapper or a new SharedPreferences change callback.
        val chapterId = requireNotNull(SampleData.mangaDetails.chapters).first().id
        settings.setChapterReadOverride(906L, chapterId, true)
        val vm = create()
        assertEquals(true, settings.getChapterReadOverrides(906L)[chapterId])
        // This fixture defaults to unreadOnly=true; a read chapter is deliberately
        // excluded by that filter, so disable it before asserting restored read state.
        onMain { vm.chapterListOptions.value = vm.chapterListOptions.value.copy(unreadOnly = false) }
        withTimeout(5_000L) {
            vm.chapters.first { rows -> rows.any { it.chapter.id == chapterId && !it.isUnread } }
        }
    }

	@Test
	fun activeChapterSortModePersistsBothDirections() = withChapterSortOptions {
		val vm = create()
		for (mode in ChapterSortMode.entries) {
			onMain {
				vm.chapterListOptions.value = vm.chapterListOptions.value.copy(sortMode = mode, descending = false)
				settings.isChaptersReverse = false
			}
			val initial = vm.chapterListOptions.value
			for (descending in listOf(true, false)) {
				onMain { vm.setChapterSortMode(mode) }
				assertEquals(initial.copy(descending = descending), vm.chapterListOptions.value)
				assertEquals(descending, settings.isChaptersReverse)
			}
		}
	}

	@Test
	fun changingChapterSortModeKeepsDirectionAndExplicitDefaults() = withChapterSortOptions {
		val vm = create()
		val initial = vm.chapterListOptions.value
		onMain { vm.setChapterSortMode(ChapterSortMode.NUMBER) }
		assertEquals(initial.copy(sortMode = ChapterSortMode.NUMBER), vm.chapterListOptions.value)
		assertEquals(false, settings.isChaptersReverse)
		assertEquals(initial, restoredDefault())
	}

	@Test
	fun changingChapterSortModeDoesNotWriteAStaleDirectionOverTheSharedPreference() = withChapterSortOptions {
		val vm = create()
		// Another consumer changed the live preference after this screen initialized.
		onMain { settings.isChaptersReverse = true }
		onMain { vm.setChapterSortMode(ChapterSortMode.NUMBER) }
		assertEquals(ChapterSortMode.NUMBER, vm.chapterListOptions.value.sortMode)
		assertEquals(false, vm.chapterListOptions.value.descending)
		assertEquals(true, settings.isChaptersReverse)
	}

	@Test
	fun explicitChapterDirectionTogglePersistsWithoutAMenuWriter() = withChapterSortOptions {
		val vm = create()
		val initial = vm.chapterListOptions.value
		for (descending in listOf(true, false)) {
			onMain { vm.toggleChapterSortDirection() }
			assertEquals(initial.copy(descending = descending), vm.chapterListOptions.value)
			assertEquals(descending, settings.isChaptersReverse)
			assertEquals(initial.copy(descending = descending), restoredDefault())
		}
	}

	@Test
	fun chapterDirectionSurvivesViewModelSettingsAndStoreRecreation() = withChapterSortOptions {
		val first = create()
		val initial = first.chapterListOptions.value
		onMain { first.setChapterSortMode(initial.sortMode) }
		clearViewModels()
		assertEquals(initial.copy(descending = true), create().chapterListOptions.value)
		for (space in FavouriteSpace.entries) {
			for (novel in listOf(false, true)) {
				assertEquals(true, store.getDefault(space, novel).descending)
			}
		}
	}

	@Test
	fun sortModeStillRequiresSetAsDefaultWhileDirectionRemainsLive() = withChapterSortOptions {
		val vm = create()
		val initial = vm.chapterListOptions.value
		onMain {
			vm.setChapterSortMode(ChapterSortMode.NUMBER)
			vm.toggleChapterSortDirection()
		}
		assertEquals(initial.copy(descending = true), restoredDefault())
		onMain { vm.saveChapterOptionsAsDefault() }
		val saved = initial.copy(sortMode = ChapterSortMode.NUMBER, descending = true)
		assertEquals(saved, restoredDefault())
		onMain {
			vm.setChapterSortMode(ChapterSortMode.UPLOAD_DATE)
			vm.toggleChapterSortDirection()
			vm.resetChapterOptions()
		}
		assertEquals(saved.copy(descending = false), vm.chapterListOptions.value)
		clearViewModels()
		assertEquals(saved.copy(descending = false), create().chapterListOptions.value)
	}

	@Test
	fun readerStyleConsumerSharesDirectionWithoutInheritingDetailsDefaults() = withChapterSortOptions {
		val details = create()
		onMain { details.toggleChapterSortDirection() }
		val reader = create(detailsDefaults = false)
		assertEquals(org.koitharu.kotatsu.details.ui.pager.ChapterListOptions(descending = true), reader.chapterListOptions.value)
		onMain { reader.toggleChapterSortDirection() }
		assertEquals(false, settings.isChaptersReverse)
		onMain { details.resetChapterOptions() }
		assertEquals(false, details.chapterListOptions.value.descending)
		assertEquals(restoredDefault(), details.chapterListOptions.value)
	}

	private fun withChapterSortOptions(block: suspend ChapterSortDirectionTestFixture.Session.() -> Unit) = runBlocking {
		// The injected scheduler uses WorkManager, which HiltTestApplication does not initialize.
		runCatching { androidx.work.WorkManager.getInstance(context) }.getOrElse {
			androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
		}
		chapterSortFixture.get().withIsolatedPreferences(block)
	}

	@Test
	fun schema48AddsEmptyPersonalMetadataAndPreservesExistingData() = runTest {
		val association = org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity(
			org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService.MANGAUPDATES.id,
			531, 901L, 9876543210123L, "Reading", 60, "Existing tracker comment", 8f,
		)
		fun fields(row: org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity) = listOf(
			row.scrobbler, row.id, row.mangaId, row.targetId, row.status, row.chapter, row.comment, row.rating,
		)
		val current = Room.databaseBuilder(context, MangaDatabase::class.java, MIGRATION_DB_NAME).build()
		try {
			current.getMangaDao().upsert(SampleData.mangaDetails.copy(id = 901L).toEntity())
			current.getHistoryDao().upsert(compatibilityHistory())
			current.getScrobblingDao().upsert(association)
		} finally { current.close() }
		android.database.sqlite.SQLiteDatabase.openDatabase(
			context.getDatabasePath(MIGRATION_DB_NAME).absolutePath, null,
			android.database.sqlite.SQLiteDatabase.OPEN_READWRITE,
		).use { old ->
			old.execSQL("DROP TABLE chapter_personal")
            // This fixture starts at the current schema; remove v52-only state before
            // declaring it a v48 database, so real 51->52 migration runs exactly once.
            old.execSQL("ALTER TABLE manga DROP COLUMN simple_migration_preserved")
            old.execSQL("ALTER TABLE manga DROP COLUMN preserved_to_manga_id")
            old.execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_enabled")
            old.execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_red")
            old.execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_green")
            old.execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_blue")
            old.execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_alpha")
            old.execSQL("ALTER TABLE preferences DROP COLUMN cf_custom_mode")
            // This downgraded fixture predates v55, when bookmark ownership was introduced.
            old.execSQL("ALTER TABLE bookmarks DROP COLUMN origin")
			old.execSQL("DROP TABLE room_master_table")
			old.version = 48
		}
		val migrated = Room.databaseBuilder(context, MangaDatabase::class.java, MIGRATION_DB_NAME)
			.addMigrations(*getDatabaseMigrations(context)).build()
		try {
			assertEquals(compatibilityHistory(), migrated.getHistoryDao().find(901L, 0))
			assertNotNull(migrated.getMangaDao().find(901L))
            assertNull(migrated.getMangaDao().preservedDestination(901L))
			assertEquals(fields(association), fields(checkNotNull(migrated.getScrobblingDao().find(association.scrobbler, 901L))))
			assertTrue(migrated.getChapterPersonalDao().findAll(listOf(901L)).isEmpty())
			val repository = org.koitharu.kotatsu.details.data.ChapterPersonalRepository(migrated)
			val manga = SampleData.mangaDetails.copy(id = 901L)
			val key = org.koitharu.kotatsu.details.data.ChapterPersonalKey.of(SampleData.chapter)
			repository.set(manga, key, 5, "Peak chapter", BookmarkAccess.normal, ratingsAllowed = true)
			assertEquals(5, repository.get(manga.id, key, BookmarkAccess.normal, ratingsAllowed = true).rating)
		} finally { migrated.close() }
		val reopened = Room.databaseBuilder(context, MangaDatabase::class.java, MIGRATION_DB_NAME).build()
		try {
			assertEquals(DATABASE_VERSION, reopened.openHelper.writableDatabase.version)
            assertNull(reopened.getMangaDao().preservedDestination(901L))
			assertEquals("Peak chapter", reopened.getChapterPersonalDao().findAll(listOf(901L)).single().note)
			assertEquals(fields(association), fields(checkNotNull(reopened.getScrobblingDao().find(association.scrobbler, 901L))))
		} finally { reopened.close() }
	}

	@Test
	fun personalMetadataSurvivesReplacementGcAndReopenThenEditsAndClearsWithoutDuplicates() = runTest {
		val manga = SampleData.mangaDetails.copy(id = 902L)
		val a = org.koitharu.kotatsu.details.data.ChapterPersonalKey.of(SampleData.chapter)
		val b = a.copy(url = a.url + "-other")
		val otherSource = a.copy(source = "OTHER_SOURCE")
		withDatabase { db ->
			val repository = org.koitharu.kotatsu.details.data.ChapterPersonalRepository(db)
			repository.set(manga, a, 5, "Peak chapter", BookmarkAccess.normal, ratingsAllowed = true)
			db.getChaptersDao().replaceAll(manga.id, checkNotNull(manga.chapters).reversed().withIndex().toEntities(manga.id))
			db.getChaptersDao().gc(listOf(manga.id))
			db.getMangaDao().cleanup(emptySet())
			assertNotNull(db.getMangaDao().find(manga.id))
			assertTrue(db.getChaptersDao().findAll(manga.id).isEmpty())
			assertTrue(repository.get(manga.id, b, BookmarkAccess.normal).isEmpty)
			assertTrue(repository.get(manga.id, otherSource, BookmarkAccess.normal).isEmpty)
			assertTrue(repository.get(903L, a, BookmarkAccess.normal).isEmpty)
			repository.set(manga.copy(id = 903L), a, 1, "Other manga", BookmarkAccess.normal, ratingsAllowed = true)
			assertEquals(5, repository.get(manga.id, a, BookmarkAccess.normal, ratingsAllowed = true).rating)
		}
		withDatabase { db ->
			val repository = org.koitharu.kotatsu.details.data.ChapterPersonalRepository(db)
			assertEquals(ChapterPersonalMetadata(5, "Peak chapter"), repository.get(manga.id, a, BookmarkAccess.normal, ratingsAllowed = true))
			repository.set(manga, a, 4, "Edited", BookmarkAccess.normal, ratingsAllowed = true)
			assertEquals(ChapterPersonalMetadata(4, "Edited"), repository.get(manga.id, a, BookmarkAccess.normal, ratingsAllowed = true))
			assertEquals(1, db.getChapterPersonalDao().findAll(listOf(manga.id)).size)
			repository.set(manga, a, 4, "   ", BookmarkAccess.normal, ratingsAllowed = true)
			assertEquals(ChapterPersonalMetadata(4), repository.get(manga.id, a, BookmarkAccess.normal, ratingsAllowed = true))
			repository.set(manga, a, null, "Note only", BookmarkAccess.normal, ratingsAllowed = true)
			assertEquals(org.koitharu.kotatsu.details.data.ChapterPersonalMetadata(note = "Note only"), repository.get(manga.id, a, BookmarkAccess.normal))
			repository.set(manga, a, null, "", BookmarkAccess.normal)
			assertTrue(repository.get(manga.id, a, BookmarkAccess.normal).isEmpty)
			assertTrue(db.getChapterPersonalDao().findAll(listOf(manga.id)).isEmpty())
			assertTrue(repository.get(manga.id, b, BookmarkAccess.normal).isEmpty)
		}
	}

	@Test
	fun sameChapterKeepsNotesAndRatingsSeparateAcrossLockAndReplay() = runTest {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val context = instrumentation.targetContext
		val db = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		lateinit var session: PrivateFavouritesSession
		instrumentation.runOnMainSync {
			session = PrivateFavouritesSession(PrivateFavouritesSecurityStore(context))
			session.onStart(ProcessLifecycleOwner.get())
			session.unlock()
		}
		try {
			val repository = org.koitharu.kotatsu.details.data.ChapterPersonalRepository(db)
			val dao = db.getReadingNotesDao()
			val normal = BookmarkAccess.normal
			val vault = BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
			val manga = SampleData.mangaDetails
			val key = org.koitharu.kotatsu.details.data.ChapterPersonalKey.of(SampleData.chapter)
			val secret = "أهلاً 🌱\nOnly in Private".repeat(30)
			val normalWrite = async(Dispatchers.IO) { repository.set(manga, key, 4, "Normal note", normal, ratingsAllowed = true) }
			val privateWrite = async(Dispatchers.IO) { repository.set(manga, key, 5, secret, vault, ratingsAllowed = true) }
			normalWrite.await()
			privateWrite.await()
			assertEquals(ChapterPersonalMetadata(4, "Normal note"), repository.observe(manga.id, normal, ratingsAllowed = true).first()[key])
			assertEquals(ChapterPersonalMetadata(rating = 4), repository.observe(manga.id, normal, notesAllowed = false, ratingsAllowed = true).first()[key])
			repository.set(manga, key, 3, null, normal, notesAllowed = false, ratingsAllowed = true)
			assertEquals(ChapterPersonalMetadata(3, "Normal note"), repository.get(manga.id, key, normal, ratingsAllowed = true))
			repository.set(manga, key, 4, null, normal, notesAllowed = false, ratingsAllowed = true)
			assertEquals(ChapterPersonalMetadata(5, secret), repository.observe(manga.id, vault, ratingsAllowed = true).first()[key])
			assertEquals("Normal note", db.getChapterPersonalDao().findAll(listOf(manga.id)).single().note)
			assertEquals(1, dao.count(1))
			val archived = dao.list(1, 1, 0).single()
			assertTrue(archived.createdAt > 0)
			assertEquals("Normal note", dao.list(0, 1, 0).single().text)
			repository.set(manga, key, null, null, vault, ratingChanged = false)
			dao.restore(archived)
			assertNull(repository.get(manga.id, key, vault).note)
			assertEquals("Normal note", repository.get(manga.id, key, normal).note)
			val target = manga.copy(id = manga.id + 8000, chapters = manga.chapters)
			dao.edit(manga.id, "", "", 0, "Normal title")
			dao.edit(manga.id, "", "", 1, "Private title")
			dao.edit(manga.id, key.source, key.url, 1, secret)
			val source = manga.copy(chapters = listOf(SampleData.chapter))
			val destination = target.copy(chapters = source.chapters)
			val failed = runCatching {
				db.withTransaction {
					db.moveScopedNotes(source, destination, emptyMap(), vault)
				}
			}
			assertTrue(failed.isFailure)
			assertNull(dao.find(target.id, "", "", 1))
			assertEquals("Private title", dao.find(manga.id, "", "", 1)?.text)
			db.withTransaction {
				db.moveScopedNotes(source, destination, mapOf(SampleData.chapter.id to SampleData.chapter.id), vault)
			}
			assertEquals("Normal title", dao.find(manga.id, "", "", 0)?.text)
			assertEquals("Private title", dao.find(target.id, "", "", 1)?.text)
			assertEquals(secret, dao.find(target.id, key.source, key.url, 1)?.text)
			instrumentation.runOnMainSync { session.onStop(ProcessLifecycleOwner.get()) }
			assertTrue(runCatching { repository.set(manga, key, 1, null, vault, ratingsAllowed = true) }.isFailure)
			instrumentation.runOnMainSync { session.onStart(ProcessLifecycleOwner.get()) }
			assertEquals(5, repository.get(manga.id, key, BookmarkAccess.open(FavouriteSpace.PRIVATE, session), ratingsAllowed = true).rating)
			session.lock()
			session.unlock()
			assertTrue(runCatching { repository.set(manga, key, 1, "old draft", vault, ratingsAllowed = true) }.isFailure)
			assertTrue(repository.observe(manga.id, vault).first().isEmpty())
			assertEquals(ChapterPersonalMetadata(4, "Normal note"), repository.get(manga.id, key, normal, ratingsAllowed = true))
		} finally {
			instrumentation.runOnMainSync { ProcessLifecycleOwner.get().lifecycle.removeObserver(session) }
			db.close()
		}
	}

	@Test
	fun noteSearchUsesObservedCurrentTitleMetadataAndPreservesTheExistingSubsetAndOrder() = runBlocking {
		withDatabase { db ->
			val repository = org.koitharu.kotatsu.details.data.ChapterPersonalRepository(db)
			val manga = SampleData.mangaDetails.copy(id = 904L)
			val chapters = (1L..3L).map { id -> SampleData.chapter.copy(id = id, url = "/chapter/$id", title = "Source title $id") }
			val keys = chapters.map { org.koitharu.kotatsu.details.data.ChapterPersonalKey.of(it) }
			repository.set(manga, keys[0], 4, "Hama vs manusia sangat menarik", BookmarkAccess.normal, ratingsAllowed = true)
			repository.set(manga, keys[1], null, "Pertemuan dengan karakter baru", BookmarkAccess.normal)
			// The same chapter locator on another title must not supply a matching note here.
			repository.set(manga.copy(id = 905L), keys[1], 5, "HAMA from another title", BookmarkAccess.normal)
			val observed = withTimeout(5000L) { repository.observe(manga.id, BookmarkAccess.normal, ratingsAllowed = true).first() }
			val rows = chapters.mapIndexed { index, chapter -> ChapterListItem(
				chapter, flags = ChapterListItem.FLAG_UNREAD, personalKey = keys[index],
				personalMetadata = observed[keys[index]] ?: ChapterPersonalMetadata(),
			) }.reversed()
			val matches = rows.filterChapterSearch("unrelated chapter query", "AMA")
			assertEquals(listOf(1L), matches.map { it.chapter.id })
			assertTrue(matches.single() === rows.last())
			assertEquals(ChapterPersonalMetadata(4, "Hama vs manusia sangat menarik"), matches.single().personalMetadata)
			assertEquals("Source title 1", matches.single().chapter.title)
			assertTrue(rows.filterChapterSearch("", "never mentioned").isEmpty())
			assertTrue(rows === rows.filterChapterSearch("", " \t "))
			assertTrue(rows.dropLast(1).filterChapterSearch("", "hama").isEmpty())
			assertEquals(observed, withTimeout(5000L) { repository.observe(manga.id, BookmarkAccess.normal, ratingsAllowed = true).first() })
		}
	}

	@Test
	fun chapterPersonalIdentityUsesSourceLocatorWhenDownloadedObjectReplacesRemote() {
		val source = remoteDetails()
		val remote = requireNotNull(source.chapters)[2]
		val local = remote.copy(source = LocalMangaSource, url = "file:///download/chapter.cbz")
		val details = org.koitharu.kotatsu.details.data.MangaDetails(source.copy(chapters = listOf(remote))).copy(
			localManga = LocalManga(source.copy(source = LocalMangaSource, url = "file:///download/manga", chapters = listOf(local))),
		)
		val rows = details.mapChapters(0, 0, remote.branch, emptyList(), false, false)
		assertEquals(1, rows.size)
		assertEquals(local, rows.single().chapter)
		assertEquals(org.koitharu.kotatsu.details.data.ChapterPersonalKey.of(remote), rows.single().personalKey)
	}

	@Test
	fun chapterGridUsesStructuredNumbersAndSafeLocalizedFallbacks() {
		fun label(number: Float, title: String?) = org.koitharu.kotatsu.details.ui.model.ChapterListItem(
			SampleData.chapter.copy(number = number, title = title), flags = 0,
		).getGridTitle(context.resources)
		assertEquals("1", label(1f, "CH"))
		assertEquals("12.5", label(12.5f, "CH"))
		assertEquals("Extra", label(0f, "Extra"))
		val fallback = context.getString(org.koitharu.kotatsu.R.string.unnamed_chapter)
		assertEquals(fallback, label(0f, null))
		assertEquals(fallback, label(Float.POSITIVE_INFINITY, null))
		assertEquals(fallback, label(Float.NaN, " "))
		assertEquals("Special", label(Float.POSITIVE_INFINITY, "Special"))
	}

	@Test
	fun personalIndicatorsRecycleInActualListAndGridRowsWithoutChangingSourceTextOrControls() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			val themed = android.view.ContextThemeWrapper(context, org.koitharu.kotatsu.R.style.Theme_Kotatsu)
			for (grid in listOf(false, true)) {
				val source = requireNotNull(remoteDetails().chapters)[2].copy(title = "One Piece Chapter 1", number = 1f, uploadDate = 0)
				val states = listOf(ChapterPersonalMetadata(), ChapterPersonalMetadata(note = "Note only"),
					ChapterPersonalMetadata(3), ChapterPersonalMetadata(5, "Peak"), ChapterPersonalMetadata())
				val rows = states.mapIndexed { index, metadata -> ChapterListItem(
					source.copy(id = index + 1L),
					flags = (ChapterListItem.FLAG_UNREAD.toInt() or if (grid) ChapterListItem.FLAG_GRID.toInt() else 0).toByte(),
					personalMetadata = metadata,
				) }
				var downloaded: ChapterListItem? = null
				var personal: ChapterListItem? = null
				var viewedNote: ChapterListItem? = null
				val adapter = org.koitharu.kotatsu.details.ui.adapter.ChaptersAdapter(
					org.koitharu.kotatsu.core.ui.list.OnListItemClickListener { _, _ -> },
					onDownloadClick = { downloaded = it }, onDeleteClick = {},
					onPersonalClick = { personal = it }, onNoteClick = { viewedNote = it },
				)
				val localRow = rows.last().copy(chapter = source.copy(source = LocalMangaSource, url = "file:///download/chapter.cbz"))
				// The initial list commits synchronously. Keep Local in that snapshot so the
				// main-thread recycling loop does not race a later AsyncListDiffer submission.
				adapter.items = if (grid) rows else rows + localRow
				// RecyclerView's public wrappers initialize the holder's view type and position.
				val holder = adapter.createViewHolder(android.widget.FrameLayout(themed), adapter.getItemViewType(0))
				for (position in rows.indices) {
					adapter.bindViewHolder(holder, position)
					val view = holder.itemView
					val metadata = rows[position].personalMetadata
					val note = view.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.imageView_personal_note)
					val number = view.findViewById<android.widget.TextView>(org.koitharu.kotatsu.R.id.textView_personal_rating)
					val star = view.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.imageView_personal_star)
					assertEquals(metadata.note != null, note.visibility == android.view.View.VISIBLE)
					assertEquals(metadata.rating != null, number.visibility == android.view.View.VISIBLE)
					assertEquals(metadata.rating?.toString().orEmpty(), number.text.toString())
					assertEquals(metadata.rating != null, star.isActivated)
					assertEquals(android.view.View.VISIBLE, star.visibility)
					personal = null
					viewedNote = null
					assertTrue(view.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.imageView_personal).performClick())
					assertSame(rows[position], personal)
					assertNull(viewedNote)
					if (metadata.note != null) {
						personal = null
						assertTrue(note.performClick())
						assertSame(rows[position], viewedNote)
						assertNull(personal)
					}
					val title = view.findViewById<android.widget.TextView>(org.koitharu.kotatsu.R.id.textView_title)
					assertEquals(if (grid) rows[position].getGridTitle(themed.resources) else rows[position].getTitle(themed.resources), title.text.toString())
					if (!grid) {
						assertEquals(rows[position].description.orEmpty(), view.findViewById<android.widget.TextView>(org.koitharu.kotatsu.R.id.textView_description).text.toString())
						view.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.imageButton_download).performClick()
						assertEquals(rows[position], downloaded)
					}
					// Reuse the same holder across narrow/wide/narrow cells as well as metadata states.
					for (widthDp in if (grid) listOf(80, 140, 80) else listOf(240)) {
						val density = themed.resources.displayMetrics.density
						val width = (widthDp * density).toInt()
						view.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
							android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
						view.layout(0, 0, width, view.measuredHeight)
						val indicators = view.findViewById<android.view.ViewGroup>(org.koitharu.kotatsu.R.id.imageView_personal)
						assertTrue(indicators.measuredWidth <= width - (12 * density).toInt())
						assertTrue(indicators.right <= width)
						for (target in listOf(note, star).filter { it.visibility == android.view.View.VISIBLE }) {
							assertTrue(target.measuredWidth >= (48 * density).toInt())
							assertTrue(target.measuredHeight >= (48 * density).toInt())
							val bounds = android.graphics.Rect(0, 0, target.width, target.height)
							indicators.offsetDescendantRectToMyCoords(target, bounds)
							assertTrue(bounds.left >= 0 && bounds.right <= indicators.width)
							assertTrue(bounds.top >= 0 && bounds.bottom <= indicators.height)
						}
						if (grid) {
							assertTrue(indicators.top >= title.bottom)
							assertTrue(indicators.bottom <= (indicators.parent as android.view.View).height)
							if (metadata.note != null) {
								val noteBounds = android.graphics.Rect(0, 0, note.width, note.height)
								val starBounds = android.graphics.Rect(0, 0, star.width, star.height)
								indicators.offsetDescendantRectToMyCoords(note, noteBounds)
								indicators.offsetDescendantRectToMyCoords(star, starBounds)
								assertTrue(!android.graphics.Rect.intersects(noteBounds, starBounds))
								if (widthDp == 80) assertTrue(noteBounds.bottom <= starBounds.top)
								else assertEquals(noteBounds.top, starBounds.top)
							}
						}
					}
				}
				if (!grid) {
					adapter.bindViewHolder(holder, rows.size)
					downloaded = null
					val download = holder.itemView.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.imageButton_download)
					assertTrue(!localRow.canDownload)
					assertEquals(android.view.View.GONE, download.visibility)
					download.performClick()
					assertNull(downloaded)
				}
			}
		}
	}

	@Test
	fun actualDetailsPersonalControlsAndNoteSearchKeepIntegerRatingEditorAndChapterActions() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		// HiltTestApplication skips the app's background initialization. Prepare the activity's
		// image loader here so its HTTP client is not first constructed during main-thread injection.
		imageLoaderProvider.get()
		runCatching { androidx.work.WorkManager.getInstance(context) }.getOrElse {
			androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build())
		}
		val activity = instrumentation.startActivitySync(Intent(context, org.koitharu.kotatsu.stats.ui.StatsActivity::class.java)
			.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as org.koitharu.kotatsu.stats.ui.StatsActivity
		val compose = activity.findViewById<ComposeView>(org.koitharu.kotatsu.R.id.composeView)
		val metadata = mutableStateOf(ChapterPersonalMetadata())
		val palette = mutableStateOf(org.koitharu.kotatsu.core.prefs.MiyorareThemePreset.CUSTOM to false)
		val editing = mutableStateOf(false)
		val query = mutableStateOf("")
		var downloads = 0
		var reads = 0
		var exits = 0
		val source = requireNotNull(remoteDetails().chapters)[2].copy(title = "One Piece Chapter 1", number = 1f, uploadDate = 0)
		try {
			instrumentation.runOnMainSync {
				compose.setContent {
					val (preset, dark) = palette.value
					val colors = org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors(
						org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource.MATCH_THEME, preset, "#D62232",
						darkTheme = dark, amoled = false, effectLevel = org.koitharu.kotatsu.core.prefs.VisualEffectLevel.LIGHT,
					).colorScheme
					MaterialTheme(colorScheme = colors) {
						val item = ChapterListItem(source, ChapterListItem.FLAG_UNREAD, personalMetadata = metadata.value, ratingsAllowed = true)
						Column {
							InlineChapterCard(item, org.koitharu.kotatsu.core.prefs.VisualEffectLevel.LIGHT, colors.primary,
								onClick = { reads++ }, onDownloadClick = { downloads++ }, onManageClick = {}, onPersonalClick = { editing.value = true }, onNoteClick = {})
							ChapterNoteSearch(query.value, { query.value = it }, { exits++ })
						}
						if (editing.value) ChapterPersonalEditor(
							item = item,
							saving = false,
							privateSpace = false,
							notesAllowed = true,
							ratingsAllowed = true,
							onDismiss = { editing.value = false },
							onSave = { rating, note ->
								metadata.value = ChapterPersonalMetadata.normalized(rating, note)
								editing.value = false
							},
						)
					}
				}
			}
			fun nodes() = detailsComposeNodes(compose)
			val hasNote = context.getString(org.koitharu.kotatsu.R.string.chapter_personal_view_note)
			val states = listOf(ChapterPersonalMetadata(), ChapterPersonalMetadata(note = "Note")) +
				(1..5).flatMap { listOf(ChapterPersonalMetadata(it), ChapterPersonalMetadata(it, "Peak")) } + ChapterPersonalMetadata()
			for (theme in listOf(
				org.koitharu.kotatsu.core.prefs.MiyorareThemePreset.CUSTOM to false,
				org.koitharu.kotatsu.core.prefs.MiyorareThemePreset.EMERALD to false,
				org.koitharu.kotatsu.core.prefs.MiyorareThemePreset.EMERALD to true,
			)) {
				instrumentation.runOnMainSync { palette.value = theme }
				waitForDetailsCompose(compose) { tree ->
					tree.any { it.config.getOrNull(SemanticsProperties.Selected) == false }
				}
			}
			for (state in states) {
				instrumentation.runOnMainSync { metadata.value = state }
				waitForDetailsCompose(compose) { tree ->
					tree.any { it.config.getOrNull(SemanticsProperties.Selected) == (state.rating != null) } &&
						tree.any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(hasNote) == true } == (state.note != null) &&
						tree.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
							.filter { it in (1..5).map(Int::toString) } == state.rating?.let { listOf(it.toString()) }.orEmpty()
				}
				instrumentation.runOnMainSync {
					val tree = nodes()
					val numbers = tree.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }.filter { it in (1..5).map(Int::toString) }
					assertEquals(state.rating?.let { listOf(it.toString()) }.orEmpty(), numbers)
					assertTrue(tree.any { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == source.title } == true })
					if (state.rating != null) {
						val number = tree.single { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == state.rating.toString() } == true }
						val star = tree.single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(context.getString(org.koitharu.kotatsu.R.string.chapter_personal_edit)) == true }
						fun ratingControl(node: SemanticsNode) = generateSequence(node) { it.parent }
							.first { it.config.getOrNull(SemanticsProperties.Selected) != null }
						assertEquals(ratingControl(star).id, ratingControl(number).id)
						val gap = star.boundsInRoot.left - number.boundsInRoot.right
						assertTrue(gap >= 0 && gap <= 3 * context.resources.displayMetrics.density)
						if (state.note != null) {
							val note = tree.single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(hasNote) == true }
							assertTrue(number.boundsInRoot.left - note.boundsInRoot.right > gap)
						}
					}
				}
			}
			instrumentation.runOnMainSync {
				val tree = nodes()
				tree.first { it.config.getOrNull(SemanticsProperties.Selected) != null }.config[SemanticsActions.OnClick].action!!.invoke()
				tree.first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(context.getString(org.koitharu.kotatsu.R.string.download)) == true }
					.let { (it.config.getOrNull(SemanticsActions.OnClick) ?: it.parent!!.config[SemanticsActions.OnClick]).action!!.invoke() }
				tree.first { it.config.getOrNull(SemanticsActions.OnClick) != null && it.config.getOrNull(SemanticsProperties.Role) == null && it.config.getOrNull(SemanticsProperties.Selected) == null }
					.config[SemanticsActions.OnClick].action!!.invoke()
			}
			assertEquals(1, downloads)
			assertEquals(1, reads)
			assertTrue(editing.value)
			// Dismiss restores the same row; the editor and repository semantics are unchanged.
			instrumentation.runOnMainSync { editing.value = false }
			waitForDetailsCompose(compose) { it.any { node -> node.config.getOrNull(SemanticsActions.SetText) != null } }
			instrumentation.runOnMainSync {
				nodes().first { it.config.getOrNull(SemanticsActions.SetText) != null }.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("HaMa"))
			}
			waitForDetailsCompose(compose) { query.value == "HaMa" }
			instrumentation.runOnMainSync {
				nodes().first { it.config.getOrNull(SemanticsActions.SetText) != null }.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(""))
				nodes().first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(context.getString(org.koitharu.kotatsu.R.string.chapter_search_notes_exit)) == true }
					.let { (it.config.getOrNull(SemanticsActions.OnClick) ?: it.parent!!.config[SemanticsActions.OnClick]).action!!.invoke() }
			}
			assertEquals("", query.value)
			assertEquals(1, exits)
		} finally {
			instrumentation.runOnMainSync { compose.disposeComposition(); activity.finish() }
		}
	}

	private fun detailsComposeNodes(view: ComposeView): List<SemanticsNode> {
		val ownerView = view.getChildAt(0) ?: return emptyList()
		val owner = ownerView.javaClass.getMethod("getSemanticsOwner").invoke(ownerView) as SemanticsOwner
		fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
		return walk(owner.unmergedRootSemanticsNode)
	}

	private fun waitForDetailsCompose(view: ComposeView, predicate: (List<SemanticsNode>) -> Boolean) {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val deadline = SystemClock.uptimeMillis() + 5000L
		while (SystemClock.uptimeMillis() < deadline) {
			var ready = false
			instrumentation.runOnMainSync { ready = predicate(detailsComposeNodes(view)) }
			if (ready) return
			SystemClock.sleep(20)
		}
		error("Details Compose state did not settle")
	}

	@Test
	fun statusRibbonFitsNarrowCardsAndClearsRecycledPresentation() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			val themed = android.view.ContextThemeWrapper(context, org.koitharu.kotatsu.R.style.Theme_Kotatsu)
			val view = themed.resources.getLayout(org.koitharu.kotatsu.R.layout.item_manga_grid).use { parser ->
				while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
					if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name.endsWith("MangaIndicatorsView")) break
				}
				org.koitharu.kotatsu.list.ui.MangaIndicatorsView(themed, android.util.Xml.asAttributeSet(parser))
			}
			val ribbon = view.findViewById<android.view.ViewGroup>(org.koitharu.kotatsu.R.id.status_ribbon)
			val libraryIcon = ribbon.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.status_library)
			val downloadIcon = ribbon.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.status_downloaded)
			val icons = view.findViewById<org.koitharu.kotatsu.core.ui.widgets.IconsView>(org.koitharu.kotatsu.R.id.status_icons)
			val size = themed.resources.getDimensionPixelSize(org.koitharu.kotatsu.R.dimen.manga_status_ribbon_width)
			// The cover status has no persistent label; compact-list subtitles remain independent.
			assertTrue((0 until view.childCount).none { view.getChildAt(it) is android.widget.TextView })
			for (favorite in listOf(true, false, true, false)) {
				for (saved in listOf(false, true)) for (local in listOf(false, true)) {
					view.bind(saved, local, favorite)
					val expected = when {
						saved && favorite -> MangaCardStatus.LIBRARY_DOWNLOADED
						saved -> MangaCardStatus.DOWNLOADED
						favorite -> MangaCardStatus.LIBRARY
						else -> MangaCardStatus.NONE
					}
					assertEquals(expected, view.status)
					assertEquals(if (saved || favorite) android.view.View.VISIBLE else android.view.View.GONE, ribbon.visibility)
					assertEquals(when (expected) {
						MangaCardStatus.LIBRARY_DOWNLOADED -> themed.getString(org.koitharu.kotatsu.R.string.in_library) + ", " + themed.getString(org.koitharu.kotatsu.R.string.favourites_show_downloaded)
						MangaCardStatus.DOWNLOADED -> themed.getString(org.koitharu.kotatsu.R.string.favourites_show_downloaded)
						MangaCardStatus.LIBRARY -> themed.getString(org.koitharu.kotatsu.R.string.in_library)
						MangaCardStatus.NONE -> null
					}, ribbon.contentDescription)
					assertEquals(favorite, libraryIcon.visibility == android.view.View.VISIBLE)
					assertEquals(saved, downloadIcon.visibility == android.view.View.VISIBLE)
					assertEquals(1f, ribbon.alpha)
					assertEquals(if (local) 1 else 0, icons.iconsCount)
					assertEquals(if (favorite || saved || local) android.view.View.VISIBLE else android.view.View.GONE, view.visibility)
					for (widthDp in listOf(79, 90, 140)) {
						val width = (widthDp * themed.resources.displayMetrics.density).toInt()
						view.measure(android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.AT_MOST),
							android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
						view.layout(0, 0, view.measuredWidth, view.measuredHeight)
						assertTrue(view.measuredWidth <= width)
						if (saved || favorite) {
							// The corner background has a 28dp intrinsic minimum; each icon still occupies
							// its existing 24dp slot, including when only one status is visible.
							val contentWidth = size * (if (saved && favorite) 2 else 1)
							assertEquals(maxOf(contentWidth, ribbon.background.minimumWidth), ribbon.measuredWidth)
							if (favorite) assertEquals(size, libraryIcon.measuredWidth)
							if (saved) assertEquals(size, downloadIcon.measuredWidth)
							if (saved && favorite) {
								assertEquals(libraryIcon.right, downloadIcon.left)
								assertEquals(0, libraryIcon.left)
							}
							assertTrue(ribbon.right <= view.measuredWidth)
						}
					}
				}
			}
		}
	}

	@Test
	fun statusRibbonPreservesGridCounterSpaceAndCornerOnRebind() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			for (densityDpi in listOf(160, 240, 320)) {
				val configuration = android.content.res.Configuration(context.resources.configuration).apply {
					this.densityDpi = densityDpi
				}
				val themed = android.view.ContextThemeWrapper(
					context.createConfigurationContext(configuration), org.koitharu.kotatsu.R.style.Theme_Kotatsu,
				)
				// Use the actual grid overlay's XML attributes and FrameLayout params, without the
				// unrelated CoverImageView/Hilt host. The cover fills this same unpadded container.
				val parent = android.widget.FrameLayout(themed)
				val view = themed.resources.getLayout(org.koitharu.kotatsu.R.layout.item_manga_grid).use { parser ->
					while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
						if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name.endsWith("MangaIndicatorsView")) break
					}
					val attrs = android.util.Xml.asAttributeSet(parser)
					org.koitharu.kotatsu.list.ui.MangaIndicatorsView(themed, attrs).also {
						parent.addView(it, parent.generateLayoutParams(attrs))
					}
				}
				val ribbon = view.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.status_ribbon)
				val icons = view.findViewById<org.koitharu.kotatsu.core.ui.widgets.IconsView>(org.koitharu.kotatsu.R.id.status_icons)
				for (direction in listOf(android.view.View.LAYOUT_DIRECTION_LTR, android.view.View.LAYOUT_DIRECTION_RTL)) {
					parent.layoutDirection = direction
					for (widthDp in listOf(79, 90, 140)) {
						val width = (widthDp * themed.resources.displayMetrics.density).toInt()
						val height = (200 * themed.resources.displayMetrics.density).toInt()
						for (saved in listOf(false, true)) for (local in listOf(false, true)) {
							for ((favorite, counter) in listOf(true to 8, false to 8, false to 0, true to 0)) {
								view.bindGrid(isSaved = saved, isLocalSource = local, isFavorite = favorite, counter = counter)
								val hasRibbon = favorite || saved
								val expectedOffset = if (hasRibbon) themed.resources.getDimensionPixelSize(org.koitharu.kotatsu.R.dimen.card_indicator_offset)
									else ((if (counter > 0) 32 else 16) * themed.resources.displayMetrics.density).toInt()
								assertEquals(expectedOffset, (view.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin)
								assertEquals(if (hasRibbon) android.view.View.VISIBLE else android.view.View.GONE, ribbon.visibility)
								assertEquals(if (local) 1 else 0, icons.iconsCount)
								assertEquals(if (favorite || saved || local) android.view.View.VISIBLE else android.view.View.GONE, view.visibility)
								parent.measure(
									android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
									android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY),
								)
								parent.layout(0, 0, width, height)
								if (view.visibility == android.view.View.VISIBLE) {
									assertEquals(expectedOffset, view.top)
									assertTrue(view.measuredWidth <= width)
									val edgeMargin = if (hasRibbon) themed.resources.getDimensionPixelSize(org.koitharu.kotatsu.R.dimen.card_indicator_offset) else 0
									val atEnd = hasRibbon == (direction == android.view.View.LAYOUT_DIRECTION_LTR)
									if (atEnd) assertEquals(width - edgeMargin, view.right)
									else assertEquals(edgeMargin, view.left)
									if (hasRibbon) assertEquals(edgeMargin, view.top)
								}
							}
						}
					}
				}
			}
		}
	}

	@Test
	fun statusDimmingIsSubtleAndSelectionNeverCompoundsIt() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			for (night in listOf(android.content.res.Configuration.UI_MODE_NIGHT_NO, android.content.res.Configuration.UI_MODE_NIGHT_YES)) {
				val configuration = android.content.res.Configuration(context.resources.configuration).apply {
					uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or night
				}
				val themed = android.view.ContextThemeWrapper(context.createConfigurationContext(configuration), org.koitharu.kotatsu.R.style.Theme_Kotatsu)
				val recycler = androidx.recyclerview.widget.RecyclerView(themed).apply {
					layoutManager = androidx.recyclerview.widget.LinearLayoutManager(themed)
				}
				lateinit var indicators: MangaIndicatorsView
				lateinit var controls: android.view.View
				recycler.adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
					override fun getItemCount() = 1
					override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
						val card = android.widget.FrameLayout(themed).apply {
							layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(180, 160)
						}
						// Isolate the actual indicator/decoration without CoverImageView's unrelated Hilt host.
						card.addView(com.google.android.material.imageview.ShapeableImageView(themed).apply {
							id = org.koitharu.kotatsu.R.id.imageView_cover
							shapeAppearanceModel = com.google.android.material.shape.ShapeAppearanceModel.builder().setAllCornerSizes(8f).build()
						}, android.widget.FrameLayout.LayoutParams(180, 120))
						indicators = MangaIndicatorsView(themed)
						indicators.id = org.koitharu.kotatsu.R.id.iconsView
						card.addView(indicators, android.widget.FrameLayout.LayoutParams(-2, -2))
						controls = android.widget.LinearLayout(themed).apply { id = org.koitharu.kotatsu.R.id.layout_indicators }
						card.addView(controls, android.widget.FrameLayout.LayoutParams(26, 26, android.view.Gravity.TOP or android.view.Gravity.END))
						return object : androidx.recyclerview.widget.RecyclerView.ViewHolder(card) {}
					}
					override fun onBindViewHolder(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, position: Int) {
						holder.itemView.tag = 1L
					}
				}
				recycler.measure(android.view.View.MeasureSpec.makeMeasureSpec(180, android.view.View.MeasureSpec.EXACTLY),
					android.view.View.MeasureSpec.makeMeasureSpec(160, android.view.View.MeasureSpec.EXACTLY))
				recycler.layout(0, 0, 180, 160)
				val decoration = object : MangaSelectionDecoration(themed) {
					override fun getItemId(parent: androidx.recyclerview.widget.RecyclerView, child: android.view.View) = child.tag as Long
				}
				fun render(saved: Boolean, favorite: Boolean, selected: Boolean): android.graphics.Bitmap {
					indicators.bindGrid(saved, false, favorite, 0)
					decoration.setItemIsChecked(1L, selected)
					return android.graphics.Bitmap.createBitmap(180, 160, android.graphics.Bitmap.Config.ARGB_8888).apply {
						eraseColor(android.graphics.Color.WHITE)
						val canvas = android.graphics.Canvas(this)
						val state = androidx.recyclerview.widget.RecyclerView.State()
						decoration.onDraw(canvas, recycler, state)
						val ribbon = indicators.findViewById<android.view.View>(org.koitharu.kotatsu.R.id.status_ribbon)
						assertEquals(if (selected) 0f else 1f, ribbon.alpha)
						assertEquals(selected, recycler.getChildAt(0).isSelected)
						val controlOffset = themed.resources.getDimension(org.koitharu.kotatsu.R.dimen.manga_status_ribbon_width) +
							themed.resources.getDimension(org.koitharu.kotatsu.R.dimen.library_indicator_spacing)
						assertEquals(if (selected && !saved && !favorite) controlOffset else 0f, controls.translationY)
						assertEquals(if (selected) android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
							else android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES, ribbon.importantForAccessibility)
						decoration.onDrawOver(canvas, recycler, state)
					}
				}
				val normal = render(false, false, false)
				val library = render(false, true, false)
				val downloaded = render(true, false, false)
				val both = render(true, true, false)
				val selected = render(false, false, true)
				assertTrue(library.sameAs(downloaded))
				assertTrue(downloaded.sameAs(both))
				assertTrue(selected.sameAs(render(false, true, true)))
				assertTrue(selected.sameAs(render(true, false, true)))
				assertTrue(selected.sameAs(render(true, true, true)))
				assertEquals(1, decoration.checkedItemsCount)
				fun distanceFromWhite(color: Int) = 765 - android.graphics.Color.red(color) - android.graphics.Color.green(color) - android.graphics.Color.blue(color)
				val statusStrength = distanceFromWhite(library.getPixel(60, 60))
				val selectionStrength = distanceFromWhite(selected.getPixel(60, 60))
				assertTrue(statusStrength > 0)
				assertTrue(selectionStrength > statusStrength * 2)
				assertEquals(android.graphics.Color.WHITE, normal.getPixel(60, 60))
				// The status scrim covers only the cover. Selection retains the full-card fill/border.
				assertEquals(android.graphics.Color.WHITE, library.getPixel(60, 140))
				assertTrue(selected.getPixel(60, 140) != android.graphics.Color.WHITE)
				assertTrue(selected.getPixel(1, 60) != selected.getPixel(60, 60))
				// The selected marker replaces persistent status; it does not depend on either flag.
				val markerInset = themed.resources.getDimensionPixelSize(org.koitharu.kotatsu.R.dimen.card_indicator_offset)
				val markerSize = themed.resources.getDimensionPixelSize(org.koitharu.kotatsu.R.dimen.manga_status_ribbon_width)
				assertTrue(selected.getPixel(180 - markerInset - markerSize / 2, markerInset + markerSize / 2) != selected.getPixel(60, 60))
				decoration.clearSelection()
				assertEquals(0, decoration.checkedItemsCount)
				assertTrue(normal.sameAs(render(false, false, false)))
				assertTrue(library.sameAs(render(false, true, false)))
				// Bottom controls retain their established position even when selected.
				(controls.layoutParams as android.widget.FrameLayout.LayoutParams).gravity = android.view.Gravity.BOTTOM or android.view.Gravity.END
				indicators.bindGrid(false, false, false, 0)
				decoration.setItemIsChecked(1L, true)
				decoration.onDraw(android.graphics.Canvas(), recycler, androidx.recyclerview.widget.RecyclerView.State())
				assertEquals(0f, controls.translationY)
			}
		}
	}

	@Test
	fun unrelatedIconsViewConsumersRetainIconOnlySizingAndRecycling() {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			val themed = android.view.ContextThemeWrapper(context, org.koitharu.kotatsu.R.style.Theme_Kotatsu)
			for (layout in listOf(org.koitharu.kotatsu.R.layout.item_manga_alternative, org.koitharu.kotatsu.R.layout.item_manga_carousel)) {
				val parser = themed.resources.getLayout(layout)
				try {
					while (parser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
						if (parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name.endsWith("IconsView")) break
					}
					val view = org.koitharu.kotatsu.core.ui.widgets.IconsView(themed, android.util.Xml.asAttributeSet(parser))
					assertEquals(android.view.Gravity.TOP or android.view.Gravity.START, view.gravity)
					view.addIcon(org.koitharu.kotatsu.R.drawable.ic_storage)
					view.addIcon(org.koitharu.kotatsu.R.drawable.ic_heart_outline)
					assertEquals(2, view.iconsCount)
					val originalSize = view.getChildAt(0).layoutParams.width
					view.clearIcons()
					view.addIcon(org.koitharu.kotatsu.R.drawable.ic_manga_source)
					assertEquals(1, view.iconsCount)
					assertEquals(originalSize, view.getChildAt(0).layoutParams.width)
					assertTrue((0 until view.childCount).all { view.getChildAt(it) is android.widget.ImageView })
				} finally { parser.close() }
			}
		}
	}

	private fun compatibilityHistory() = HistoryEntity(901L, 100L, 200L, 1L, 4, 0.25f, 0.5f, 0L, 3, space = 0)

	@Test
	fun migration45To46BackfillsOnlyExistingChapterSnapshots() {
		val helper = FrameworkSQLiteOpenHelperFactory().create(
			SupportSQLiteOpenHelper.Configuration.builder(context)
				.name(MIGRATION_DB_NAME)
				.callback(object : SupportSQLiteOpenHelper.Callback(45) {
					override fun onCreate(db: SupportSQLiteDatabase) {
						db.execSQL("CREATE TABLE manga (manga_id INTEGER NOT NULL PRIMARY KEY)")
						db.execSQL("CREATE TABLE chapters (manga_id INTEGER NOT NULL)")
						db.execSQL("INSERT INTO manga(manga_id) VALUES (1), (2)")
						db.execSQL("INSERT INTO chapters(manga_id) VALUES (1)")
					}

					override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
				})
				.build(),
		)
		try {
			val db = helper.writableDatabase
			Migration45To46().migrate(db)

			val initialized = LinkedHashMap<Long, Int>()
			db.query("SELECT manga_id, chapters_initialized FROM manga ORDER BY manga_id").use { cursor ->
				while (cursor.moveToNext()) {
					initialized[cursor.getLong(0)] = cursor.getInt(1)
				}
			}
			assertEquals(mapOf(1L to 1, 2L to 0), initialized)
		} finally {
			helper.close()
		}
	}


	@Test
	fun migration46To47StartsReaderJourneyWithoutBackfillingHistory() {
		val helper = FrameworkSQLiteOpenHelperFactory().create(
			SupportSQLiteOpenHelper.Configuration.builder(context)
				.name(MIGRATION_DB_NAME)
				.callback(object : SupportSQLiteOpenHelper.Callback(46) {
					override fun onCreate(db: SupportSQLiteDatabase) {
						db.execSQL("CREATE TABLE history (manga_id INTEGER NOT NULL, percent REAL NOT NULL)")
						db.execSQL("INSERT INTO history(manga_id, percent) VALUES (123, 1.0)")
					}

					override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
				})
				.build(),
		)
		try {
			val db = helper.writableDatabase
			Migration46To47().migrate(db)

			val chapterAwards = db.query("SELECT COUNT(*) FROM reader_journey_chapters").use { cursor ->
				check(cursor.moveToFirst())
				cursor.getLong(0)
			}
			val profiles = db.query("SELECT COUNT(*) FROM reader_journey_profile").use { cursor ->
				check(cursor.moveToFirst())
				cursor.getLong(0)
			}
			assertEquals(0L, chapterAwards)
			assertEquals(0L, profiles)
		} finally {
			helper.close()
		}
	}

	@Test
	fun fetchedChaptersSurviveDatabaseReopen() = runTest {
		val details = remoteDetails()
		val expectedChapters = requireNotNull(details.chapters)
		assertTrue(expectedChapters.isNotEmpty())

		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)

			assertEquals(expectedChapters.size, database.getChaptersDao().count(details.id))
			assertTrue(repository.getDetailsUpdatedAt(details.id) > 0L)
			assertTrue(repository.isChaptersInitialized(details.id))
		}

		withDatabase { database ->
			val repository = createRepository(database)
			val restored = repository.findMangaById(details.id, withChapters = true)

			assertNotNull(restored)
			assertEquals(
				expectedChapters.map { it.id },
				requireNotNull(restored?.chapters).map { it.id },
			)
			assertEquals(expectedChapters.size, database.getChaptersDao().count(details.id))
			assertTrue(repository.getDetailsUpdatedAt(details.id) > 0L)
			assertTrue(repository.isChaptersInitialized(details.id))
		}
	}

	@Test
	fun lightweightMetadataWriteDoesNotDropPersistedChapters() = runTest {
		val details = remoteDetails()
		val expectedChapters = requireNotNull(details.chapters)

		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)

			repository.storeManga(
				manga = details.copy(chapters = null),
				replaceExisting = true,
				stripAppliedOverride = false,
			)

			assertEquals(expectedChapters.size, database.getChaptersDao().count(details.id))
		}

		withDatabase { database ->
			val restored = createRepository(database).findMangaById(details.id, withChapters = true)
			assertEquals(
				expectedChapters.map { it.id },
				requireNotNull(restored?.chapters).map { it.id },
			)
		}
	}

	@Test
	fun ordinaryMangaUpsertPreservesChapterCacheMetadata() = runTest {
		val details = remoteDetails()

		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			val updatedAt = repository.getDetailsUpdatedAt(details.id)
			assertTrue(updatedAt > 0L)
			assertTrue(repository.isChaptersInitialized(details.id))

			database.getMangaDao().upsert(details.copy(chapters = null).toEntity())

			assertEquals(updatedAt, repository.getDetailsUpdatedAt(details.id))
			assertTrue(repository.isChaptersInitialized(details.id))
			assertTrue(database.getChaptersDao().count(details.id) > 0)
		}
	}

	@Test
	fun successfulZeroChapterDetailsRemainInitializedAfterReopen() = runTest {
		val details = remoteDetails().copy(chapters = emptyList())

		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			assertEquals(0, database.getChaptersDao().count(details.id))
			assertTrue(repository.getDetailsUpdatedAt(details.id) > 0L)
			assertTrue(repository.isChaptersInitialized(details.id))
		}

		withDatabase { database ->
			val repository = createRepository(database)
			assertEquals(0, database.getChaptersDao().count(details.id))
			assertTrue(repository.getDetailsUpdatedAt(details.id) > 0L)
			assertTrue(repository.isChaptersInitialized(details.id))
			assertNotNull(repository.findMangaById(details.id, withChapters = true))
		}
	}

	@Test
	fun recentExtensionDetailsSurviveRoutineChapterGcAndReopen() = runTest {
		val details = remoteDetails()
		val expectedChapters = requireNotNull(details.chapters)

		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			assertTrue(repository.isChaptersInitialized(details.id))
			assertTrue(repository.getDetailsUpdatedAt(details.id) > 0L)

			// No History/Favourite pin exists. Routine GC must still keep a recently viewed
			// Extension Details snapshot so reopening can stay Room-first.
			database.getChaptersDao().gc()

			assertEquals(expectedChapters.size, database.getChaptersDao().count(details.id))
			assertTrue(repository.isChaptersInitialized(details.id))
		}

		withDatabase { database ->
			val repository = createRepository(database)
			val lightweightListItem = details.copy(chapters = null)
			val intent = MangaIntent(
				SavedStateHandle(
					mapOf(AppRouter.KEY_MANGA to ParcelableManga(lightweightListItem)),
				),
			)
			val restored = repository.resolveIntent(intent, withChapters = true)
			assertEquals(
				expectedChapters.map { it.id },
				requireNotNull(restored?.chapters).map { it.id },
			)
			assertTrue(repository.isChaptersInitialized(details.id))
		}
	}

	@Test
	fun targetedChapterGcResetsInitializationForRemovedSnapshot() = runTest {
		val details = remoteDetails()

		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			assertTrue(repository.isChaptersInitialized(details.id))
			assertTrue(database.getChaptersDao().count(details.id) > 0)

			// Targeted GC is used when an exact title loses History/Favourite ownership and must
			// preserve the old purge semantics, including Private isolation.
			database.getChaptersDao().gc(setOf(details.id))

			assertEquals(0, database.getChaptersDao().count(details.id))
			assertTrue(repository.getDetailsUpdatedAt(details.id) > 0L)
			assertTrue(!repository.isChaptersInitialized(details.id))
		}

		withDatabase { database ->
			val repository = createRepository(database)
			assertEquals(0, database.getChaptersDao().count(details.id))
			assertTrue(!repository.isChaptersInitialized(details.id))
		}
	}

	@Test
	fun emptySuccessfulRefreshDoesNotEraseExistingChapterSnapshot() = runTest {
		val details = remoteDetails()
		val expectedChapters = requireNotNull(details.chapters)

		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			val firstUpdatedAt = repository.getDetailsUpdatedAt(details.id)
			assertTrue(firstUpdatedAt > 0L)

			repository.storeManga(
				manga = details.copy(chapters = emptyList()),
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)

			assertEquals(expectedChapters.size, database.getChaptersDao().count(details.id))
			assertEquals(firstUpdatedAt, repository.getDetailsUpdatedAt(details.id))
		}

		withDatabase { database ->
			val restored = createRepository(database).findMangaById(details.id, withChapters = true)
			assertEquals(
				expectedChapters.map { it.id },
				requireNotNull(restored?.chapters).map { it.id },
			)
		}
	}



	@Test
	fun lightweightFavouritesIntentRestoresPersistedChaptersAfterReopen() = runTest {
		val details = remoteDetails()
		val expectedChapters = requireNotNull(details.chapters)

		withDatabase { database ->
			createRepository(database).storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			assertEquals(expectedChapters.size, database.getChaptersDao().count(details.id))
		}

		withDatabase { database ->
			val lightweight = details.copy(chapters = null)
			val intent = MangaIntent(
				SavedStateHandle(
					mapOf(AppRouter.KEY_MANGA to ParcelableManga(lightweight)),
				),
			)
			val restored = createRepository(database).resolveIntent(intent, withChapters = true)

			assertNotNull(restored)
			assertEquals(
				expectedChapters.map { it.id },
				requireNotNull(restored?.chapters).map { it.id },
			)
		}
	}


	@Test
	fun sidecarFreeCbzIsRekeyedToRemoteChapterAndKeepsLocalUrl() {
		val seed = remoteDetails()
		val remoteChapter = requireNotNull(seed.chapters).first().copy(
			title = "Chapter 1",
			scanlator = "Team",
		)
		val remote = seed.copy(chapters = listOf(remoteChapter))
		val localUrl = "file:///tmp/Manga/Team_Chapter%201.cbz"
		val localChapter = remoteChapter.copy(
			id = remoteChapter.id + 999L,
			url = localUrl,
			source = LocalMangaSource,
		)
		val local = LocalManga(
			manga = remote.copy(
				id = remote.id + 777L,
				url = "file:///tmp/Manga",
				publicUrl = "file:///tmp/Manga",
				source = LocalMangaSource,
				chapters = listOf(localChapter),
			),
			file = java.io.File("/tmp/Manga"),
		)

		val linked = LegacyChapterDownloadCompat.linkToRemote(remote, local)
		val linkedChapter = requireNotNull(linked.manga.chapters).single()

		assertEquals(remote.id, linked.manga.id)
		assertEquals(remoteChapter.id, linkedChapter.id)
		assertEquals(localUrl, linkedChapter.url)
		assertEquals(LocalMangaSource, linkedChapter.source)
	}

	@Test
	fun stagedArchiveUsesThePublishedBookIdentityAndCover() = runTest {
		val directory = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "import-").toFile()
		try {
			val staged = importArchive(directory, "[Author] Book.cbz") { file, destination ->
				ZipOutputStream(file.outputStream()).use { zip ->
					zip.putNextEntry(ZipEntry("chapter/page.webp"))
					zip.write(byteArrayOf(1, 2, 3))
				}
				LocalMangaParser(destination.toUri(), stagedArchive = file).getManga(withDetails = true)
			}
			val reopened = LocalMangaParser(staged.file).getManga(withDetails = true)
			assertEquals("Book", staged.manga.title)
			assertEquals(reopened.manga.id, staged.manga.id)
			assertEquals(reopened.manga.url, staged.manga.url)
			assertNotNull(staged.manga.coverUrl)
			assertEquals(reopened.manga.coverUrl, staged.manga.coverUrl)
			assertEquals(reopened.manga.chapters!!.single().url, staged.manga.chapters!!.single().url)
		} finally {
			directory.deleteRecursively()
		}
	}

	@Test
	fun flatSidecarFreeCbzPagesAreDiscoveredInNaturalOrder() = runTest {
		val cbz = File(context.cacheDir, "local-reader-regression.cbz")
		try {
			ZipOutputStream(FileOutputStream(cbz)).use { zip ->
				for (name in listOf("10.webp", "2.webp", "1.webp")) {
					zip.putNextEntry(ZipEntry(name))
					zip.write(byteArrayOf(1, 2, 3))
					zip.closeEntry()
				}
			}
			val seed = remoteDetails()
			val chapter = requireNotNull(seed.chapters).first().copy(
				url = cbz.toUri().toString(),
				source = LocalMangaSource,
			)
			val pages = LocalMangaParser(cbz).getPages(chapter)

			assertEquals(3, pages.size)
			assertEquals(
				listOf("1.webp", "2.webp", "10.webp"),
				pages.map { page -> page.url.toUri().fragment },
			)
			assertTrue(pages.all { it.source == LocalMangaSource })
		} finally {
			cbz.delete()
		}
	}

	@Test
	fun deeplyNestedLocalFoldersDoNotConsumeCoroutineStack() = runTest {
		val root = File(context.cacheDir, "deep-local-cover-regression")
		root.deleteRecursively()
		try {
			var current = root
			assertTrue(current.mkdirs())
			repeat(256) { index ->
				current = File(current, "d$index")
				assertTrue(current.mkdir())
			}

			val parsed = LocalMangaParser(root).getManga(withDetails = false)
			assertEquals(root.toUri().toString(), parsed.manga.url)
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun perMangaChapterRoomFlowEmitsCommittedReplacement() = runBlocking {
		val details = remoteDetails()
		val originalChapters = requireNotNull(details.chapters)
		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)

			val emissions = Channel<List<org.koitharu.kotatsu.parsers.model.MangaChapter>>(Channel.UNLIMITED)
			val collector = launch {
				repository.observeChapters(details.id).collect { emissions.send(it) }
			}
			try {
				val initial = withTimeout(5_000L) { emissions.receive() }
				assertEquals(originalChapters.map { it.id }, initial.map { it.id })

				val replacement = details.copy(
					chapters = originalChapters.mapIndexed { index, chapter ->
						if (index == 0) chapter.copy(title = "Stage 4 Room Flow") else chapter
					},
				)
				repository.storeManga(
					manga = replacement,
					replaceExisting = true,
					stripAppliedOverride = false,
					detailsFetched = true,
				)

				val updated = withTimeout(5_000L) { emissions.receive() }
				assertEquals("Stage 4 Room Flow", updated.first().title)
				assertEquals(originalChapters.map { it.id }, updated.map { it.id })
			} finally {
				collector.cancel()
				emissions.close()
			}
		}
	}

	@Test
	fun downloadOwnershipSurvivesDatabaseReopenForNormalAndPrivate() = runTest {
		val details = remoteDetails()
		withDatabase { database ->
			createRepository(database).storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			val dao = database.getFavouriteDownloadIndexDao()
			dao.upsert(
				listOf(
					FavouriteDownloadIndexEntity(
						mangaId = details.id,
						space = FavouriteSpace.NORMAL.dbValue,
						path = "/storage/normal/downloads/title",
					),
					FavouriteDownloadIndexEntity(
						mangaId = details.id,
						space = FavouriteSpace.PRIVATE.dbValue,
						path = "/storage/private/downloads/title",
					),
				),
			)
		}

		withDatabase { database ->
			val dao = database.getFavouriteDownloadIndexDao()
			assertEquals(
				"/storage/normal/downloads/title",
				dao.findEntry(FavouriteSpace.NORMAL.dbValue, details.id)?.path,
			)
			assertEquals(
				"/storage/private/downloads/title",
				dao.findEntry(FavouriteSpace.PRIVATE.dbValue, details.id)?.path,
			)
		}
	}



	@Test
	fun legacySidecarFreeDownloadInOldRootOpensOfflineWithoutLocalInventory() = runTest {
		val root = File(context.cacheDir, "legacy-offline-root")
		root.deleteRecursively()
		try {
			val seed = remoteDetails()
			val remoteChapter = requireNotNull(seed.chapters).first().copy(
				title = "Chapter 1",
				scanlator = "Team",
			)
			val remote = seed.copy(
				title = "Legacy Offline Title",
				altTitles = emptySet(),
				chapters = listOf(remoteChapter),
			)
			val mangaDir = File(root, "Legacy Offline Title")
			assertTrue(mangaDir.mkdirs())
			val chapterFile = File(mangaDir, "Team_Chapter 1.cbz")
			ZipOutputStream(FileOutputStream(chapterFile)).use { zip ->
				for (name in listOf("1.webp", "2.webp")) {
					zip.putNextEntry(ZipEntry(name))
					zip.write(byteArrayOf(1, 2, 3, 4))
					zip.closeEntry()
				}
			}

			val output = LocalMangaOutput.get(root, remote)
			assertNotNull("legacy root must be discovered deterministically", output)
			try {
				assertEquals(mangaDir.canonicalPath, requireNotNull(output).rootFile.canonicalPath)
				val parsed = LocalMangaParser(mangaDir).getManga(withDetails = true)
				val linked = LegacyChapterDownloadCompat.linkToRemote(remote, parsed)
				val linkedChapter = requireNotNull(linked.manga.chapters).single()
				assertEquals(remoteChapter.id, linkedChapter.id)
				assertEquals(LocalMangaSource, linkedChapter.source)
				assertEquals(
					mangaDir.toUri().buildUpon().fragment(chapterFile.name).build().toString(),
					linkedChapter.url,
				)

				// Reader resolves the directory#artifact URL without requiring the Local shelf to have
				// been opened first. This proves the linked legacy chapter remains directly readable.
				val pages = LocalMangaParser(mangaDir).getPages(linkedChapter)
				assertEquals(2, pages.size)
				assertTrue(pages.all { it.source == LocalMangaSource })
			} finally {
				output?.close()
			}
		} finally {
			root.deleteRecursively()
		}
	}

	@Test
	fun sameTitleNormalAndPrivateOwnershipStaysPathScopedWhenOneCopyIsDeleted() = runTest {
		val normalRoot = File(context.cacheDir, "acceptance-normal-root")
		val privateRoot = File(context.cacheDir, "acceptance-private-root")
		normalRoot.deleteRecursively()
		privateRoot.deleteRecursively()
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		try {
			val normalFile = File(normalRoot, "downloads/Same Title").apply { assertTrue(mkdirs()) }
			val privateFile = File(privateRoot, "downloads/Same Title").apply { assertTrue(mkdirs()) }
			prefs.edit()
				.putString(AppSettings.KEY_LOCAL_STORAGE, normalRoot.path)
				.putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path)
				.commit()

			val details = remoteDetails().copy(title = "Same Title")
			withDatabase { database ->
				// The ownership table intentionally has an FK to manga. Production Favourites/Details
				// already owns this Room row before a download can be indexed, so the acceptance fixture
				// must establish the same invariant before testing cross-space path isolation.
				createRepository(database).storeManga(
					manga = details,
					replaceExisting = true,
					stripAppliedOverride = false,
					detailsFetched = true,
				)
				val destinationStore = DownloadDestinationStore(context, AppSettings(context))
				val ownership = FavouriteDownloadOwnershipIndex(database, destinationStore)
				val dao = database.getFavouriteDownloadIndexDao()

				ownership.emit(LocalManga(details, normalFile))
				assertNotNull(dao.findEntry(FavouriteSpace.NORMAL.dbValue, details.id))
				assertNull(dao.findEntry(FavouriteSpace.PRIVATE.dbValue, details.id))

				ownership.emit(LocalManga(details, privateFile))
				assertEquals(normalFile.canonicalPath, dao.findEntry(FavouriteSpace.NORMAL.dbValue, details.id)?.path)
				assertEquals(privateFile.canonicalPath, dao.findEntry(FavouriteSpace.PRIVATE.dbValue, details.id)?.path)

				ownership.removePath(privateFile)
				assertNull(dao.findEntry(FavouriteSpace.PRIVATE.dbValue, details.id))
				assertEquals(normalFile.canonicalPath, dao.findEntry(FavouriteSpace.NORMAL.dbValue, details.id)?.path)
				assertTrue(normalFile.exists())
			}
		} finally {
			prefs.edit()
				.remove(AppSettings.KEY_LOCAL_STORAGE)
				.remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT)
				.commit()
			normalRoot.deleteRecursively()
			privateRoot.deleteRecursively()
		}
	}

	@Test
	fun twoThousandChapterSnapshotStaysResponsiveAcrossColdReopenAndConcurrentRoomRefresh() = runBlocking {
		val seed = remoteDetails()
		val template = requireNotNull(seed.chapters).first()
		val chapters = List(2_000) { index ->
			template.copy(
				id = 20_000_000L + index,
				title = "Chapter ${index + 1}",
				number = (index + 1).toFloat(),
				url = template.url + "?acceptance=" + index,
				branch = if (index % 2 == 0) "main" else "alt",
			)
		}
		val details = seed.copy(chapters = chapters)

		var initialStoreMs = 0L
		withDatabase { database ->
			val repository = createRepository(database)
			val started = SystemClock.elapsedRealtime()
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			initialStoreMs = SystemClock.elapsedRealtime() - started
			assertEquals(2_000, database.getChaptersDao().count(details.id))
		}

		var firstEmissionMs = 0L
		var refreshMs = 0L
		withDatabase { database ->
			val repository = createRepository(database)
			val started = SystemClock.elapsedRealtime()
			val first = withTimeout(10_000L) {
				repository.observeChapters(details.id).first { it.size == 2_000 }
			}
			firstEmissionMs = SystemClock.elapsedRealtime() - started
			assertEquals(2_000, first.size)

			val byId = first.associateBy { it.id }
			assertEquals("main", byId.getValue(20_000_000L).branch)
			assertEquals("alt", byId.getValue(20_000_001L).branch)
			assertEquals("Chapter 2000", byId.getValue(20_001_999L).title)

			val refreshed = details.copy(
				chapters = chapters.mapIndexed { index, chapter ->
					if (index == 999) chapter.copy(title = "Concurrent Room refresh") else chapter
				},
			)
			val refreshStarted = SystemClock.elapsedRealtime()
			repository.storeManga(
				manga = refreshed,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			val updated = withTimeout(10_000L) {
				repository.observeChapters(details.id).first { list ->
					list.size == 2_000 && list.any { it.id == 20_000_999L && it.title == "Concurrent Room refresh" }
				}
			}
			refreshMs = SystemClock.elapsedRealtime() - refreshStarted
			assertEquals(2_000, updated.size)
			assertEquals(
				"Concurrent Room refresh",
				updated.first { it.id == 20_000_999L }.title,
			)
		}

		println(
			"P1_DETAILS_2000 initial_store_ms=$initialStoreMs " +
				"cold_first_emission_ms=$firstEmissionMs concurrent_refresh_ms=$refreshMs",
		)
		assertTrue("2k chapter initial persistence must not freeze", initialStoreMs < 15_000L)
		assertTrue("2k chapter cold Room-first emission must stay responsive", firstEmissionMs < 10_000L)
		assertTrue("2k chapter concurrent refresh must stay responsive", refreshMs < 15_000L)
	}


	@Test
	fun threeThousandChapterSnapshotReopensRoomFirstWithoutFreeze() = runBlocking {
		val seed = remoteDetails()
		val base = requireNotNull(seed.chapters).first()
		val chapters = List(3_000) { index ->
			base.copy(
				id = 500_000L + index,
				title = "Chapter ${index + 1}",
				number = (index + 1).toFloat(),
				branch = if (index % 2 == 0) "main" else "alt",
			)
		}
		val details = seed.copy(chapters = chapters)

		withDatabase { database ->
			createRepository(database).storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)
			assertEquals(3_000, database.getChaptersDao().count(details.id))
		}

		withDatabase { database ->
			val repository = createRepository(database)
			var restored: org.koitharu.kotatsu.parsers.model.Manga? = null
			val elapsed = measureTimeMillis {
				restored = repository.findMangaById(details.id, withChapters = true)
			}
			val restoredChapters = requireNotNull(restored?.chapters)
			assertEquals(3_000, restoredChapters.size)
			assertEquals(chapters.first().id, restoredChapters.first().id)
			assertEquals(chapters.last().id, restoredChapters.last().id)
			assertEquals(chapters.first().branch, restoredChapters.first().branch)
			assertEquals(chapters.last().branch, restoredChapters.last().branch)
			assertTrue("3,000-chapter Room-first reopen took ${elapsed}ms", elapsed < 5_000L)
		}
	}

	@Test
	fun threeThousandChapterRoomFlowPublishesConcurrentReplacementWithoutEmptyRegression() = runBlocking {
		val seed = remoteDetails()
		val base = requireNotNull(seed.chapters).first()
		val chapters = List(3_000) { index ->
			base.copy(
				id = 600_000L + index,
				title = "Chapter ${index + 1}",
				number = (index + 1).toFloat(),
				branch = if (index % 3 == 0) "branch-a" else "branch-b",
			)
		}
		val details = seed.copy(chapters = chapters)

		withDatabase { database ->
			val repository = createRepository(database)
			repository.storeManga(
				manga = details,
				replaceExisting = true,
				stripAppliedOverride = false,
				detailsFetched = true,
			)

			val emissions = Channel<List<org.koitharu.kotatsu.parsers.model.MangaChapter>>(Channel.UNLIMITED)
			val collector = launch {
				repository.observeChapters(details.id).collect { emissions.send(it) }
			}
			try {
				val first = withTimeout(5_000L) { emissions.receive() }
				assertEquals(3_000, first.size)
				assertTrue(first.isNotEmpty())

				val replacement = details.copy(
					chapters = chapters.mapIndexed { index, chapter ->
						if (index == 1_500) chapter.copy(title = "Concurrent Room replacement") else chapter
					},
				)
				repository.storeManga(
					manga = replacement,
					replaceExisting = true,
					stripAppliedOverride = false,
					detailsFetched = true,
				)

				val second = withTimeout(5_000L) { emissions.receive() }
				assertEquals(3_000, second.size)
				assertTrue(second.isNotEmpty())
				assertEquals("Concurrent Room replacement", second[1_500].title)
				assertEquals(chapters[1_500].id, second[1_500].id)
				assertEquals(chapters[1_500].branch, second[1_500].branch)
			} finally {
				collector.cancel()
				emissions.close()
			}
		}
	}

	private suspend fun assertQueuedTrackerUpdates(
		workerChapterIds: List<Long>,
		expectedWorkerChapterIds: List<Long>,
		removeTrackBeforeWorker: Boolean = false,
	) {
		val preferences = HashMap<String, SharedPreferences>()
		val isolatedContext = object : ContextWrapper(context) {
			override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
				preferences.getOrPut(name) { super.getSharedPreferences("tracker-snapshot-$name", mode) }
		}
		try {
			val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
			try {
				val settings = AppSettings(isolatedContext)
				check(PreferenceManager.getDefaultSharedPreferences(isolatedContext).edit()
					.putBoolean(AppSettings.KEY_TRACKER_ENABLED, true)
					.putStringSet(AppSettings.KEY_TRACK_SOURCES, setOf(AppSettings.TRACK_FAVOURITES))
					.putStringSet(AppSettings.KEY_TRACKER_SMART_UPDATE, emptySet())
					.commit())
				val mangaData = createRepository(database)
				val factory = trackerMangaFactory.get()
				val local = trackerLocalRepository.get()
				val progress = ProgressUpdateUseCase(factory, database, local, trackerNetworkState.get())
				val repository = TrackingRepository(database, settings, progress)
				val history = HistoryRepository(
					database, settings, emptySet(), mangaData, trackerHistoryObserver.get(),
					unusedProvider("CheckNewChaptersUseCase"),
				)
				val sourceHealth = SourceHealthRepository(isolatedContext)
				val checkNewChapters = CheckNewChaptersUseCase(
					repository, history, factory, local, settings, mangaData, sourceHealth, unusedProvider("Private session"),
				)
				val manga = remoteDetails()
				val template = requireNotNull(manga.chapters).first()
				fun chapters(ids: List<Long>) = ids.map { template.copy(id = it, branch = null) }
				database.getMangaDao().upsert(manga.toEntity())
				database.getFavouriteCategoriesDao().upsert(FavouriteCategoryEntity(
					categoryId = 1, createdAt = 1L, sortKey = 0, title = "Tracker fixture", order = "NEWEST",
					track = true, downloadNewChapters = false, isVisibleInLibrary = true, deletedAt = 0L,
				))
				database.getFavouritesDao().insert(FavouriteEntity(
					mangaId = manga.id, categoryId = 1L, sortKey = 0, isPinned = false, createdAt = 1L, deletedAt = 0L,
				))
				database.getFavouriteCategoriesDao().upsert(FavouriteCategoryEntity(
					categoryId = 2, createdAt = 1L, sortKey = 0, title = "Private tracker", order = "NEWEST",
					track = true, downloadNewChapters = false, isVisibleInLibrary = true, deletedAt = 0L, space = 1,
				))
				database.getPrivateFavouritesDao().insert(PrivateFavouriteEntity(manga.id, 2, 0, false, 1, 0))
				database.getTracksDao().upsert(TrackEntity(
					mangaId = manga.id, lastChapterId = 10L, newChapters = 0, lastCheckTime = 1L,
					lastChapterDate = 1L, lastResult = TrackEntity.RESULT_NO_UPDATE, lastError = null,
				))
				val getTracks = GetTracksUseCase(repository, SmartUpdatePolicy(sourceHealth))
				assertTrue(getTracks(Int.MAX_VALUE).isEmpty())
				assertTrue(getTracks(Int.MAX_VALUE).isEmpty())
				assertEquals(10L, repository.getTrackOrNull(manga)?.lastChapterId)
				assertTrue(database.getTrackLogsDao().findAllForManga(manga.id).isEmpty())
				val explicit = getTracks(Int.MAX_VALUE, manual = true).single()
				assertEquals(FavouriteSpace.NORMAL, explicit.selection?.space)
				database.openHelper.writableDatabase.execSQL("UPDATE favourite_categories SET track=0 WHERE category_id=2")
				val queued = getTracks(Int.MAX_VALUE).single()
				assertEquals(10L, queued.lastChapterId)
				val tracks = database.getTracksDao()
				suspend fun pending() = tracks.findAllForChecking(false, true, false, false, true, 0, 1, false)
				tracks.setCounter(manga.id, 9, 1)
				database.openHelper.writableDatabase.execSQL("INSERT INTO feed_counters VALUES (${manga.id},-1,99)")
				assertEquals(0, pending().single().pending)
				tracks.setCounter(manga.id, 1, 0)
				assertTrue(pending().isEmpty())
				tracks.setCounter(manga.id, 0, 0)
				tracks.setCounter(manga.id, 0, 1)
				database.openHelper.writableDatabase.execSQL("UPDATE favourite_categories SET track=1 WHERE category_id=2")
				assertTrue(checkNewChapters(queued) is MangaUpdates.Failure)
				assertEquals(10L, repository.getTrackOrNull(manga)?.lastChapterId)
				database.openHelper.writableDatabase.execSQL("UPDATE favourite_categories SET track=0 WHERE category_id=2")

				// Details commits chapter 11 before the worker processes the already selected snapshot.
				val request = checkNotNull(checkNewChapters.detailsRequest(manga.id, FavouriteSpace.NORMAL))
				val detailsUpdate = checkNewChapters(manga.copy(chapters = chapters(listOf(10L, 11L))), request) as MangaUpdates.Success
				assertEquals(listOf(11L), detailsUpdate.newChapters.map { it.id })
				assertEquals(11L, repository.getTrackOrNull(manga)?.lastChapterId)
				assertEquals(1, repository.getNewChaptersCount(manga.id))

				if (removeTrackBeforeWorker) {
					database.getTracksDao().delete(manga.id)
					val workerUpdate = checkNewChapters(queued.copy(
						manga = queued.manga.copy(chapters = chapters(workerChapterIds)),
					))
					assertTrue(workerUpdate is MangaUpdates.Failure)
					assertNull(repository.getTrackOrNull(manga))
					assertEquals(listOf("11"), database.getTrackLogsDao().findAllForManga(manga.id).map { it.chapterIds })
					return
				}

				// Attach the source's chapter response to the queued manga to keep this test offline.
				val workerUpdate = checkNewChapters(queued.copy(
					manga = queued.manga.copy(chapters = chapters(workerChapterIds)),
				)) as MangaUpdates.Success
				val expectedEvents = listOf(11L) + expectedWorkerChapterIds
				val logs = database.getTrackLogsDao().findAllForManga(manga.id)
				assertEquals(
					"Persisted Feed chapter IDs and chapter counter after the queued worker check",
					expectedEvents.map { it.toString() } to expectedEvents.size,
					logs.map { it.chapterIds } to repository.getNewChaptersCount(manga.id),
				)
				assertTrue(logs.all { it.isUnread })
				assertTrue(logs.all { it.space == 0 })
				assertEquals(0, repository.getNewChaptersCount(manga.id, FavouriteSpace.PRIVATE))
				assertEquals(expectedEvents.size, repository.observeUnreadUpdatesCount().first())
				assertEquals(expectedWorkerChapterIds, workerUpdate.newChapters.map { it.id })
				assertEquals(expectedWorkerChapterIds.isNotEmpty(), repository.canPublish(workerUpdate))
				val repeat = checkNewChapters(queued.copy(manga = workerUpdate.manga)) as MangaUpdates.Success
				assertFalse(repeat.isNotEmpty())
				assertEquals(logs.size, database.getTrackLogsDao().findAllForManga(manga.id).size)
			} finally {
				database.close()
			}
		} finally {
			preferences.values.forEach { it.edit().clear().commit() }
		}
	}

	private fun remoteDetails() = SampleData.mangaDetails.let { fixture ->
		val remoteSource = org.koitharu.kotatsu.core.model.MangaSource("MIHON_424242")
		fixture.copy(
			source = remoteSource,
			chapters = requireNotNull(fixture.chapters).map { chapter ->
				chapter.copy(source = remoteSource)
			},
		)
	}

	private suspend fun <T> withDatabase(block: suspend (MangaDatabase) -> T): T {
		val database = openDatabase()
		return try {
			block(database)
		} finally {
			database.close()
		}
	}

	private fun openDatabase(): MangaDatabase = Room
		.databaseBuilder(context, MangaDatabase::class.java, DB_NAME)
		.build()

	private fun createRepository(database: MangaDatabase) = MangaDataRepository(
		db = database,
		resolverProvider = unusedProvider<MangaLinkResolver>("MangaLinkResolver"),
		appShortcutManagerProvider = unusedProvider<AppShortcutManager>("AppShortcutManager"),
	)

	private fun <T> unusedProvider(name: String): Provider<T> = object : Provider<T> {
		override fun get(): T = error("$name is not used by chapter persistence regression tests")
	}

	private companion object {
		const val DB_NAME = "chapter-persistence-regression.db"
		const val MIGRATION_DB_NAME = "chapter-migration-regression.db"
	}
}
