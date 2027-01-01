package org.koitharu.kotatsu.history.data

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.migrations.Migration50To51
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.download.ui.dialog.downloadOptions
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListFilterOption.ReadingProgress
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.local.domain.DeleteReadChaptersUseCase
import org.koitharu.kotatsu.scrobbling.discord.DiscordSuppression
import org.koitharu.kotatsu.scrobbling.discord.ui.DiscordPrivacyWatch
import org.koitharu.kotatsu.scrobbling.discord.ui.observeDiscordLibraryPrivacy
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class PrivateHistoryIsolationRuntimeTest {

	@get:Rule
	val hilt = HiltAndroidRule(this)

	@Inject lateinit var database: MangaDatabase
	@Inject lateinit var favouritesRepository: FavouritesRepository
	@Inject lateinit var history: HistoryRepository
	@Inject lateinit var cleanup: javax.inject.Provider<DeleteReadChaptersUseCase>

	@Before
	fun prepare() = runBlocking {
		hilt.inject()
		database.clearAllTables()
	}

	@Test
	fun downloadProgressAndCleanupIgnoreTheOtherSpace() = runBlocking {
		val books = (0..1).map { SampleData.mangaDetails.copy(id = 983800L + it, url = "file:///fixture-$it.cbz") }
		for (space in FavouriteSpace.entries) {
			val category = favouritesRepository.createCategory("Downloads", ListSortOrder.NEWEST, false, false, true, space)
			val members = if (space == FavouriteSpace.NORMAL) books.take(1) else books
			favouritesRepository.updateCategoryMemberships(members, mapOf(category.id to true), space)
		}
		for (book in books) {
			val last = checkNotNull(book.chapters).last().id
			val cursor = HistoryEntity(book.id, 1, 2, last, 4, 0f, 1f, 0, 10, 1)
			database.getHistoryDao().insert(cursor)
			assertNull(history.downloadOptions(listOf(book), FavouriteSpace.NORMAL).unreadChapters)
			assertEquals(0, history.downloadOptions(listOf(book), FavouriteSpace.PRIVATE).unreadChapters?.maxAvailableCount)
			assertEquals(0, cleanup.get()(book, FavouriteSpace.NORMAL))
			assertEquals(cursor, database.getHistoryDao().find(book.id))
			database.getHistoryDao().updateSpace(book.id, 0)
			assertNull(history.downloadOptions(listOf(book), FavouriteSpace.PRIVATE).unreadChapters)
			assertEquals(0, history.downloadOptions(listOf(book), FavouriteSpace.NORMAL).unreadChapters?.maxAvailableCount)
			assertEquals(0, cleanup.get()(book, FavouriteSpace.PRIVATE))
			assertEquals(cursor.copy(space = 0), database.getHistoryDao().find(book.id))
		}
	}

	@Test
	fun favouriteFiltersUseActiveMembershipInTheDisplayedSpaceForRowsAndDates() = runBlocking {
		val dao = database.getHistoryDao()
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		val books = (0..4).map { SampleData.manga.copy(id = 985000L + it, url = "/history/filters/$it") }
		val categories = FavouriteSpace.entries.associateWith { space ->
			favouritesRepository.createCategory("Shelf", ListSortOrder.NEWEST, false, false, true, space)
		}
		// 0: Normal, 1: removed Normal, 2: Private, 3: removed Private, 4: Normal shelf with Private history.
		for ((space, members) in listOf(normal to listOf(0, 1, 4), privateSpace to listOf(2, 3))) {
			favouritesRepository.updateCategoryMemberships(members.map { books[it] }, mapOf(categories.getValue(space).id to true), space)
			favouritesRepository.removeFromFavourites(setOf(books[members[1]].id), space)
		}
		for ((index, book) in books.withIndex()) {
			val owner = if (index < 2) normal else privateSpace
			dao.insert(HistoryEntity(book.id, 1, 100L + index, 1, 0, 0f, .5f, 0, 5, owner.dbValue))
		}
		suspend fun checkFilter(space: FavouriteSpace, option: ListFilterOption, vararg expected: Int) {
			val filters = setOf(option)
			val rows = when (space) {
				normal -> dao.observeAll(ListSortOrder.LAST_READ, filters, 10)
				else -> dao.observeAllPrivate(ListSortOrder.LAST_READ, filters, 10)
			}.first()
			assertEquals(expected.map { books[it].id }.sorted(), rows.map { it.history.mangaId }.sorted())
			assertEquals(expected.map { 100L + it }.sorted(), dao.observeHistoryTimestamps(filters, space, null).first().sorted())
		}
		checkFilter(normal, ListFilterOption.Macro.FAVORITE, 0)
		checkFilter(normal, ListFilterOption.NOT_FAVORITE, 1)
		checkFilter(privateSpace, ListFilterOption.Macro.FAVORITE, 2)
		checkFilter(privateSpace, ListFilterOption.NOT_FAVORITE, 3, 4)
		checkFilter(normal, ListFilterOption.Favorite(categories.getValue(normal)), 0)
		checkFilter(privateSpace, ListFilterOption.Favorite(categories.getValue(privateSpace)), 2)
		checkFilter(privateSpace, ListFilterOption.Favorite(categories.getValue(normal)))
	}

	@Test
	fun bulkRemovalAndUndoFollowCursorOwnershipInBothDirections() = runBlocking {
		val dao = database.getHistoryDao()
		val books = (0..11).map { SampleData.manga.copy(id = 987000L + it, url = "/history/$it") }
		for (book in books) database.getMangaDao().upsert(book.toEntity())
		for (space in FavouriteSpace.entries) {
			val category = favouritesRepository.createCategory("History $space", ListSortOrder.NEWEST, false, false, true, space)
			// Pairs: no favourite, dual, opposite shelf only, own shelf only, tombstones, unknown.
			val members = listOf(books[2], books[3], books[5 - space.dbValue], books[6 + space.dbValue])
			favouritesRepository.updateCategoryMemberships(members, mapOf(category.id to true), space)
		}
		val rows = books.mapIndexed { i, book ->
			val created = listOf(35L, 20L, 10L, 30L, 40L, 40L)[i / 2]
			val owner = when (i) {
				10 -> -1
				11 -> 2
				else -> i % 2
			}
			HistoryEntity(book.id, created, 50L, 1L, 3, 0f, .5f, if (i in 8..9) 60L else 0L, 5, owner)
		}
		for (row in rows) dao.insert(row)
		assertFalse(dao.observeAll(ListSortOrder.NEWEST, emptySet(), 20).first().any { it.history.mangaId == books[1].id })
		assertFalse(dao.observeAllPrivate(ListSortOrder.NEWEST, emptySet(), 20).first().any { it.history.mangaId == books[0].id })
		for (space in FavouriteSpace.entries) {
			suspend fun checkRemoval(expectedPairs: Set<Int>, since: Long? = null, notFavorite: Boolean = false) {
				val undo = checkNotNull(history.clear(space, since, notFavorite))
				for ((i, row) in rows.withIndex()) {
					val current = checkNotNull(dao.findIncludingDeleted(row.mangaId))
					if (row.space == space.dbValue && i / 2 in expectedPairs) {
						assertTrue(current.deletedAt > 0L)
						assertEquals(row, current.copy(deletedAt = 0L))
					} else assertEquals(row, current)
				}
				undo.reverse()
				for (row in rows) assertEquals(row, dao.findIncludingDeleted(row.mangaId))
			}
			checkRemoval(setOf(0, 3), since = 30L)
			checkRemoval(setOf(0, 1, 3), since = 20L)
			checkRemoval(setOf(0, 2), notFavorite = true)
			checkRemoval(setOf(0, 1, 2, 3))
			PrivateFavouritesIsolation.setDisabled(database, true)
			try {
				checkRemoval(setOf(0, 1, 2, 3))
			} finally {
				PrivateFavouritesIsolation.setDisabled(database, false)
			}
		}
	}

	@Test
	fun undoIgnoresPreexistingDeletionsReplacedCursorsAndNewerActions() = runBlocking {
		val dao = database.getHistoryDao()
		val normal = FavouriteSpace.NORMAL
		val hidden = FavouriteSpace.PRIVATE
		val rows = (0..5).map { i ->
			val book = SampleData.manga.copy(id = 987100L + i, url = "/undo/$i")
			database.getMangaDao().upsert(book.toEntity())
			HistoryEntity(book.id, 1L, 2L, 3L, 4, 0f, .5f, if (i == 3) 8L else 0L, 9,
				when (i) { 4 -> hidden.dbValue; 5 -> 42; else -> normal.dbValue })
		}
		for (row in rows) dao.insert(row)
		val ids = rows.map { it.mangaId }
		val first = checkNotNull(history.clear(normal))
		assertNull(history.delete(ids, normal))
		dao.updateSpace(ids[1], hidden.dbValue)
		dao.upsert(rows[2].copy(updatedAt = 20L))
		val second = checkNotNull(history.delete(ids + ids, normal))
		val newer = checkNotNull(dao.findIncludingDeleted(ids[2]))
		assertTrue(newer.deletedAt > 0L)
		first.reverse()
		assertEquals(rows[0], dao.find(ids[0]))
		assertNull(dao.find(ids[1]))
		assertEquals(hidden.dbValue, dao.findIncludingDeleted(ids[1])?.space)
		assertEquals(newer, dao.findIncludingDeleted(ids[2]))
		second.reverse()
		assertEquals(rows[2].copy(updatedAt = 20L), dao.find(ids[2]))
		for (i in 3..5) assertEquals(rows[i], dao.findIncludingDeleted(ids[i]))
		val selected = checkNotNull(history.delete(ids, hidden))
		assertNull(dao.find(ids[4]))
		assertEquals(rows[0], dao.find(ids[0]))
		selected.reverse()
		assertEquals(rows[4], dao.find(ids[4]))
		assertNull(dao.find(ids[1]))
	}

	@Test
	fun dualMembershipUsesOnlyActiveOwnedProgressAcrossLibraryProjections() = runBlocking {
		// Downloaded selects canonical rows and excludes the LOCAL source in SampleData.
		val books = (0..5).map {
			SampleData.manga.copy(
				id = 986000L + it, title = "Fixture $it", url = "/fixture/$it",
				source = UnknownMangaSource, tags = emptySet(),
			)
		}
		for (space in FavouriteSpace.entries) {
			val category = favouritesRepository.createCategory("Fixture", ListSortOrder.NEWEST, false, false, true, space)
			favouritesRepository.updateCategoryMemberships(books, mapOf(category.id to true), space)
		}
		for ((i, book) in books.withIndex()) {
			// The first three rows use the legacy Normal default. Deleted rows would sort first by date.
			val row = HistoryEntity(book.id, 1L, 2L + i, 1L, 0, 0f, if (i % 3 == 0) .4f else 1f,
				if (i % 3 == 2) 99L else 0L, 10)
			database.getHistoryDao().insert(if (i < 3) row else row.copy(space = FavouriteSpace.PRIVATE.dbValue))
		}
		val dao = database.getFavouritesDao()
		for (space in FavouriteSpace.entries) {
			val start = if (space == FavouriteSpace.NORMAL) 0 else 3
			val reading = books[start].id
			val done = books[start + 1].id
			val unread = books.map { it.id }.toSet() - reading - done
			val cases = mapOf<ListFilterOption, Set<Long>>(
				ReadingProgress.IN_PROGRESS to setOf(reading),
				ReadingProgress.COMPLETED to setOf(done),
				ListFilterOption.Macro.COMPLETED to setOf(done),
				ReadingProgress.UNREAD to unread,
			)
			for ((option, expected) in cases) {
				val filters = setOf(option)
				val list = favouritesRepository.observeAll(ListSortOrder.NEWEST, filters, 10, space = space).first()
				assertTrue(list.map { it.id }.toSet() == expected)
				assertTrue(favouritesRepository.visibleMemberships(space, filters).map { it.mangaId }.toSet() == expected)
				// Hold download eligibility constant to isolate the history predicate.
				assertTrue(dao.findDownloadedSearchEntries(space, "1", filters).map { it.mangaId }.toSet() == expected)
				assertTrue(dao.observeDownloaded(space, "1", ListSortOrder.NEWEST, filters, 10).first()
					.map { it.manga.id }.toSet() == expected)
			}
			for (order in listOf(ListSortOrder.PROGRESS, ListSortOrder.LAST_READ)) {
				val expected = listOf(done, reading)
				assertTrue(favouritesRepository.observeAll(order, emptySet(), 2, space = space).first()
					.map { it.id } == expected)
				assertTrue(dao.observeDownloaded(space, "1", order, emptySet(), 2).first()
					.map { it.manga.id } == expected)
			}
		}
	}

	@Test
	fun manualMarkCannotReplaceTheOtherSpacesReaderCursor() = runBlocking {
		val dao = database.getHistoryDao()
		for (owner in FavouriteSpace.entries) {
			val other = FavouriteSpace.entries.single { it != owner }
			val manga = SampleData.mangaDetails.copy(id = 985020L + owner.dbValue)
			database.getMangaDao().upsert(manga.toEntity())
			val chapters = checkNotNull(manga.chapters)
			val cursor = HistoryEntity(
				mangaId = manga.id, createdAt = 1L, updatedAt = 2L, chapterId = chapters.first().id,
				page = 7, scroll = 3f, percent = .5f, deletedAt = 0L, chaptersCount = chapters.size,
				space = owner.dbValue,
			)
			dao.insert(cursor)
			history.addOrUpdate(manga, chapters.last().id, 25, 0, 1f, force = true, space = other, manualMark = true)
			assertEquals(cursor, dao.find(manga.id))
			assertNull(history.getOne(manga, other))
			assertNull(history.observeOne(manga.id, other).first())
			assertEquals(7, history.getOne(manga, owner)?.page)
		}
	}

	@Test
	fun privateReadSpaceStaysOutOfNormalHistoryWithoutFavouriteMembership() = runBlocking {
		val manga = SampleData.mangaDetails
		database.getMangaDao().upsert(manga.toEntity())
		val dao = database.getHistoryDao()
		val privateHistory = HistoryEntity(
			mangaId = manga.id,
			createdAt = 1L,
			updatedAt = 2L,
			chapterId = SampleData.chapter.id,
			page = 0,
			scroll = 0f,
			percent = 0.5f,
			deletedAt = 0L,
			chaptersCount = checkNotNull(manga.chapters).size,
			space = FavouriteSpace.PRIVATE.dbValue,
		)
		dao.insert(privateHistory)

		assertTrue(dao.observeAll(ListSortOrder.NEWEST, emptySet(), 10).first().isEmpty())
		assertEquals(
			listOf(manga.id),
			dao.observeAllPrivate(ListSortOrder.NEWEST, emptySet(), 10).first().map { it.history.mangaId },
		)
		assertFalse(dao.findAllForSync().any { it.mangaId == manga.id })
		assertNotNull(dao.find(manga.id))

		// Generic writers that do not know the active space must not declassify a Private row.
		dao.upsert(privateHistory.copy(updatedAt = 3L, space = FavouriteSpace.NORMAL.dbValue))
		assertEquals(FavouriteSpace.PRIVATE.dbValue, dao.find(manga.id)?.space)
		assertTrue(dao.observeAll(ListSortOrder.NEWEST, emptySet(), 10).first().isEmpty())

		// Incoming history sync from an older peer also lacks Private read-space context.
		dao.upsertForSync(privateHistory.copy(updatedAt = 4L, space = FavouriteSpace.NORMAL.dbValue))
		assertEquals(FavouriteSpace.PRIVATE.dbValue, dao.find(manga.id)?.space)
		assertTrue(dao.observeAll(ListSortOrder.NEWEST, emptySet(), 10).first().isEmpty())

		// A context-aware later read from Normal may reclaim the row when no Private membership exists.
		dao.updateSpace(manga.id, FavouriteSpace.NORMAL.dbValue)
		assertEquals(
			listOf(manga.id),
			dao.observeAll(ListSortOrder.NEWEST, emptySet(), 10).first().map { it.history.mangaId },
		)
	}

	@Test
	fun stationaryReaderResubscribesToRoomAfterTransientFailureAndDetectsPrivateOnly() = runBlocking {
		val manga = SampleData.manga
		suspend fun category(space: FavouriteSpace) = favouritesRepository.createCategory(
			"Fixture ${space.dbValue}", ListSortOrder.NEWEST, isTrackerEnabled = false,
			isNewChaptersDownloadEnabled = false, isVisibleOnShelf = true, space = space,
		)
		val normal = category(FavouriteSpace.NORMAL)
		val hidden = category(FavouriteSpace.PRIVATE)
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(normal.id to true))
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(hidden.id to true), FavouriteSpace.PRIVATE)
		val watch = DiscordPrivacyWatch()
		val refreshes = Channel<Boolean>(Channel.UNLIMITED)
		val changes = observeDiscordLibraryPrivacy(database, favouritesRepository, manga.id, setOf("archive"))
		var firstSubscription = true
		val observer = launch {
			watch.observe(flow {
				if (firstSubscription) {
					firstSubscription = false
					emit(changes.first())
					throw android.database.sqlite.SQLiteException("Transient read failure")
				}
				emitAll(changes)
			}, null) { refreshes.trySend(watch.unavailable) }
		}
		suspend fun blocked() = withTimeout(10_000) { refreshes.receive() }
		try {
			assertTrue(blocked())
			assertFalse(blocked())
			assertFalse(database.getPrivateFavouritesDao().isPrivateOnly(manga.id))
			favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(normal.id to false))
			assertFalse(blocked())
			assertTrue(database.getPrivateFavouritesDao().isPrivateOnly(manga.id))
		} finally {
			observer.cancelAndJoin()
			refreshes.close()
		}
	}

	@Test
	fun stationaryReaderRechecksCategoryNamesAndTheIsolationMarkerOnlyWhenPrivacyChanges() = runBlocking {
		val manga = SampleData.manga
		suspend fun category(title: String, space: FavouriteSpace) = favouritesRepository.createCategory(
			title, ListSortOrder.NEWEST, isTrackerEnabled = false, isNewChaptersDownloadEnabled = false,
			isVisibleOnShelf = true, space = space,
		)
		val normal = category("Current", FavouriteSpace.NORMAL)
		val privateCategory = category("Other", FavouriteSpace.PRIVATE)
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(normal.id to true))
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(privateCategory.id to true), FavouriteSpace.PRIVATE)
		val changes = observeDiscordLibraryPrivacy(database, favouritesRepository, manga.id, setOf("archive")).produceIn(this)
		suspend fun next() = withTimeout(5_000) { changes.receive() }
		try {
			assertEquals(null, next())
			category("Unrelated", FavouriteSpace.NORMAL)
			favouritesRepository.updateCategory(normal.id, "Archive", ListSortOrder.NEWEST, false, false, true)
			assertEquals(DiscordSuppression.CATEGORY, next())
			PrivateFavouritesIsolation.setDisabled(database, true)
			favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(normal.id to false))
			assertEquals(null, next())
			PrivateFavouritesIsolation.setDisabled(database, false)
			assertEquals(DiscordSuppression.PRIVATE, next())
		} finally {
			changes.cancel()
			PrivateFavouritesIsolation.setDisabled(database, false)
		}
	}

	@Test
	fun suggestionProjectionCountsNormalOnceAndDoesNotExposePrivateOnly() = runBlocking {
		val manga = SampleData.manga
		val normal = favouritesRepository.createCategory("Suggestions normal", ListSortOrder.NEWEST,
			isTrackerEnabled = false, isNewChaptersDownloadEnabled = false, isVisibleOnShelf = true,
			space = FavouriteSpace.NORMAL)
		val second = favouritesRepository.createCategory("Suggestions second", ListSortOrder.NEWEST,
			isTrackerEnabled = false, isNewChaptersDownloadEnabled = false, isVisibleOnShelf = true,
			space = FavouriteSpace.NORMAL)
		val privateCategory = favouritesRepository.createCategory("Suggestions private", ListSortOrder.NEWEST,
			isTrackerEnabled = false, isNewChaptersDownloadEnabled = false, isVisibleOnShelf = true,
			space = FavouriteSpace.PRIVATE)
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(normal.id to true, second.id to true), FavouriteSpace.NORMAL)
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(privateCategory.id to true), FavouriteSpace.PRIVATE)
		val dao = database.getSuggestionDao()
		dao.upsert(org.koitharu.kotatsu.suggestions.data.SuggestionEntity(manga.id, 1f))
		val initial = dao.observeDiscovery(emptySet()).first()
		assertEquals(1, initial.size)
		assertTrue(initial.single().inNormalLibrary)
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(normal.id to false), FavouriteSpace.NORMAL)
		assertTrue(dao.observeDiscovery(emptySet()).first().single().inNormalLibrary)
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(second.id to false), FavouriteSpace.NORMAL)
		assertTrue(dao.observeDiscovery(emptySet()).first().isEmpty())
		favouritesRepository.updateCategoryMemberships(listOf(manga), mapOf(privateCategory.id to false), FavouriteSpace.PRIVATE)
		assertFalse(dao.observeDiscovery(emptySet()).first().single().inNormalLibrary)
	}

	@Test
	fun migration50To51DefaultsExistingHistoryToNormalSpace() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val name = "private-history-space-migration"
		context.deleteDatabase(name)
		val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
			.name(name)
			.callback(object : SupportSQLiteOpenHelper.Callback(50) {
				override fun onCreate(db: SupportSQLiteDatabase) {
					db.execSQL(
						"""
						CREATE TABLE history (
							manga_id INTEGER NOT NULL PRIMARY KEY,
							created_at INTEGER NOT NULL,
							updated_at INTEGER NOT NULL,
							chapter_id INTEGER NOT NULL,
							page INTEGER NOT NULL,
							scroll REAL NOT NULL,
							percent REAL NOT NULL,
							deleted_at INTEGER NOT NULL,
							chapters INTEGER NOT NULL
						)
						""".trimIndent(),
					)
					db.execSQL(
						"INSERT INTO history(manga_id, created_at, updated_at, chapter_id, page, scroll, percent, deleted_at, chapters) " +
							"VALUES(1, 1, 2, 3, 0, 0, 0.5, 0, 10)",
					)
				}

				override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
			})
			.build()
		val helper = FrameworkSQLiteOpenHelperFactory().create(configuration)
		try {
			val sql = helper.writableDatabase
			Migration50To51().migrate(sql)
			sql.query("SELECT space FROM history WHERE manga_id = 1").use { cursor ->
				assertTrue(cursor.moveToFirst())
				assertEquals(FavouriteSpace.NORMAL.dbValue, cursor.getInt(0))
			}
			var hasSpaceIndex = false
			sql.query("PRAGMA index_list(`history`)").use { cursor ->
				val nameColumn = cursor.getColumnIndexOrThrow("name")
				while (cursor.moveToNext()) {
					if (cursor.getString(nameColumn) == "index_history_space") {
						hasSpaceIndex = true
						break
					}
				}
			}
			assertTrue(hasSpaceIndex)
		} finally {
			helper.close()
			context.deleteDatabase(name)
		}
	}

	@Test
	fun dualMembershipStaysPrivateInHistoryUntilPrivateMembershipIsRemoved() = runBlocking {
		val manga = SampleData.manga
		val normalCategory = favouritesRepository.createCategory(
			title = "Normal history regression",
			sortOrder = ListSortOrder.NEWEST,
			isTrackerEnabled = false,
			isNewChaptersDownloadEnabled = false,
			isVisibleOnShelf = true,
			space = FavouriteSpace.NORMAL,
		)
		val privateCategory = favouritesRepository.createCategory(
			title = "Private history regression",
			sortOrder = ListSortOrder.NEWEST,
			isTrackerEnabled = false,
			isNewChaptersDownloadEnabled = false,
			isVisibleOnShelf = true,
			space = FavouriteSpace.PRIVATE,
		)
		favouritesRepository.updateCategoryMemberships(
			mangas = listOf(manga),
			changes = mapOf(normalCategory.id to true),
			space = FavouriteSpace.NORMAL,
		)
		favouritesRepository.updateCategoryMemberships(
			mangas = listOf(manga),
			changes = mapOf(privateCategory.id to true),
			space = FavouriteSpace.PRIVATE,
		)

		val dao = database.getHistoryDao()
		dao.insert(
			HistoryEntity(
				mangaId = manga.id,
				createdAt = 1L,
				updatedAt = 2L,
				chapterId = 3L,
				page = 0,
				scroll = 0f,
				percent = 0.5f,
				deletedAt = 0L,
				chaptersCount = 10,
			),
		)

		assertTrue(dao.observeAll(ListSortOrder.NEWEST, emptySet(), 10).first().isEmpty())
		assertEquals(
			listOf(manga.id),
			dao.observeAllPrivate(ListSortOrder.NEWEST, emptySet(), 10).first().map { it.history.mangaId },
		)
		assertFalse(dao.findAllForSync().any { it.mangaId == manga.id })
		assertNotNull(dao.find(manga.id))

		favouritesRepository.updateCategoryMemberships(
			mangas = listOf(manga),
			changes = mapOf(privateCategory.id to false),
			space = FavouriteSpace.PRIVATE,
		)

		assertEquals(
			listOf(manga.id),
			dao.observeAll(ListSortOrder.NEWEST, emptySet(), 10).first().map { it.history.mangaId },
		)
	}
}
