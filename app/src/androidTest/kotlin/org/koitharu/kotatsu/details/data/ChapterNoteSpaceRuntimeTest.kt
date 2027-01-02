package org.koitharu.kotatsu.details.data

import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession

@RunWith(AndroidJUnit4::class)
class ChapterNoteSpaceRuntimeTest {

	@Test
	fun sameChapterKeepsNotesSeparateAndRatingSharedAcrossLockAndReplay() = runTest {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val context = instrumentation.targetContext
		val db = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		lateinit var session: PrivateFavouritesSession
		instrumentation.runOnMainSync {
			session = PrivateFavouritesSession(PrivateFavouritesSecurityStore(context))
			session.unlock()
		}
		try {
			val repository = ChapterPersonalRepository(db)
			val dao = db.getReadingNotesDao()
			val normal = BookmarkAccess.normal
			val vault = BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
			val manga = SampleData.mangaDetails
			val key = ChapterPersonalKey.of(SampleData.chapter)
			val secret = "أهلاً 🌱\nOnly in Private".repeat(30)
			val normalWrite = async(Dispatchers.IO) { repository.set(manga, key, 4, "Normal note", normal) }
			val privateWrite = async(Dispatchers.IO) { repository.set(manga, key, 4, secret, vault) }
			normalWrite.await()
			privateWrite.await()
			assertEquals(ChapterPersonalMetadata(4, "Normal note"), repository.observe(manga.id, normal).first()[key])
			assertEquals(ChapterPersonalMetadata(4, secret), repository.observe(manga.id, vault).first()[key])
			assertEquals("Normal note", db.getChapterPersonalDao().findAll(listOf(manga.id)).single().note)
			assertEquals(1, dao.count(1))
			val archived = dao.list(1, 1, 0).single()
			assertTrue(archived.createdAt > 0)
			assertTrue(dao.list(0, 1, 0).isEmpty())
			repository.set(manga, key, 4, null, vault)
			dao.restore(archived)
			assertNull(repository.get(manga.id, key, vault).note)
			assertEquals("Normal note", repository.get(manga.id, key, normal).note)
			session.lock()
			session.unlock()
			assertTrue(runCatching { repository.set(manga, key, 1, "old draft", vault) }.isFailure)
			assertTrue(repository.observe(manga.id, vault).first().isEmpty())
			assertEquals(ChapterPersonalMetadata(4, "Normal note"), repository.get(manga.id, key, normal))
		} finally {
			instrumentation.runOnMainSync { ProcessLifecycleOwner.get().lifecycle.removeObserver(session) }
			db.close()
		}
	}
}
