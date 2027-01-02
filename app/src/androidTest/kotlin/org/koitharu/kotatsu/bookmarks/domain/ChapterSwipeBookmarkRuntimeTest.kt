package org.koitharu.kotatsu.bookmarks.domain

import androidx.room.Room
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
@RunWith(AndroidJUnit4::class)
class ChapterSwipeBookmarkRuntimeTest {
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
