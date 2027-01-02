package org.koitharu.kotatsu.details.data

import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.nav.RatingRoute
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace

@RunWith(AndroidJUnit4::class)
class ChapterRatingIsolationTest {

	@Test
	fun scopedEditsAndReplayDoNotOverwriteTheOtherRoomOrNotes() = runBlocking {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build().use { database ->
			val manga = SampleData.manga
			val key = ChapterPersonalKey(manga.source.name, "/fixture")
			database.getMangaDao().upsert(manga.toEntity())
			val ratings = database.getChapterRatingsDao()
			val repository = ChapterPersonalRepository(database)

			listOf(
				launch { ratings.edit(manga.id, FavouriteSpace.NORMAL.dbValue, key, 2) },
				launch { ratings.edit(manga.id, FavouriteSpace.PRIVATE.dbValue, key, 5) },
				launch {
					repository.set(manga, key, null, "Normal note", BookmarkAccess.normal, ratingChanged = false)
					database.getReadingNotesDao().edit(manga.id, key.source, key.url, FavouriteSpace.PRIVATE.dbValue, "Private note")
				},
			).joinAll()
			val oldNormal = checkNotNull(ratings.find(manga.id, 0, key.source, key.url))
			assertEquals(2, oldNormal.rating)
			assertEquals(5, ratings.find(manga.id, 1, key.source, key.url)?.rating)
			assertNull(repository.get(manga.id, key, BookmarkAccess.normal).rating)
			repository.set(
				manga, key, null, "stale editor value", BookmarkAccess.normal,
				ratingsAllowed = true, noteChanged = false,
			)
			ratings.restore(oldNormal)
			assertNull(ratings.find(manga.id, 0, key.source, key.url)?.rating)
			assertEquals(5, ratings.find(manga.id, 1, key.source, key.url)?.rating)
			assertEquals("Normal note", repository.get(manga.id, key, BookmarkAccess.normal).note)
			assertEquals("Private note", database.getReadingNotesDao().find(manga.id, key.source, key.url, 1)?.text)
		}
	}

	@Test
	fun routeProofIsIndependentOfLegacyNavigationExtras() {
		val old = SavedStateHandle(mapOf(EXTRA_FAVOURITE_SPACE to FavouriteSpace.NORMAL.dbValue))
		assertNull(RatingRoute.read(old))
		val forged = SavedStateHandle(mapOf("personal_rating_route" to android.os.Binder()))
		assertNull(RatingRoute.read(forged))
		FavouriteSpace.entries.forEach { space ->
			RatingRoute.write(old, space)
			assertEquals(space, RatingRoute.read(old))
		}
	}
}
