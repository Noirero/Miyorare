package org.koitharu.kotatsu.favourites

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.backup.local.data.LocalBackupRepository
import org.koitharu.kotatsu.backup.local.data.model.CategoryBackup
import org.koitharu.kotatsu.backup.local.data.model.CategorySetBackup
import org.koitharu.kotatsu.backup.local.data.model.MangaBackup
import org.koitharu.kotatsu.backup.local.domain.BackupSection
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.IsolatedPreferencesContext
import org.koitharu.kotatsu.favourites.data.*
import org.koitharu.kotatsu.favourites.domain.*
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesProtection
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.stats.data.StatsEntity
import org.koitharu.kotatsu.sync.data.SyncSettings
import org.koitharu.kotatsu.sync.data.model.*
import org.koitharu.kotatsu.sync.domain.GoogleDriveSyncRepository
import org.koitharu.kotatsu.sync.domain.SyncMerger
import org.koitharu.kotatsu.sync.domain.encodeDrivePayload
import org.koitharu.kotatsu.sync.domain.expandFavouriteDeletions
import org.koitharu.kotatsu.sync.domain.scrubPrivateOnly
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject

/** Real Room/repository/ZIP/sync-apply checks. No Drive account or live network is required. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class CategorySetsRuntimeTest {
	@get:Rule val hilt = HiltAndroidRule(this)
	@Inject lateinit var database: MangaDatabase
	@Inject lateinit var repository: FavouritesRepository
	@Inject lateinit var backup: LocalBackupRepository
	@Inject lateinit var types: FavouriteContentTypeStore
	@Inject lateinit var selection: FavouriteSetSelectionStore
	private val securityContext = IsolatedPreferencesContext(InstrumentationRegistry.getInstrumentation().targetContext)
	@BindValue @JvmField val security = PrivateFavouritesSecurityStore(securityContext)
	@Inject lateinit var sync: GoogleDriveSyncRepository
	@Inject lateinit var syncSettings: SyncSettings
	@Inject lateinit var sessionProvider: javax.inject.Provider<org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession>
	@Inject lateinit var transfer: TransferFavouritesToPrivateUseCase
	private val normal = FavouriteSpace.NORMAL
	private val privateSpace = FavouriteSpace.PRIVATE
	private val manga get() = SampleData.manga

	private val restoreSettings = mutableListOf<() -> Unit>()

	private fun rememberLibraryPreferences(name: String) {
		val prefs = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences(name, 0)
		val initial = prefs.all
		restoreSettings.add {
			val edit = prefs.edit()
			for (key in prefs.all.keys + initial.keys) {
				when (val value = initial[key]) {
					null -> edit.remove(key)
					is String -> edit.putString(key, value)
					is Long -> edit.putLong(key, value)
					is Set<*> -> edit.putStringSet(key, value.map { it as String }.toSet())
					else -> error("Unexpected library preference type")
				}
			}
			check(edit.commit() && prefs.all == initial)
		}
	}

	@Before fun prepare() = runBlocking {
		rememberLibraryPreferences("favourite_content_types")
		rememberLibraryPreferences("favourite_set_navigation")
		hilt.inject()
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val syncPrefs = context.getSharedPreferences("sync", 0)
		val key = SyncSettings.KEY_DISABLE_DELETION_SYNC
		val present = syncPrefs.contains(key)
		val disabled = syncSettings.isDeletionSyncDisabled
		val includePrivate = security.includePrivateInBackup
		restoreSettings.add {
			val edit = syncPrefs.edit()
			if (present) edit.putBoolean(key, disabled) else edit.remove(key)
			check(edit.commit() && syncPrefs.contains(key) == present && syncSettings.isDeletionSyncDisabled == disabled)
		}
		restoreSettings.add {
			if (security.includePrivateInBackup != includePrivate) security.includePrivateInBackup = includePrivate
			check(security.includePrivateInBackup == includePrivate)
			check(PrivateFavouritesSecurityStore(securityContext).includePrivateInBackup == includePrivate)
		}
		restoreSettings.add { securityContext.close() }
		database.clearAllTables()
		types.removeCategories(types.novelCategoryIds.value)
		types.setSelectedType(FavouriteContentType.MANGA, normal)
		types.setSelectedType(FavouriteContentType.MANGA, privateSpace)
		repository.getSets(normal)
		repository.getSets(privateSpace)
		if (includePrivate) security.includePrivateInBackup = false
		syncSettings.isDeletionSyncDisabled = false
	}

	@After fun cleanup() {
		org.junit.runners.model.MultipleFailureException.assertEmpty(
			restoreSettings.mapNotNull { runCatching(it).exceptionOrNull() },
		)
	}

	private suspend fun main(space: FavouriteSpace = normal) = repository.getSets(space).first()
	private suspend fun category(title: String, set: FavouriteCategorySetEntity, novel: Boolean = false): Long {
		val id = repository.createCategory(title, ListSortOrder.NEWEST, true, true, true, FavouriteSpace.fromDb(set.space), set.setId).id
		types.setCategoryType(id, if (novel) FavouriteContentType.NOVEL else FavouriteContentType.MANGA)
		return id
	}
	private suspend fun members(vararg ids: Long, space: FavouriteSpace = normal) = repository.updateCategoryMemberships(listOf(manga), ids.associateWith { true }, space)
	private suspend fun ids(set: FavouriteCategorySetEntity) = repository.observeCategoriesInSet(set.setId, FavouriteSpace.fromDb(set.space)).first().map { it.id }

	@Test fun lockedPrivateTransferCannotReadNamesOrConfirmAStaleChoice() = runBlocking {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		lateinit var session: org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
		instrumentation.runOnMainSync { session = sessionProvider.get() }
		val original = session.isUnlocked.value
		try {
			val publicId = category("Public", main())
			members(publicId)
			val id = category("Confidential", main(privateSpace))
			session.lock()
			assertTrue(runCatching { transfer.getPrivateCategories() }.exceptionOrNull() is IllegalStateException)
			assertTrue(runCatching { transfer.getNormalCategories() }.exceptionOrNull() is TransferSessionExpired)
			assertTrue(runCatching {
				transfer.transferToNormal(setOf(manga.id), NormalTransferDestination.NormalCategories(setOf(publicId)))
			}.exceptionOrNull() is TransferSessionExpired)
			assertTrue(runCatching {
				transfer.transfer(setOf(manga.id), PrivateTransferDestination.PreserveCategories)
			}.exceptionOrNull() is IllegalStateException)
			assertTrue(runCatching {
				transfer.transferToNormal(setOf(manga.id), NormalTransferDestination.PreserveCategories)
			}.exceptionOrNull() is IllegalStateException)
			session.unlock()
			assertTrue(transfer.getPrivateCategories().any { it.id == id })
			session.lock()
			val destination = PrivateTransferDestination.PrivateCategories(setOf(id))
			assertTrue(runCatching { transfer.transfer(setOf(manga.id), destination) }.exceptionOrNull() is IllegalStateException)
			assertFalse(repository.isFavorite(manga.id, privateSpace))
			assertTrue(repository.isFavorite(manga.id, normal))
		} finally {
			if (original) session.unlock() else session.lock()
			check(session.isUnlocked.value == original)
		}
	}

	private fun unlockTransferSession(): org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession {
		lateinit var session: org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
		InstrumentationRegistry.getInstrumentation().runOnMainSync { session = sessionProvider.get() }
		val original = session.isUnlocked.value
		restoreSettings.add { if (original) session.unlock() else session.lock() }
		session.unlock()
		return session
	}

	@Test fun everyRequestedTitleAndCategoryMustSurviveUntilRemovalInBothDirections() = runBlocking {
		val session = unlockTransferSession()
		for (from in FavouriteSpace.entries) {
			val to = FavouriteSpace.entries.single { it != from }
			val book = manga.copy(id = 912_000L + from.dbValue)
			val source = category("Source $from", main(from))
			val a = category("A", main(to))
			val b = category("B", main(to))
			val unrelated = category("Other", main(to))
			repository.updateCategoryMemberships(listOf(book), mapOf(source to true), from)
			repository.updateCategoryMemberships(listOf(book), mapOf(unrelated to true), to)
			suspend fun copy(ids: Set<Long> = setOf(book.id)) = if (from == normal) {
				transfer.transfer(ids, PrivateTransferDestination.PrivateCategories(setOf(a, b)))
			} else transfer.transferToNormal(ids, NormalTransferDestination.NormalCategories(setOf(a, b)))
			val partial = copy(setOf(book.id, 999_991L))
			assertFalse(partial.isComplete)
			assertTrue(runCatching { partial.removeSource() }.isFailure)
			val copied = copy()
			assertTrue(copied.isComplete)
			assertEquals(setOf(a, b, unrelated), repository.getCategoriesIds(book.id, to))
			repository.updateCategoryMemberships(listOf(book), mapOf(b to false), to)
			var deleted = false
			assertTrue(runCatching {
				if (from == normal) copied.removeSource { _, _ -> deleted = true; 1 } else copied.removeSource()
			}.isFailure)
			assertFalse(deleted)
			assertEquals(setOf(source), repository.getCategoriesIds(book.id, from))
			val expired = copy()
			session.lock()
			session.unlock()
			assertTrue(runCatching { expired.removeSource() }.exceptionOrNull() is TransferSessionExpired)
			val changed = copy()
			val extra = category("New $from", main(from))
			repository.updateCategoryMemberships(listOf(book), mapOf(extra to true), from)
			assertTrue(runCatching { changed.removeSource() }.isFailure)
			assertEquals(setOf(source, extra), repository.getCategoriesIds(book.id, from))
			val final = copy()
			final.removeSource()
			assertTrue(repository.getCategoriesIds(book.id, from).isEmpty())
			assertEquals(setOf(a, b, unrelated), repository.getCategoriesIds(book.id, to))
			assertTrue(runCatching { final.removeSource() }.isFailure)
		}
	}

	@Test fun keepCategoriesDoesNotRestoreAnUnrequestedPairOrChangeTheSelectedTab() = runBlocking {
		unlockTransferSession()
		for (from in FavouriteSpace.entries) {
			val to = FavouriteSpace.entries.single { it != from }
			val first = manga.copy(id = 913_000L + from.dbValue * 2)
			val second = manga.copy(id = first.id + 1)
			val a = category("Novel A $from", main(from), novel = true)
			val b = category("Novel B $from", main(from), novel = true)
			val targetA = category("Novel A $from", main(to), novel = true)
			repository.updateCategoryMemberships(listOf(first), mapOf(a to true), from)
			repository.updateCategoryMemberships(listOf(second), mapOf(b to true), from)
			repository.updateCategoryMemberships(listOf(second), mapOf(targetA to true), to)
			repository.updateCategoryMemberships(listOf(second), mapOf(targetA to false), to)
			val ids = setOf(first.id, second.id)
			val result = if (from == normal) transfer.transfer(ids, PrivateTransferDestination.PreserveCategories)
				else transfer.transferToNormal(ids, NormalTransferDestination.PreserveCategories)
			assertTrue(result.isComplete)
			assertEquals(setOf(targetA), repository.getCategoriesIds(first.id, to))
			val targetB = repository.getCategoriesIds(second.id, to).single()
			assertNotEquals(targetA, targetB)
			assertTrue(types.isCategoryForType(targetB, FavouriteContentType.NOVEL))
			assertEquals(FavouriteContentType.MANGA, types.selectedType(to).value)
		}
	}

	@Test fun cancellationAndChangesBetweenFileConfirmationsKeepAllSourceRows() = runBlocking {
		unlockTransferSession()
		val source = category("Source", main())
		val target = category("Target", main(privateSpace))
		val books = listOf(manga, manga.copy(id = 914_002L))
		repository.updateCategoryMemberships(books, mapOf(source to true), normal)
		val ids = books.mapTo(linkedSetOf()) { it.id }
		val destination = PrivateTransferDestination.PrivateCategories(setOf(target))
		assertTrue(runCatching {
			transfer.transfer(ids, destination) { throw kotlinx.coroutines.CancellationException() }
		}.exceptionOrNull() is kotlinx.coroutines.CancellationException)
		val copy = transfer.transfer(ids, destination)
		val called = mutableListOf<Long>()
		assertTrue(runCatching {
			copy.removeSource { id, verify ->
				verify()
				called += id
				repository.updateCategoryMemberships(books.take(1), mapOf(target to false), privateSpace)
				1
			}
		}.isFailure)
		assertEquals(listOf(books.first().id), called)
		val retry = transfer.transfer(ids, destination)
		assertTrue(runCatching { retry.removeSource { _, _ -> 0 } }.isFailure)
		assertEquals(ids, repository.getMembershipIds(normal, ids.toList()))
	}

	@Test fun relockStopsBothTransferDirectionsAfterTheCommittedBatch() = runBlocking {
		lateinit var session: org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
		InstrumentationRegistry.getInstrumentation().runOnMainSync { session = sessionProvider.get() }
		val original = session.isUnlocked.value
		try {
			for (space in listOf(normal, privateSpace)) {
				session.unlock()
				val offset = if (space == normal) 900_000L else 910_000L
				val seed = manga
				val books = List(301) { seed.copy(id = offset + it) }
				val source = category("Source$offset", main(space))
				repository.updateCategoryMemberships(books, mapOf(source to true), space)
				val ids = books.mapTo(linkedSetOf()) { it.id }
				val progress = mutableListOf<Int>()
				val stop: (PrivateTransferProgress) -> Unit = {
					progress += it.processed
					session.lock()
					// A new unlock cannot authorize a stale in-flight operation.
					if (space == privateSpace) session.unlock()
				}
				val error = runCatching {
					if (space == normal) transfer.transfer(ids, PrivateTransferDestination.PreserveCategories, stop)
					else transfer.transferToNormal(ids, NormalTransferDestination.PreserveCategories, stop)
				}.exceptionOrNull() as TransferSessionExpired
				assertEquals(listOf(300), progress)
				assertEquals(300, error.processed)
				assertEquals(301, error.requested)
				session.unlock()
				val target = if (space == normal) privateSpace else normal
				assertEquals(300, repository.getCategoryCountsForMangaIds(ids, target).values.sum())
				assertEquals(301, repository.getCategoryCountsForMangaIds(ids, space).values.sum())
			}
		} finally {
			if (original) session.unlock() else session.lock()
			check(session.isUnlocked.value == original)
		}
	}

	@Test fun aRevokedDialogSaveRollsBackInsideRoom() = runBlocking {
		val id = category("Hidden", main(privateSpace))
		var checks = 0
		val result = runCatching {
			repository.updateCategoryMemberships(listOf(manga), mapOf(id to true), privateSpace) { ++checks == 1 }
		}
		assertTrue(result.exceptionOrNull() is IllegalStateException)
		assertEquals(2, checks)
		assertFalse(repository.isFavorite(manga.id, privateSpace))
	}

	@Test fun undoRestoresOnlyThisRemovalAndStatisticsUseActiveMemberships() = runBlocking {
		val a = category("A", main())
		val b = category("B", repository.createSet("Second", normal))
		members(a, b)
		val dao = database.getFavouritesDao()
		repository.updateCategoryMemberships(listOf(manga), mapOf(b to false))
		val oldB = dao.findAllForSync().single { it.categoryId == b }
		val undo = repository.removeFromFavourites(setOf(manga.id))
		assertTrue(repository.getCategoriesIds(manga.id).isEmpty())
		undo.reverse()
		assertEquals(setOf(a), repository.getCategoriesIds(manga.id))
		assertEquals(oldB, dao.findAllForSync().single { it.categoryId == b })

		database.getHistoryDao().insert(HistoryEntity(manga.id, 1, 1, 1, 0, 0f, 0f, 0, 1, space = 0))
		val stats = database.getStatsDao()
		stats.upsert(StatsEntity(manga.id, 1000, 600000, 10, 1))
		assertEquals(0L, stats.getSessions(0, setOf(b)).sumOf { it.duration })
		assertEquals(600000L, stats.getSessions(0, setOf(a)).sumOf { it.duration })
		assertEquals(600000L, stats.getSessions(0, setOf(a, b)).sumOf { it.duration })

		val superseded = repository.removeFromFavourites(setOf(manga.id))
		val removed = dao.findAllForSync().single { it.categoryId == a }
		val newer = removed.copy(deletedAt = removed.deletedAt + 1000)
		dao.insert(newer)
		superseded.reverse()
		assertEquals(newer, dao.findAllForSync().single { it.categoryId == a })
	}

	@Test fun managementCategoryCountsIncludeBothTypesAndHiddenCategoriesWithinOneSpace() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val privateSet = main(privateSpace)
		val mangaCategory = category("Manga", first)
		category("Novel", first, novel = true)
		val hidden = category("Hidden", first)
		repository.setCategoriesVisibleInSet(listOf(hidden), false, first.setId, normal)
		category("Private", privateSet)
		assertEquals(mapOf(first.setId to 3, second.setId to 0), repository.observeSetCategoryCounts(normal).first())
		assertEquals(mapOf(privateSet.setId to 1), repository.observeSetCategoryCounts(privateSpace).first())
		repository.moveCategoriesToSet(listOf(mangaCategory), second.setId, normal)
		assertEquals(mapOf(first.setId to 2, second.setId to 1), repository.observeSetCategoryCounts(normal).first())
		repository.removeCategoriesInSet(listOf(hidden), first.setId, normal)
		assertEquals(mapOf(first.setId to 1, second.setId to 1), repository.observeSetCategoryCounts(normal).first())
	}

	@Test fun defaultsUnlimitedSetsRenameReorderAndDuplicateValidation() = runBlocking {
		val first = main()
		assertEquals("Utama", first.title)
		assertNotEquals(first.syncKey, main(privateSpace).syncKey)
		val second = repository.createSet("Second", normal)
		val third = repository.createSet("Third", normal)
		assertEquals(3, repository.getSets(normal).size)
		assertTrue(runCatching { repository.createSet(" second ", normal) }.exceptionOrNull() is DuplicateCategoryTitleException)
		repository.renameSet(first.setId, "Renamed default", normal)
		assertEquals(first.syncKey, repository.getSets(normal).first().syncKey)
		repository.reorderSets(listOf(third.setId, second.setId, first.setId), normal)
		assertEquals(listOf(third.setId, second.setId, first.setId), repository.getSets(normal).map { it.setId })
		assertEquals(1, repository.getSets(privateSpace).size)
	}

	@Test fun moveKeepsEveryCategoryFieldIdentityAndMembership() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val id = category("A", first, novel = true)
		members(id)
		val before = database.getFavouriteCategoriesDao().find(id.toInt())
		val identity = database.getFavouriteCategorySetsDao().getAssignment(id)!!.categorySyncKey
		val memberships = database.getFavouritesDao().findAllForSync()
		repository.moveCategoriesToSet(listOf(id), second.setId, normal)
		val after = database.getFavouriteCategoriesDao().find(id.toInt())
		assertEquals(before.copy(sortKey = after.sortKey), after)
		assertEquals(memberships, database.getFavouritesDao().findAllForSync())
		assertEquals(identity, database.getFavouriteCategorySetsDao().getAssignment(id)!!.categorySyncKey)
		assertEquals(second.setId, repository.getCategorySet(id, normal).setId)
		assertTrue(types.isCategoryForType(id, FavouriteContentType.NOVEL))
	}

	@Test fun scopedAndGlobalApisDistinctAllAndTypeFiltering() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val a = category("Favorite", first)
		val b = category("Another", first)
		val c = category("Favorite", second, novel = true)
		members(a, b, c)
		assertEquals(setOf(a, b, c), repository.observeCategories(normal).first().map { it.id }.toSet())
		assertEquals(setOf(a, b), ids(first).toSet())
		assertEquals(listOf(c), ids(second))
		assertEquals(1, repository.getDistinctMangaCount(ids(first), normal))
		assertEquals(1, repository.observeInCategories(ids(first), ListSortOrder.NEWEST, emptySet(), 100, emptyList(), normal).first().size)
		assertEquals(listOf(c), repository.observeCategoriesInSet(second.setId, normal).first().filter { types.isCategoryForType(it.id, FavouriteContentType.NOVEL) }.map { it.id })
		assertTrue(runCatching { category(" favorite ", first) }.exceptionOrNull() is DuplicateCategoryTitleException)
		assertTrue(repository.observeCategories(privateSpace).first().isEmpty())
	}

	@Test fun categoryReorderDoesNotTouchAnotherSetOrHiddenContentType() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val a = category("A", first)
		val hidden = category("Novel", first, true)
		val b = category("B", first)
		val other = category("C", second)
		val hiddenBefore = database.getFavouriteCategoriesDao().find(hidden.toInt())
		val otherBefore = database.getFavouriteCategoriesDao().find(other.toInt())
		repository.reorderCategories(listOf(b, a), first.setId, normal)
		assertEquals(listOf(b, hidden, a), ids(first))
		assertEquals(hiddenBefore, database.getFavouriteCategoriesDao().find(hidden.toInt()))
		assertEquals(otherBefore, database.getFavouriteCategoriesDao().find(other.toInt()))
	}

	@Test fun staleManagerSelectionCannotModifyCategoriesInHiddenSets() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val a = category("A", first)
		val b = category("B", second, true)
		repository.setCategoriesVisibleInSet(listOf(a, b), false, first.setId, normal)
		assertTrue(database.getFavouriteCategoriesDao().find(b.toInt()).isVisibleInLibrary)
		val removed = repository.removeCategoriesInSet(listOf(b), first.setId, normal)
		assertTrue(removed.isEmpty())
		repository.moveCategoriesToSet(listOf(b), first.setId, normal, first.setId)
		assertEquals(second.setId, repository.getCategorySet(b, normal).setId)
	}

	@Test fun pendingDeletedCategoryDoesNotPoisonAtomicSaveInOtherSets() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val a = category("A", first)
		val deleted = category("Deleted while picker is open", second)
		repository.deleteSet(second.setId, normal, destructive = true)
		repository.updateCategoryMemberships(listOf(manga), mapOf(a to true, deleted to true))
		assertEquals(setOf(a), repository.getCategoriesIds(manga.id))
	}

	@Test fun safeAndDestructiveDeletionAndLastSetProtection() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val a = category("A", second)
		members(a)
		repository.deleteSet(second.setId, normal, first.setId)
		assertEquals(listOf(a), ids(first))
		assertEquals(setOf(a), repository.getCategoriesIds(manga.id))
		assertTrue(database.getFavouriteCategorySetsDao().findSet(second.setId)!!.deletedAt > 0)
		assertTrue(runCatching { repository.deleteSet(first.setId, normal, destructive = true) }.exceptionOrNull() is IllegalArgumentException)
		val third = repository.createSet("Third", normal)
		repository.moveCategoriesToSet(listOf(a), third.setId, normal)
		repository.deleteSet(third.setId, normal, destructive = true)
		assertTrue(repository.getCategoriesIds(manga.id).isEmpty())
		assertTrue(database.getFavouriteCategoriesDao().findAllForSync().first { it.categoryId.toLong() == a }.deletedAt > 0)
		assertNotNull(database.getFavouriteCategorySetsDao().getAssignment(a)) // durable identity tombstone
	}

	@Test fun lastActiveSetIsUnifiedPerSpaceAndRepairsDeletedSelection() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val secret = repository.createSet("Secret", privateSpace)
		selection.select(second, normal, FavouriteContentType.MANGA)
		selection.select(first, normal, FavouriteContentType.NOVEL)
		selection.select(secret, privateSpace, FavouriteContentType.MANGA)
		fun type(type: FavouriteContentType) = flowOf(type)
		// One selection per space, shared by both content types: the last write wins.
		assertEquals(first.setId, selection.observe(normal, type(FavouriteContentType.MANGA)).first().setId)
		assertEquals(first.setId, selection.observe(normal, type(FavouriteContentType.NOVEL)).first().setId)
		assertEquals(secret.setId, selection.observe(privateSpace, type(FavouriteContentType.MANGA)).first().setId)
		val prefs = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("favourite_set_navigation", 0)
		assertEquals(first.syncKey, prefs.getString("0", null))
		// Legacy migration: with no unified value, the per-type MANGA key wins and is copied over.
		prefs.edit().remove("0").putString("0:MANGA", second.syncKey).commit()
		assertEquals(second.setId, selection.observe(normal, type(FavouriteContentType.MANGA)).first().setId)
		assertEquals(second.syncKey, prefs.getString("0", null))
		repository.deleteSet(second.setId, normal, first.setId)
		assertEquals(first.setId, selection.observe(normal, type(FavouriteContentType.MANGA)).first().setId)
		assertEquals(first.syncKey, prefs.getString("0", null))
	}

	@Test fun crossSpaceAssignmentsAndMembershipsFailClosed() = runBlocking {
		val first = main()
		val secret = main(privateSpace)
		val id = category("Private", secret)
		assertTrue(runCatching { repository.moveCategoriesToSet(listOf(id), first.setId, normal) }.exceptionOrNull() is IllegalArgumentException)
		assertTrue(runCatching { members(id) }.isFailure)
		assertTrue(runCatching { database.getFavouriteCategorySetsDao().assign(database.getFavouriteCategorySetsDao().getAssignment(id)!!.copy(setId = first.setId)) }.isFailure)
		assertEquals(secret.setId, repository.getCategorySet(id, privateSpace).setId)
		assertTrue(repository.observeCategory(id, normal).first() == null)
	}

	private suspend fun zip(): ByteArray = ByteArrayOutputStream().also { buffer -> ZipOutputStream(buffer).use { backup.createBackup(it, null) } }.toByteArray()
	private fun entries(bytes: ByteArray): Map<String, String> = ZipInputStream(bytes.inputStream()).use { input ->
		buildMap { var entry = input.nextEntry; while (entry != null) { put(entry.name, input.readBytes().decodeToString()); entry = input.nextEntry } }
	}
	private suspend fun restore(bytes: ByteArray) {
		val result = ZipInputStream(bytes.inputStream()).use { backup.restoreBackup(it, setOf(BackupSection.CATEGORIES, BackupSection.FAVOURITES), null) }
		assertTrue("Restore errors: ${result.failures}", result.isAllSuccess)
	}

	@Test fun nativeBackupRoundTripPreservesEmptySetsIdentityOrderAndNumericRemap() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val empty = repository.createSet("Empty", normal)
		repository.renameSet(first.setId, "Renamed", normal)
		repository.reorderSets(listOf(empty.setId, second.setId, first.setId), normal)
		val a = category("Favorite", first)
		val b = category("Favorite", second, true)
		members(a, b)
		val assignments = database.getFavouriteCategorySetsDao().getAssignments(0).associateBy { it.categoryId }
		val data = zip()
		database.clearAllTables()
		val conflict = FavouriteCategoryEntity(a.toInt(), 5, 99, "Unrelated", "NEWEST", false, false, true, 0)
		database.getFavouriteCategoriesDao().insert(conflict)
		restore(data)
		val restored = repository.getSets(normal)
		assertEquals(listOf(empty.syncKey, second.syncKey, first.syncKey), restored.map { it.syncKey })
		assertTrue(ids(restored.first()).isEmpty())
		val newA = database.getFavouriteCategorySetsDao().findCategoryByKey(assignments[a]!!.categorySyncKey, 0)!!
		val newB = database.getFavouriteCategorySetsDao().findCategoryByKey(assignments[b]!!.categorySyncKey, 0)!!
		assertNotEquals(a, newA.categoryId.toLong())
		assertEquals(conflict, database.getFavouriteCategoriesDao().find(a.toInt()))
		assertEquals(setOf(newA.categoryId.toLong(), newB.categoryId.toLong()), repository.getCategoriesIds(manga.id))
		assertEquals(second.syncKey, repository.getCategorySet(newB.categoryId.toLong(), normal).syncKey)
		assertTrue(types.isCategoryForType(newB.categoryId.toLong(), FavouriteContentType.NOVEL))
	}

	@Test fun backupMetadataSnapshotDoesNotEmitOrphanMembershipsFromLaterCategoryCreates() = runBlocking {
		val first = main()
		val original = category("Original", first)
		members(original)
		val buffer = ByteArrayOutputStream()
		val output = object : ZipOutputStream(buffer) {
			var entryName = ""
			var inserted = false
			override fun putNextEntry(entry: ZipEntry) { entryName = entry.name; super.putNextEntry(entry) }
			override fun closeEntry() {
				super.closeEntry()
				if (entryName == "category_sets" && !inserted) {
					inserted = true
					runBlocking { val late = category("Created after metadata snapshot", first); members(late) }
				}
			}
		}
		output.use { backup.createBackup(it, null) }
		database.clearAllTables()
		restore(buffer.toByteArray())
		assertEquals(listOf("Original"), repository.observeCategories(normal).first().map { it.title })
		assertEquals(1, repository.getCategoriesIds(manga.id).size)
	}

	@Test fun legacyBackupWithoutSetMetadataRestoresIntoDefault() = runBlocking {
		val old = CategoryBackup(45, 123, 9, "Legacy", contentType = "NOVEL")
		val bytes = ByteArrayOutputStream().also { buffer -> ZipOutputStream(buffer).use { output ->
			output.putNextEntry(ZipEntry("categories")); output.write(Json.encodeToString(listOf(old)).toByteArray()); output.closeEntry()
		} }.toByteArray()
		val result = ZipInputStream(bytes.inputStream()).use { backup.restoreBackup(it, setOf(BackupSection.CATEGORIES), null) }
		assertTrue(result.failures.toString(), result.isAllSuccess)
		val category = repository.observeCategories(normal).first().single()
		assertEquals(main().syncKey, repository.getCategorySet(category.id, normal).syncKey)
		assertTrue(types.isCategoryForType(category.id, FavouriteContentType.NOVEL))
	}

	@Test fun legacyBackupDuplicateRowsRemainDistinctAndRepeatedRestoreKeepsIdentity() = runBlocking {
		val old = listOf(CategoryBackup(45, 123, 1, "Same"), CategoryBackup(46, 123, 2, "Same"))
		val bytes = ByteArrayOutputStream().also { buffer -> ZipOutputStream(buffer).use { output ->
			output.putNextEntry(ZipEntry("categories")); output.write(Json.encodeToString(old).toByteArray()); output.closeEntry()
		} }.toByteArray()
		repeat(2) {
			val result = ZipInputStream(bytes.inputStream()).use { backup.restoreBackup(it, setOf(BackupSection.CATEGORIES), null) }
			assertTrue(result.failures.toString(), result.isAllSuccess)
			assertEquals(2, repository.observeCategories(normal).first().size)
			assertNotNull(database.getFavouriteCategorySetsDao().findCategoryByKey(CategorySetIdentity.legacyCategory(0, "Same"), 0))
			assertNotNull(database.getFavouriteCategorySetsDao().findCategoryByKey(CategorySetIdentity.legacyCategory(0, "Same", 1), 0))
		}
	}

	@Test fun legacyRestoreDoesNotOverwriteUnrelatedMigratedCategoryWithSameTitle() = runBlocking {
		val id = category("Same", main())
		val original = database.getFavouriteCategoriesDao().find(id.toInt()).copy(createdAt = 5)
		database.getFavouriteCategoriesDao().upsert(original)
		val assignment = database.getFavouriteCategorySetsDao().getAssignment(id)!!
		database.getFavouriteCategorySetsDao().assign(assignment.copy(categorySyncKey = CategorySetIdentity.legacyCategory(0, "Same")))
		val old = listOf(CategoryBackup(45, 123, 1, "Same"))
		val bytes = ByteArrayOutputStream().also { buffer -> ZipOutputStream(buffer).use { output ->
			output.putNextEntry(ZipEntry("categories")); output.write(Json.encodeToString(old).toByteArray()); output.closeEntry()
		} }.toByteArray()
		repeat(2) {
			val result = ZipInputStream(bytes.inputStream()).use { backup.restoreBackup(it, setOf(BackupSection.CATEGORIES), null) }
			assertTrue(result.failures.toString(), result.isAllSuccess)
			assertEquals(2, repository.observeCategories(normal).first().size)
			assertEquals(original, database.getFavouriteCategoriesDao().find(id.toInt()))
		}
	}

	@Test fun privateBackupMetadataRequiresExportAndRestoreOptIn() = runBlocking {
		val secret = repository.createSet("SECRET_SET_NAME", privateSpace)
		val empty = repository.createSet("SECRET_EMPTY_SET", privateSpace)
		val id = category("SECRET_CATEGORY_NAME", secret)
		members(id, space = privateSpace)
		val routine = entries(zip())
		assertFalse(routine.containsKey("private_favourites"))
		assertTrue(routine.values.none { it.contains("SECRET_") })
		security.includePrivateInBackup = true
		val data = zip()
		assertTrue(entries(data).getValue("private_favourites").contains("SECRET_EMPTY_SET"))
		database.clearAllTables(); repository.getSets(normal); repository.getSets(privateSpace)
		restore(data)
		assertTrue(repository.getSets(privateSpace).none { it.syncKey == secret.syncKey })
		security.protection = PrivateFavouritesProtection.BIOMETRIC
		val grant = security.Change(unlockTransferSession().Access())
		val result = ZipInputStream(data.inputStream()).use { backup.restorePrivateBackup(it, grant) }
		assertTrue(result.failures.toString(), result.isAllSuccess)
		assertTrue(repository.getSets(normal).none { it.syncKey == secret.syncKey })
		assertTrue(ids(repository.getSets(privateSpace).first { it.syncKey == empty.syncKey }).isEmpty())
		val restoredCategory = repository.observeCategories(privateSpace).first().single()
		assertEquals(secret.syncKey, repository.getCategorySet(restoredCategory.id, privateSpace).syncKey)
		assertEquals(setOf(restoredCategory.id), repository.getCategoriesIds(manga.id, privateSpace))
		assertTrue(repository.getCategoriesIds(manga.id, normal).isEmpty())
	}

	@Test fun preserveCategoryTransferKeepsSameNamedCategoriesInSeparateSetsAndSpaces() = runBlocking {
		InstrumentationRegistry.getInstrumentation().runOnMainSync {
			val session = sessionProvider.get()
			val original = session.isUnlocked.value
			restoreSettings.add {
				if (original) session.unlock() else session.lock()
				check(session.isUnlocked.value == original)
			}
			session.unlock()
		}
		val first = main()
		val second = repository.createSet("Second", normal)
		val a = category("Favorite", first)
		val b = category("Favorite", second)
		members(a, b)
		val copied = transfer.transfer(setOf(manga.id), PrivateTransferDestination.PreserveCategories)
		assertTrue(copied.isComplete)
		val privateIds = repository.getCategoriesIds(manga.id, privateSpace)
		assertEquals(2, privateIds.size)
		val privateSets = privateIds.map { repository.getCategorySet(it, privateSpace) }
		assertEquals(setOf("Utama", "Second"), privateSets.map { it.title }.toSet())
		assertEquals(
			mapOf(a to "Utama / Favorite", b to "Second / Favorite"),
			transfer.getNormalCategories().associate { it.id to it.title },
		)
		assertEquals(
			privateIds.associateWith { "${repository.getCategorySet(it, privateSpace).title} / Favorite" },
			transfer.getPrivateCategories().associate { it.id to it.title },
		)
		assertEquals(2, privateSets.map { it.syncKey }.toSet().size)
		assertTrue(privateSets.none { target -> repository.getSets(normal).any { it.syncKey == target.syncKey } })
		assertEquals(setOf(a, b), repository.getCategoriesIds(manga.id, normal))
		assertEquals(0, transfer.transfer(setOf(manga.id), PrivateTransferDestination.PreserveCategories).createdCategoryCount)
		assertEquals(privateIds, repository.getCategoriesIds(manga.id, privateSpace))
		assertTrue(transfer.transferToNormal(setOf(manga.id), NormalTransferDestination.PreserveCategories).isComplete)
		assertEquals(setOf(a, b), repository.getCategoriesIds(manga.id, normal))
	}

	@Test fun deletionSyncDisabledDoesNotApplyNewMembershipsToLocallyDeletedCategory() = runBlocking {
		val id = category("Locally deleted", main())
		val live = sync.localCategories().single()
		repository.removeCategories(listOf(id))
		syncSettings.isDeletionSyncDisabled = true
		val remote = SyncSnapshot(categorySets = sync.localCategorySets(), categories = listOf(live), favourites = listOf(
			SyncFavourite(manga.id, id, 0, false, 100, 0, org.koitharu.kotatsu.backup.local.data.model.MangaBackup(
				id = manga.id, title = manga.title, url = manga.url, publicUrl = manga.publicUrl, coverUrl = manga.coverUrl.orEmpty(), source = manga.source.name)),
		))
		sync.applyToDatabase(remote, false, setOf(SyncContent.FAVOURITES))
		assertTrue(database.getFavouriteCategoriesDao().findAllForSync().single().deletedAt > 0)
		assertTrue(database.getFavouritesDao().findAllForSync().isEmpty())
	}

	@Test fun normalSyncExportExcludesPrivateAndApplyPreservesStableIdentity() = runBlocking {
		val first = main()
		val second = repository.createSet("Second", normal)
		val id = category("Normal", first)
		val privateId = category("SECRET_CATEGORY", main(privateSpace))
		repository.createSet("SECRET_SET", privateSpace)
		val exported = sync.localCategories().single()
		assertEquals(id.toInt(), exported.categoryId)
		assertTrue(sync.localCategorySets().none { it.title.startsWith("SECRET") || it.space != 0 })
		val changed = exported.copy(categoryId = privateId.toInt(), title = "Renamed", setSyncKey = second.syncKey, updatedAt = exported.updatedAt + 100)
		val remote = SyncSnapshot(categorySets = sync.localCategorySets().map { if (it.syncKey == second.syncKey) it.copy(title = "Cloud Set", updatedAt = it.updatedAt + 100) else it }, categories = listOf(changed))
		sync.applyToDatabase(remote, false, setOf(SyncContent.FAVOURITES))
		assertEquals("Renamed", database.getFavouriteCategoriesDao().find(id.toInt()).title)
		assertEquals(second.syncKey, repository.getCategorySet(id, normal).syncKey)
		assertEquals("SECRET_CATEGORY", database.getFavouriteCategoriesDao().find(privateId.toInt()).title)
		assertEquals(exported.syncKey, sync.localCategories().single().syncKey)
	}

	private fun driveManga(id: Long) = MangaBackup(
		id = id, title = "Fixture $id", url = "/fixture/$id", publicUrl = "/fixture/$id", coverUrl = "", source = "FIXTURE",
	)

	private suspend fun drivePayload(applied: SyncSnapshot, excluded: Set<Long>): SyncSnapshot {
		val json = Json { encodeDefaults = true }
		val upload = applied.scrubPrivateOnly(database.getMangaDao().privateOnlyExportIds().toSet())
		val bytes = json.encodeDrivePayload(upload, database.getMangaDao().privateOnlyExportIds().toSet())
		val wire = bytes.decodeToString()
		for (id in excluded) {
			assertFalse("Fixture $id" in wire)
			assertFalse("/fixture/$id" in wire)
		}
		return json.decodeFromString(SyncSnapshot.serializer(), wire).expandFavouriteDeletions()
	}

	@Test fun driveMoveBeforeApplyWithDeletionSync() = driveMoveBeforeApply(true)

	@Test fun driveMoveBeforeApplyWithoutDeletionSync() = driveMoveBeforeApply(false)

	private fun driveMoveBeforeApply(propagate: Boolean) = runBlocking {
		syncSettings.isDeletionSyncDisabled = !propagate
		val first = category("One", main())
		val second = category("Two", main())
		val vault = category("Other", main(privateSpace))
		val normalDao = database.getFavouritesDao()
		val privateDao = database.getPrivateFavouritesDao()
		val now = System.currentTimeMillis()
		fun row(id: Long) = FavouriteEntity(id, first, 3, false, now - 20, 0)
		fun hidden(id: Long) = PrivateFavouriteEntity(id, vault, 1, false, now, 0)
		for (id in 1L..6L) database.getMangaDao().upsert(driveManga(id).toEntity())
		for (id in 1L..5L) normalDao.upsert(row(id))
		// 2 is dual-space. 3 starts isolated with a Normal tombstone, then returns.
		privateDao.upsert(hidden(2))
		privateDao.upsert(hidden(3))
		normalDao.upsert(row(3).copy(deletedAt = now - 10))
		val before = sync.favouriteVersions()
		val owners = database.getMangaDao().privateOnlyExportIds().toSet()
		assertTrue(1L !in owners && 2L !in owners && 3L in owners && 6L !in owners)
		val local = SyncSnapshot(
			categorySets = sync.localCategorySets(), categories = sync.localCategories(),
			favourites = before.values.map { SyncFavourite(it, driveManga(it.mangaId)) },
		)
		// A clock ahead of this device would win an ordinary timestamp merge.
		val future = now + 86_400_000L
		val remote = local.copy(favourites = (1L..7L).map { id ->
			if (id == 3L) SyncFavouriteDeletion(id, first, future).asFavourite()
			else SyncFavourite(row(id).copy(createdAt = future), driveManga(id))
		} + SyncFavourite(row(1).copy(categoryId = second, createdAt = future), driveManga(1)))
		val state = SyncMerger.mergeFavouriteState(local, remote.scrubPrivateOnly(owners), propagate)
		val pending = local.copy(favourites = state.favourites).scrubPrivateOnly(owners)
		assertTrue(pending.favourites.any { it.mangaId == 1L && it.deletedAt == 0L })
		val resume = CompletableDeferred<Unit>()
		val apply = async(start = CoroutineStart.UNDISPATCHED) {
			resume.await()
			sync.applyToDatabase(pending, false, setOf(SyncContent.FAVOURITES), before)
		}
		database.withTransaction {
			privateDao.upsert(hidden(1))
			normalDao.delete(1)
			privateDao.delete(3)
			normalDao.upsert(row(3))
			normalDao.upsert(row(4).copy(isPinned = true, sortKey = 77))
			normalDao.delete(5)
			// This title has never had a local Normal row. Version comparison alone misses it.
			privateDao.upsert(hidden(6))
		}
		resume.complete(Unit)
		val applied = apply.await()
		assertTrue(applied.favourites.none { it.mangaId in setOf(1L, 6L) && it.manga != null })
		val finalRows = sync.favouriteVersions()
		assertTrue(database.getMangaDao().privateOnlyExportIds().toSet().containsAll(setOf(1L, 6L)))
		assertTrue(finalRows.getValue(1L to first).deletedAt > 0)
		assertFalse((1L to second) in finalRows || (6L to first) in finalRows)
		assertTrue(finalRows.getValue(5L to first).deletedAt > 0)
		assertTrue(privateDao.findCategoriesIds(2).contains(vault))
		assertTrue(privateDao.findCategoriesIds(3).isEmpty())
		assertTrue(finalRows.getValue(3L to first) == row(3))
		assertTrue(finalRows.getValue(4L to first) == row(4).copy(isPinned = true, sortKey = 77))
		val payload = drivePayload(applied, setOf(1L, 6L))
		val active = payload.favourites.filter { it.deletedAt == 0L }
		assertTrue(active.map { it.mangaId }.toSet() == setOf(2L, 3L, 4L, 7L))
		for (item in active) assertTrue(finalRows[item.mangaId to item.categoryId] == item.toEntity())
		val deleted = payload.favourites.filter { it.deletedAt != 0L }
		assertTrue(deleted.map { it.mangaId }.toSet() == if (propagate) setOf(1L, 5L) else emptySet<Long>())
		if (propagate) {
			val removal = deleted.single { it.mangaId == 1L }
			assertNull(removal.manga)
			assertTrue(removal.deletedAt == finalRows.getValue(1L to first).deletedAt)
		}
	}

	@Test fun driveMoveQueuedDuringApplyIsScrubbedAtUpload() = runBlocking {
		val first = category("One", main())
		val vault = category("Other", main(privateSpace))
		val before = sync.favouriteVersions()
		val initialOwners = database.getMangaDao().privateOnlyExportIds().toSet()
		val pending = SyncSnapshot(
			categorySets = sync.localCategorySets(), categories = sync.localCategories(),
			favourites = listOf(SyncFavourite(1, first, 0, false, 100, 0, driveManga(1))),
		).scrubPrivateOnly(initialOwners)
		// The search barrier opens inside the actual write just before the first transition.
		// This independent writer queues behind Room and commits before payload encoding.
		val move = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
			withTimeout(15_000) {
				PrivateFavouritesIsolation.searchRevision.first { it.mutations > 0 }
				database.withTransaction {
					check(database.getFavouritesDao().findCategoriesIds(1).contains(first))
					database.getPrivateFavouritesDao().upsert(PrivateFavouriteEntity(1, vault, 1, false, 200, 0))
					database.getFavouritesDao().delete(1)
				}
			}
		}
		val applied = sync.applyToDatabase(pending, false, setOf(SyncContent.FAVOURITES), before)
		move.await()
		assertTrue(applied.favourites.single().deletedAt == 0L)
		assertTrue(sync.favouriteVersions().getValue(1L to first).deletedAt > 0)
		assertTrue(database.getMangaDao().privateOnlyExportIds().contains(1L))
		assertTrue(drivePayload(applied, setOf(1L)).favourites.isEmpty())
	}
}
