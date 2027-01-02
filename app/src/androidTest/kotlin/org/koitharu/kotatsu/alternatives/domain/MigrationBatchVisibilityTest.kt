package org.koitharu.kotatsu.alternatives.domain

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.details.data.ChapterPersonalEntity
import org.koitharu.kotatsu.details.data.ChapterPersonalKey
import org.koitharu.kotatsu.details.data.MangaNotesRepository
import org.koitharu.kotatsu.favourites.data.*
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.kotatsumigration.domain.KotatsuMangaMigrator
import org.koitharu.kotatsu.kotatsumigration.domain.KotatsuMigrationManager
import org.koitharu.kotatsu.kotatsumigration.domain.KotatsuMigrationRatingSpaceException
import org.koitharu.kotatsu.kotatsumigration.domain.MigrationState
import org.koitharu.kotatsu.kotatsumigration.domain.MigrationSummary
import org.koitharu.kotatsu.mihon.model.mihonMangaId
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Provider

class MigrationBatchVisibilityTest {
	private val context = InstrumentationRegistry.getInstrumentation().targetContext
	private fun category(id: Int, space: Int) = FavouriteCategoryEntity(id, 1, 0, "Fixture", "NAME", false, false, true, 0, space)

	@Test fun scopedRatingTransferPreservesConflictsAndTheOtherRoom() = runTest {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		lateinit var session: PrivateFavouritesSession
		instrumentation.runOnMainSync {
			session = PrivateFavouritesSession(PrivateFavouritesSecurityStore(context))
			session.onStart(ProcessLifecycleOwner.get())
			session.unlock()
		}
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val first = SampleData.chapter.copy(id = 1, url = "/first")
			val second = first.copy(id = 2, url = "/second")
			val old = SampleData.manga.copy(id = 10, chapters = listOf(first, second))
			val newFirst = first.copy(id = 3, url = "/new-first")
			val newSecond = second.copy(id = 4, url = "/new-second")
			val replacement = old.copy(id = 20, chapters = listOf(newFirst, newSecond))
			database.getMangaDao().upsert(old.toEntity())
			database.getMangaDao().upsert(replacement.toEntity())
			val ratings = database.getChapterRatingsDao()
			val firstKey = ChapterPersonalKey.of(first)
			val secondKey = ChapterPersonalKey.of(second)
			val newFirstKey = ChapterPersonalKey.of(newFirst)
			val newSecondKey = ChapterPersonalKey.of(newSecond)
			ratings.edit(old.id, 0, firstKey, 3)
			ratings.edit(old.id, 0, secondKey, 2)
			ratings.edit(old.id, 1, firstKey, 5)
			ratings.edit(old.id, 1, secondKey, 4)
			ratings.edit(replacement.id, 1, newFirstKey, 1)
			val normal = BookmarkAccess.normal
			val privateAccess = BookmarkAccess.open(FavouriteSpace.PRIVATE, session)
			database.withTransaction {
				assertTrue(database.transferChapterRatings(old, replacement, mapOf(1L to 3L, 2L to 3L), normal))
			}
			assertNull(ratings.find(replacement.id, 0, newFirstKey.source, newFirstKey.url))
			database.withTransaction {
				assertTrue(database.transferChapterRatings(old, replacement, mapOf(1L to 3L), normal))
				assertTrue(database.transferChapterRatings(old, replacement, mapOf(1L to 3L, 2L to 4L), privateAccess))
			}
			assertEquals(3, ratings.find(replacement.id, 0, newFirstKey.source, newFirstKey.url)?.rating)
			assertEquals(2, ratings.find(old.id, 0, secondKey.source, secondKey.url)?.rating)
			assertEquals(1, ratings.find(replacement.id, 1, newFirstKey.source, newFirstKey.url)?.rating)
			assertEquals(5, ratings.find(old.id, 1, firstKey.source, firstKey.url)?.rating)
			assertEquals(4, ratings.find(replacement.id, 1, newSecondKey.source, newSecondKey.url)?.rating)
			assertNull(ratings.find(old.id, 1, secondKey.source, secondKey.url)?.rating)
		} finally {
			instrumentation.runOnMainSync { ProcessLifecycleOwner.get().lifecycle.removeObserver(session) }
			database.close()
		}
	}

	@Test fun unscopedConversionKeepsRatedTitlesAndStillConvertsUnratedTitles() = runTest {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val oldSource = MissingMangaSource("RATING_CONVERSION_SOURCE")
			val target = MissingMangaSource("MIHON_RATING_CONVERSION_TARGET")
			val withChapterRating = SampleData.manga.copy(id = 985041L, source = oldSource, url = "/rated", chapters = null)
			val withTrackerScore = SampleData.manga.copy(id = 985042L, source = oldSource, url = "/tracked", chapters = null)
			val unrated = SampleData.manga.copy(id = 985043L, source = oldSource, url = "/unrated", chapters = null)
			val dao = database.getMangaDao()
			for (manga in listOf(withChapterRating, withTrackerScore, unrated)) dao.upsert(manga.toEntity())
			val personal = database.getChapterPersonalDao()
			val scrobbling = database.getScrobblingDao()
			val key = ChapterPersonalKey(oldSource.name, "/chapter")
			database.getChapterRatingsDao().edit(withChapterRating.id, FavouriteSpace.PRIVATE.dbValue, key, 4)
			personal.upsert(ChapterPersonalEntity(unrated.id, oldSource.name, "/chapter", null, null))
			scrobbling.upsert(ScrobblingEntity(1, 2, withTrackerScore.id, 3L, null, 5, null, 0.8f))
			scrobbling.upsert(ScrobblingEntity(1, 3, unrated.id, 4L, null, 6, null, 0f))

			val data = MangaDataRepository(database, Provider { error("unused") }, Provider { error("unused") })
			val migrate = KotatsuMangaMigrator(data, database, AppSettings(context), MangaNotesRepository(context))
			for (manga in listOf(withChapterRating, withTrackerScore)) {
				assertTrue(runCatching { migrate(manga, target) }.exceptionOrNull() is KotatsuMigrationRatingSpaceException)
				assertNotNull(dao.find(manga.id))
				assertNull(dao.find(mihonMangaId(target.name, manga.url)))
			}
			assertEquals(4, database.getChapterRatingsDao().find(withChapterRating.id, 1, key.source, key.url)?.rating)
			assertEquals(0.8f, checkNotNull(scrobbling.find(1, withTrackerScore.id)).rating, 0f)
			val destinationId = mihonMangaId(target.name, unrated.url)
			scrobbling.upsert(ScrobblingEntity(1, 9, destinationId, 8L, null, 2, null, 0.7f))
			assertEquals(destinationId, migrate(unrated, target))
			assertNull(dao.find(unrated.id))
			assertEquals(8L, scrobbling.find(1, destinationId)?.targetId)
			assertEquals(0.7f, checkNotNull(scrobbling.find(1, destinationId)).rating, 0f)
		} finally {
			database.close()
		}
	}

	@Test fun missingLocalCleanupDeletesOnlyTitlesWithoutRatings() = runTest {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val dao = database.getMangaDao()
			val personal = database.getChapterPersonalDao()
			val rated = 985044L
			val unrated = 985045L
			for (id in listOf(rated, unrated)) dao.upsert(SampleData.manga.copy(id = id, source = LocalMangaSource).toEntity())
			val rating = ChapterPersonalEntity(rated, LocalMangaSource.name, "/chapter", 5, null)
			personal.upsert(rating)
			personal.upsert(ChapterPersonalEntity(unrated, LocalMangaSource.name, "/chapter", null, null))

			dao.cleanupMissingLocal(listOf(rated, unrated), LocalMangaSource.name)

			assertNotNull(dao.find(rated))
			assertEquals(rating, personal.find(rated, LocalMangaSource.name, "/chapter"))
			assertNull(dao.find(unrated))
		} finally {
			database.close()
		}
	}

	@Test fun cancelledLibraryEntryRollsBackAndRetriesWithoutMixingSpaces() = runBlocking {
		val cancelAtDelete = AtomicReference<Job?>()
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java)
			.setQueryCallback(RoomDatabase.QueryCallback { sql, _ ->
				// Cancel synchronously at the last write, after both membership copies.
				if (sql.replace("`", "").startsWith("DELETE FROM manga WHERE", ignoreCase = true)) {
					cancelAtDelete.getAndSet(null)?.cancel()
				}
			}, Executor { it.run() })
			.build()
		val old = SampleData.manga.copy(
			id = 985031L, source = MissingMangaSource("MIGRATION_OLD"), url = "/fixture/985031", chapters = null,
		)
		val target = MissingMangaSource("LN_MIGRATION_FIXTURE")
		val newId = mihonMangaId(target.name, old.url)
		val notes = MangaNotesRepository(context)
		val settings = AppSettings(context)
		val data = MangaDataRepository(database, Provider { error("unused") }, Provider { error("unused") })
		val migrate = KotatsuMangaMigrator(data, database, settings, notes)
		val manager = KotatsuMigrationManager()
		val dao = database.getMangaDao()
		suspend fun verifyEntry(id: Long) {
			assertEquals(listOf(985131L), database.getFavouritesDao().findAllRaw(id).map { it.categoryId })
			assertEquals(listOf(985132L), database.getPrivateFavouritesDao().findAllRaw(id).map { it.categoryId })
			assertEquals("fixture", notes.get(id))
			assertEquals(mapOf(7L to true), settings.getChapterReadOverrides(id, FavouriteSpace.NORMAL))
			assertEquals(mapOf(7L to false), settings.getChapterReadOverrides(id, FavouriteSpace.PRIVATE))
		}
		try {
			dao.upsert(old.toEntity())
			database.getFavouriteCategoriesDao().upsert(category(985131, 0))
			database.getFavouriteCategoriesDao().upsert(category(985132, 1))
			database.getFavouritesDao().upsert(FavouriteEntity(old.id, 985131, 0, false, 1, 0))
			database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(old.id, 985132, 0, false, 1, 0))
			notes.set(old.id, "fixture")
			settings.setChapterReadOverrides(old.id, mapOf(7L to true), FavouriteSpace.NORMAL)
			settings.setChapterReadOverrides(old.id, mapOf(7L to false), FavouriteSpace.PRIVATE)
			val job = launch {
				manager.runMigration {
					cancelAtDelete.set(currentCoroutineContext().job)
					migrate(old, target)
					error("Cancelled entry returned normally")
				}
			}
			job.join()
			assertTrue(job.isCancelled)
			assertEquals(MigrationState.Cancelled, manager.state.value)
			assertNull(manager.onCompleted.value)
			assertNull(dao.find(newId))
			assertNull(notes.get(newId))
			verifyEntry(old.id)
			assertEquals(listOf(old.id), dao.findLegacyMangaWithUserData().map { it.id })
			manager.runMigration {
				assertEquals(newId, migrate(old, target))
				MigrationSummary(1, 1, 0, emptySet())
			}
			assertNull(dao.find(old.id))
			assertTrue(dao.findLegacyMangaWithUserData().isEmpty())
			verifyEntry(newId)
		} finally {
			database.close()
			for (id in listOf(old.id, newId)) {
				notes.set(id, null)
				for (space in FavouriteSpace.entries) settings.setChapterReadOverrides(id, emptyMap(), space)
			}
		}
	}

	@Test fun projectionAndAdmissionFollowLiveNormalPrivateAndIsolationState() = runTest {
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val id = 985001L
			database.getMangaDao().upsert(SampleData.manga.copy(id = id, source = MissingMangaSource("BATCH_OLD")).toEntity())
			database.getFavouriteCategoriesDao().upsert(category(985101, 0))
			database.getFavouriteCategoriesDao().upsert(category(985102, 1))
			database.getFavouritesDao().upsert(FavouriteEntity(id, 985101, 0, false, 1, 0))
			assertTrue(database.getMangaDao().isMigrationEntryVisible(id))
			assertEquals(listOf(id), database.getMangaDao().observeLibraryMangaBySources(listOf("BATCH_OLD")).first().map { it.manga.id })
			database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(id, 985102, 0, false, 1, 0))
			assertTrue(database.getPrivateFavouritesDao().observePrivateOnlyIds().first().isEmpty())
			database.getFavouritesDao().delete(id)
			assertFalse(database.getMangaDao().isMigrationEntryVisible(id))
			assertTrue(database.getMangaDao().observeLibraryMangaBySources(listOf("BATCH_OLD")).first().isEmpty())
			assertEquals(listOf(id), database.getPrivateFavouritesDao().observePrivateOnlyIds().first())
			// Existing isolation-disabled semantics stay unchanged; Private-only is then public by choice.
			database.getFavouriteCategoriesDao().upsert(category(-2147483000, -1))
			assertTrue(database.getPrivateFavouritesDao().observePrivateOnlyIds().first().isEmpty())
		} finally { database.close() }
	}
    @Test fun historyOnlyIsNotAnActiveNormalMigrationCandidateOrExecutableBatch() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        val sourceName = "MISSING_EXTENSION_HISTORY_ONLY"
        val mangaId = 985011L
        try {
            val manga = SampleData.manga.copy(id = mangaId, source = MissingMangaSource(sourceName))
            database.getMangaDao().upsert(manga.toEntity())
            database.getHistoryDao().insert(
                org.koitharu.kotatsu.history.data.HistoryEntity(mangaId, 1, 2, 0L, 3, 0.2f, 0.5f, 0, 4, space = 0),
            )
            // The legacy history-inclusive query intentionally remains unchanged.
            assertTrue(database.getMangaDao().isMigrationEntryVisible(mangaId))
            assertFalse(database.getMangaDao().isNormalMigrationFavourite(mangaId))
            assertTrue(database.getMangaDao().observeNormalMigrationFavouritesBySources(listOf(sourceName)).first().isEmpty())
            assertTrue(database.getMangaDao().observeNormalMigrationSourceUsage().first().none { it.source == sourceName })

            val destination = MigrationSelection("DESTINATION", 985012L, "stale-selection")
            val blocked = MigrationBatchPolicy.process(
                MigrationBatchRequest(mangaId, sourceName, MigrationBatchAction.MIGRATE, destination),
                canAccess = { database.getMangaDao().isNormalMigrationFavourite(mangaId) },
                discover = { error("Stale migration must not search") },
                migrate = { error("Stale migration must not transfer") },
            )
            assertEquals(MigrationBatchStatus.INTERRUPTED, blocked.status)
            val blockedCheck = MigrationBatchPolicy.process(
                MigrationBatchRequest(mangaId, sourceName, MigrationBatchAction.CHECK),
                canAccess = { database.getMangaDao().isNormalMigrationFavourite(mangaId) },
                discover = { error("History-only must not become READY") },
                migrate = { error("History-only must not migrate") },
            )
            assertEquals(MigrationBatchStatus.INTERRUPTED, blockedCheck.status)
            assertNotNull(database.getHistoryDao().findIncludingDeleted(mangaId, 0))
            assertNull(database.getMangaDao().preservedDestination(mangaId))
            assertFalse(database.getMangaDao().isNormalMigrationFavourite(mangaId))
        } finally {
            database.close()
        }
    }

    @Test fun missingExtensionNormalFavouriteRemainsEligibleAndPrivateOnlyRemainsHidden() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
        try {
            val old = 985021L
            val privateOnly = 985022L
            val sourceName = "MIHON_MISSING_EXTENSION_SOURCE"
            for (id in listOf(old, privateOnly)) {
                database.getMangaDao().upsert(
                    SampleData.manga.copy(id = id, source = MissingMangaSource(sourceName)).toEntity(),
                )
            }
            database.getFavouriteCategoriesDao().upsert(category(985121, 0))
            database.getFavouriteCategoriesDao().upsert(category(985122, 1))
            database.getFavouritesDao().upsert(FavouriteEntity(old, 985121, 0, false, 1, 0))
            database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(privateOnly, 985122, 0, false, 1, 0))
            val dao = database.getMangaDao()
            assertTrue(dao.isNormalMigrationFavourite(old))
            assertFalse(dao.isNormalMigrationFavourite(privateOnly))
            assertEquals(listOf(old), dao.observeNormalMigrationFavouritesBySources(listOf(sourceName))
                .first().map { it.manga.id })
            assertEquals(1, dao.observeNormalMigrationSourceUsage().first()
                .single { it.source == sourceName }.mangaCount)

            // Disabling isolation does not silently promote Private ownership to Normal.
            database.getFavouriteCategoriesDao().upsert(category(-2147483000, -1))
            assertFalse(dao.isNormalMigrationFavourite(privateOnly))
            assertEquals(listOf(old), dao.observeNormalMigrationFavouritesBySources(listOf(sourceName))
                .first().map { it.manga.id })
        } finally {
            database.close()
        }
    }

}
