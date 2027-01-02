package org.koitharu.kotatsu.bookmarks.domain

import androidx.room.Room
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Assert.assertNull
import org.koitharu.kotatsu.alternatives.domain.MigrateUseCase
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.details.data.MangaNotesRepository
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouriteCategoryEntity
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import javax.inject.Inject
import javax.inject.Provider
import androidx.room.withTransaction
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.SavedStateHandle
import org.koitharu.kotatsu.alternatives.domain.BookmarkMigrationException
import org.koitharu.kotatsu.alternatives.domain.MIGRATION_SESSION
import org.koitharu.kotatsu.alternatives.domain.migrationAccess
import org.koitharu.kotatsu.alternatives.domain.moveBookmarks
import org.koitharu.kotatsu.alternatives.domain.requireMigrationAccess
import org.koitharu.kotatsu.bookmarks.data.toEntity
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.backup.local.data.model.BookmarkBackup
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import java.time.Instant

/** Database-backed ownership regression: gesture removal must not touch Reader-owned pages. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class ChapterSwipeBookmarkRuntimeTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @Inject lateinit var databaseProvider: Provider<MangaDatabase>
    @Inject lateinit var migrateProvider: Provider<MigrateUseCase>
    @Inject lateinit var sessionProvider: Provider<PrivateFavouritesSession>
    @Inject lateinit var notesProvider: Provider<MangaNotesRepository>
    @Inject lateinit var dataProvider: Provider<MangaDataRepository>

    @Test fun scopedReplacementRejectsMissingAndRevokedGrantsBeforeAnyWrite() = runBlocking {
        hilt.inject()
        val database = databaseProvider.get()
        val notes = notesProvider.get()
        val normalA = 987901
        val normalB = 987902
        val privateCategory = 987903
        fun chapter(manga: Manga) = checkNotNull(manga.chapters).first()
        fun privateFavourite(id: Long) = PrivateFavouriteEntity(id, privateCategory.toLong(), 3, true, 20, 0)
        fun title(id: Long, source: String): Manga {
            val provider = MissingMangaSource(source)
            return SampleData.mangaDetails.copy(id = id, tags = emptySet(), source = provider, url = "/$id",
                publicUrl = "https://fixture.invalid/$id", chapters = listOf(MangaChapter(
                    id = id + 100, title = "Chapter 7", number = 7f, volume = 0,
                    url = "/$id/7", scanlator = null, uploadDate = 100, branch = "main", source = provider,
                )))
        }
        lateinit var session: PrivateFavouritesSession
        InstrumentationRegistry.getInstrumentation().runOnMainSync { session = sessionProvider.get() }
        val initiallyUnlocked = session.isUnlocked.value
        val marks = database.getBookmarksDao()
        val migrate = migrateProvider.get()
        for ((key, owner) in listOf(normalA to 0, normalB to 0, privateCategory to 1)) {
            database.getFavouriteCategoriesDao().upsert(FavouriteCategoryEntity(key, 1, 0, "Fixture", "NAME", false, false, true, 0, owner))
        }
        try {
            for (space in FavouriteSpace.entries) for (progress in listOf(false, true)) {
                val id = 996000L + 1000 * space.dbValue + if (progress) 10 else 0
                val from = title(id, "P5_OLD")
                val to = title(id + 1, "P5_NEW")
                for (book in listOf(from, to)) {
                    dataProvider.get().storeManga(book, replaceExisting = true, stripAppliedOverride = false, detailsFetched = true)
                }
                for (key in listOf(normalA, normalB)) {
                    database.getFavouritesDao().upsert(FavouriteEntity(id, key.toLong(), key - normalA, false, 10, 0))
                }
                database.getPrivateFavouritesDao().upsert(privateFavourite(id))
                notes.set(id, "Fixture note")
                val active = BookmarkEntity(id, 98, chapter(from).id, 3, 0, "", 10, .3f, "origin 🌿", space = space.dbValue)
                val other = active.copy(space = 1 - active.space, note = "keep")
                val existing = other.copy(mangaId = to.id, chapterId = chapter(to).id)
                marks.upsert(listOf(active, other, existing))
                session.unlock()
                val revoked = BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
                session.lock()
                session.unlock()
                val grant = BookmarkAccess.open(space, session)
                val missing = active.copy(pageId = 99, chapterId = -123)
                marks.insert(missing)
                for (access in listOf(null, revoked, grant)) {
                    val failure = runCatching { migrate(from, to, migrateProgress = progress, access = access) }
                    assertTrue(failure.exceptionOrNull() is BookmarkMigrationException)
                    assertEquals("Fixture note", notes.get(from.id))
                    assertNull(notes.get(to.id))
                    assertEquals(2, database.getFavouritesDao().findAllRaw(from.id).size)
                    assertTrue(database.getFavouritesDao().findAllRaw(to.id).isEmpty())
                    assertEquals(listOf(privateFavourite(from.id)), database.getPrivateFavouritesDao().findAllRaw(from.id))
                    assertEquals(setOf(active, missing), marks.findAll(from.id, active.space).toSet())
                    assertTrue(marks.findAll(to.id, active.space).isEmpty())
                }
                marks.delete(missing)
                migrate(from, to, migrateProgress = progress, access = grant)
                assertEquals(listOf(active.copy(mangaId = to.id, chapterId = chapter(to).id)), marks.findAll(to.id, active.space))
                assertTrue(marks.findAll(from.id, active.space).isEmpty())
                assertEquals(listOf(other), marks.findAll(from.id, other.space))
                assertEquals(listOf(existing), marks.findAll(to.id, other.space))
            }
        } finally {
            if (!initiallyUnlocked) session.lock()
            for (id in listOf(996000L, 996010L, 997000L, 997010L)) for (key in listOf(id, id + 1)) {
                notes.set(key, null)
                database.getMangaDao().find(key)?.let { database.getMangaDao().delete(listOf(it.manga)) }
                database.openHelper.writableDatabase.execSQL("DELETE FROM bookmark_deletions WHERE manga_id = ?", arrayOf(key))
            }
            database.openHelper.writableDatabase.execSQL("DELETE FROM favourite_categories WHERE category_id IN (987901,987902,987903)")
        }
    }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val manga get() = SampleData.mangaDetails
    private val chapterId get() = requireNotNull(manga.chapters).first().id

    private suspend fun withSession(block: suspend (MangaDatabase, PrivateFavouritesSession) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var session: PrivateFavouritesSession
        instrumentation.runOnMainSync {
            session = PrivateFavouritesSession(PrivateFavouritesSecurityStore(context))
            session.unlock()
        }
        try {
            block(db, session)
        } finally {
            instrumentation.runOnMainSync { ProcessLifecycleOwner.get().lifecycle.removeObserver(session) }
            db.close()
        }
    }

    @Test
    fun concurrentSpacesKeepPositionsLabelsHighlightsUndoAndExpiredWritesSeparate() = runTest {
        withSession { db, session ->
            val repo = BookmarksRepository(db)
            val normal = bookmark(42, 5).copy(scroll = 25, note = "normal")
            val grant = BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
            val text = "مرحبا 🌱 吾 & < >".repeat(512)
            val secret = normal.copy(access = grant, page = 8, scroll = 678, note = text, imageUrl = epubHighlightUrl(32, text))
            listOf(secret, normal).map { async(Dispatchers.IO) { repo.addBookmark(it) } }.awaitAll()
            suspend fun read(access: BookmarkAccess) = repo.observeBookmarks(manga, access).first()
            assertEquals(normal, read(normal.access).single())
            assertEquals(text, read(grant).single().epubHighlight?.text)
            assertEquals(secret, read(grant).single())
            repo.updateBookmarkNote(normal, "edit")
            assertEquals(secret, read(grant).single())
            val undo = repo.removeBookmarks(listOf(secret))
            assertTrue(read(grant).isEmpty())
            assertEquals("edit", read(normal.access).single().note)
            assertTrue(db.getBookmarksDao().normalDeletions().isEmpty())
            undo.reverse()
            val restored = read(grant).single()
            assertEquals(secret, restored.copy(updatedAt = 0))
            assertEquals("edit", db.getBookmarksDao().dump().first().second.single().note)
            val expired = repo.removeBookmarks(listOf(restored))
            session.lock()
            session.unlock()
            assertTrue(runCatching { expired.reverse() }.isFailure)
            assertTrue(runCatching { repo.addBookmark(secret) }.isFailure)
            assertTrue(runCatching { repo.updateBookmarkNote(secret, "stale") }.isFailure)
            assertTrue(read(grant).isEmpty())
            assertTrue(read(BookmarkAccess.open(FavouriteSpace.PRIVATE, session)).isEmpty())
            assertEquals("edit", read(normal.access).single().note)
        }
    }

    @Test
    fun bulkSelectionTracksTitlesAcrossReorderAndRejectsExpiredBackgroundWork() = runTest {
        withSession { db, session ->
            val repo = BookmarksRepository(db)
            val grant = BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
            val a = bookmark(101, 5).copy(access = grant)
            val b = a.copy(manga = manga.copy(id = manga.id + 1))
            val c = b.copy(pageId = 70, page = 6)
            val normal = a.copy(access = BookmarkAccess.normal)
            for (mark in listOf(a, b, c, normal)) repo.addBookmark(mark)
            val selection = BookmarkSelectionIds()
            val initial = selection.assign(listOf(a, b, c)).filterIsInstance<Bookmark>()
            assertEquals(3, initial.map { it.selectionId }.toSet().size)
            val selected = selection.assign(listOf(c, b, a)).selectedBookmarks(setOf(initial.first().selectionId))
            val undo = repo.removeBookmarks(selected)
            assertEquals(2, db.getBookmarksDao().count(1))
            assertEquals(1, db.getBookmarksDao().count(0))
            assertTrue(db.getBookmarksDao().findAll(a.manga.id, 1).isEmpty())
            val clock = PrivateFavouritesSession::class.java.getDeclaredField("backgroundedAtElapsedRealtime")
            clock.isAccessible = true
            clock.set(session, android.os.SystemClock.elapsedRealtime() - 31_000L)
            assertTrue(runCatching { repo.updateBookmarkNote(b, "late") }.isFailure)
            assertTrue(runCatching { undo.reverse() }.isFailure)
            assertEquals(2, db.getBookmarksDao().count(1))
            assertEquals(normal.toEntity(), db.getBookmarksDao().findAll(manga.id, 0).single())
        }
    }

    @Test
    fun migrationRejectsMissingOrStaleOriginAndRollsBackPartialMappingAndCollisions() = runTest {
        withSession { db, session ->
            val dao = db.getBookmarksDao()
            val repo = BookmarksRepository(db)
            val dest = manga.id + 1
            val source = bookmark(741, 3)
            repo.addBookmark(source)
            repo.addBookmark(source.copy(manga = manga.copy(id = dest), pageId = 99, page = 22))
            val state = mapOf(EXTRA_FAVOURITE_SPACE to 1, MIGRATION_SESSION to session.migrationSession)
            val access = SavedStateHandle(state).migrationAccess(session).requireMigrationAccess()
            assertTrue(SavedStateHandle().migrationAccess(session) == null)
            assertTrue(SavedStateHandle(mapOf(EXTRA_FAVOURITE_SPACE to 2)).migrationAccess(session) == null)
            repo.addBookmark(source.copy(access = access, note = "vault"))
            val second = source.copy(pageId = 742, chapterId = 963, page = 17)
            repo.addBookmark(second)
            val before = dao.findAll(manga.id, 0).toSet()
            suspend fun attempt(origin: BookmarkAccess?, chapters: Map<Long, Long>) = runCatching {
                db.withTransaction {
                    dao.moveBookmarks(manga.id, dest, origin.requireMigrationAccess(), chapters)
                }
            }
            val partial = mapOf(chapterId to 422L)
            val full = partial + (963L to 423L)
            assertTrue(attempt(null, full).exceptionOrNull() is BookmarkMigrationException)
            assertTrue(attempt(source.access, partial).exceptionOrNull() is BookmarkMigrationException)
            assertEquals(before, dao.findAll(manga.id, 0).toSet())
            assertTrue(dao.normalDeletions().isEmpty())
            val conflict = source.copy(manga = manga.copy(id = dest), chapterId = 422, note = "different")
            repo.addBookmark(conflict)
            assertTrue(attempt(source.access, full).exceptionOrNull() is BookmarkMigrationException)
            assertEquals(before, dao.findAll(manga.id, 0).toSet())
            assertEquals(conflict.toEntity(), dao.findForMangaPage(dest, 741, 0))
            session.lock()
            session.unlock()
            assertTrue(SavedStateHandle(state).migrationAccess(session) == null)
            assertTrue(attempt(access, full).exceptionOrNull() is BookmarkMigrationException)
            assertEquals("vault", dao.findAll(manga.id, 1).single().note)
            val grant = BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
            attempt(grant, full).getOrThrow()
            assertEquals(before, dao.findAll(manga.id, 0).toSet())
            assertEquals(conflict.toEntity(), dao.findForMangaPage(dest, 741, 0))
            val privateTarget = dao.findAll(dest, 1).single()
            assertEquals("vault", privateTarget.note)
            assertTrue(dao.findAll(manga.id, 1).isEmpty())
            repo.removeBookmarks(listOf(conflict))
            repo.addBookmark(source.copy(access = grant, note = "keep"))
            attempt(source.access, full).getOrThrow()
            assertEquals("keep", dao.findAll(manga.id, 1).single().note)
            assertEquals(privateTarget, dao.findAll(dest, 1).single())
            assertTrue(dao.findAll(manga.id, 0).isEmpty())
            assertEquals(422L, dao.findForMangaPage(dest, 741, 0)?.chapterId)
        }
    }

    @Test
    fun orderedPagesAndCountsAreScopedBeforeLimit() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        try {
            val dao = db.getBookmarksDao()
            BookmarksRepository(db).addBookmark(bookmark(0, 0).copy(percent = 0f))
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                for (space in 0..1) sql.execSQL("""WITH RECURSIVE n(x) AS
                    (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x < 20000)
                    INSERT INTO bookmarks(manga_id,page_id,chapter_id,page,scroll,image,created_at,percent,space)
                    SELECT ${manga.id},x,$chapterId,x,7,'',1,x/20000.0,$space FROM n""")
            }
            for (space in 0..1) {
                val start = android.os.SystemClock.elapsedRealtimeNanos()
                assertEquals(20001 - space, dao.count(space))
                for (offset in listOf(0, 60, 19000)) {
                    val rows = dao.observe(space, 60, offset).first().values.single()
                    assertTrue(rows.all { it.space == space })
                    assertEquals((offset + space until offset + space + 60).toList(), rows.map { it.page })
                }
                android.util.Log.i("BookmarkTest", "space=$space count+3pages_ns=${android.os.SystemClock.elapsedRealtimeNanos() - start}")
            }
        } finally { db.close() }
    }

    private fun bookmark(pageId: Long, index: Int) = Bookmark(
        access = BookmarkAccess.normal,
        manga = manga,
        pageId = pageId,
        chapterId = chapterId,
        page = index,
        scroll = 0,
        imageUrl = "https://example.com/page/$pageId",
        createdAt = Instant.EPOCH,
        percent = 0.1f,
    )

    @Test
    fun swipeRemovalPreservesReaderBookmarksInSameChapter() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        try {
            val repo = BookmarksRepository(database)
            val manual = bookmark(501L, 2)
            val swipe = bookmark(502L, 7)
            repo.addBookmark(manual)
            assertEquals(SwipeBookmarkWriteResult.ADDED, repo.addSwipeBookmark(swipe))
            val before = repo.observeBookmarks(manga, BookmarkAccess.normal).first()
            assertEquals(2, before.size)
            assertTrue(before.any { it.pageId == 501L && it.origin == BOOKMARK_ORIGIN_READER })
            assertTrue(before.any { it.pageId == 502L && it.origin == BOOKMARK_ORIGIN_DETAILS_SWIPE })
            assertTrue(repo.removeSwipeBookmark(manga.id, chapterId, BookmarkAccess.normal))
            val after = repo.observeBookmarks(manga, BookmarkAccess.normal).first()
            assertEquals(listOf(501L), after.map { it.pageId })
            assertFalse(repo.removeSwipeBookmark(manga.id, chapterId, BookmarkAccess.normal))
        } finally {
            database.close()
        }
    }

    @Test
    fun samePageReaderBookmarkCannotBeHijacked() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        try {
            val repo = BookmarksRepository(database)
            val manual = bookmark(601L, 4)
            repo.addBookmark(manual)
            assertEquals(SwipeBookmarkWriteResult.PAGE_ALREADY_BOOKMARKED, repo.addSwipeBookmark(manual))
            assertFalse(repo.removeSwipeBookmark(manga.id, chapterId, BookmarkAccess.normal))
            assertEquals(BOOKMARK_ORIGIN_READER, repo.observeBookmarks(manga, BookmarkAccess.normal).first().single().origin)
        } finally {
            database.close()
        }
    }

    @Test
    fun annotatingSwipeBookmarkPromotesItToReaderOwnership() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        try {
            val repo = BookmarksRepository(database)
            val swipe = bookmark(701L, 3)
            assertEquals(SwipeBookmarkWriteResult.ADDED, repo.addSwipeBookmark(swipe))
            repo.updateBookmarkNote(swipe, "Saved in Reader")
            assertFalse(repo.removeSwipeBookmark(manga.id, chapterId, BookmarkAccess.normal))
            val kept = repo.observeBookmarks(manga, BookmarkAccess.normal).first().single()
            assertEquals(BOOKMARK_ORIGIN_READER, kept.origin)
            assertEquals("Saved in Reader", kept.note)
        } finally {
            database.close()
        }
    }

    @Test
    fun backupRoundTripKeepsGestureOriginAndLegacyDefaultsToReader() {
        val data = BookmarkBackup.Item(
            mangaId = manga.id,
            pageId = 801L,
            chapterId = chapterId,
            page = 5,
            scroll = 0,
            imageUrl = "page.png",
            createdAt = 10L,
            percent = 0.2f,
            origin = BOOKMARK_ORIGIN_DETAILS_SWIPE,
        )
        val json = Json.encodeToString(BookmarkBackup.Item.serializer(), data)
        val restored = Json.decodeFromString(BookmarkBackup.Item.serializer(), json)
        assertEquals(BOOKMARK_ORIGIN_DETAILS_SWIPE, restored.toEntity().origin)
        val oldJson = """{"manga_id":1,"page_id":801,"chapter_id":5,"page":0,"scroll":0,"image_url":"page.png","created_at":10,"percent":0.2}"""
        val legacy = Json.decodeFromString(BookmarkBackup.Item.serializer(), oldJson)
        assertEquals(BOOKMARK_ORIGIN_READER, legacy.toEntity().origin)
    }

    @Test
    fun simultaneousAddsCannotCreateTwoGestureBookmarks() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        try {
            val repo = BookmarksRepository(database)
            val swipe = bookmark(901L, 6)
            val results = listOf(
                async(Dispatchers.Default) { repo.addSwipeBookmark(swipe) },
                async(Dispatchers.Default) { repo.addSwipeBookmark(swipe) },
            ).awaitAll()
            assertEquals(
                setOf(SwipeBookmarkWriteResult.ADDED, SwipeBookmarkWriteResult.ALREADY_SWIPED),
                results.toSet(),
            )
            assertEquals(1, repo.observeBookmarks(manga, BookmarkAccess.normal).first().size)
        } finally {
            database.close()
        }
    }
}
