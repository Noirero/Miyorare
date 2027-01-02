package org.koitharu.kotatsu.search.ui

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import com.google.common.util.concurrent.Futures
import com.hannesdorfmann.adapterdelegates4.dsl.AdapterDelegateViewBindingViewHolder
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.DownloadFormat
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.ui.adapter.MangaListAdapter
import org.koitharu.kotatsu.list.ui.model.MangaDetailedListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.QuickFilter
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.suggestions.domain.MangaSuggestion
import org.koitharu.kotatsu.suggestions.domain.SuggestionRepository
import org.koitharu.kotatsu.suggestions.domain.SuggestionsListQuickFilter
import org.koitharu.kotatsu.suggestions.ui.SuggestionsViewModel
import org.koitharu.kotatsu.suggestions.ui.SuggestionsWorker
import org.koitharu.kotatsu.remotelist.ui.RemoteListFragment
import org.koitharu.kotatsu.remotelist.ui.RemoteListViewModel
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.download.domain.ChapterPublications
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.ui.dialog.ChaptersSelectMacro
import org.koitharu.kotatsu.download.ui.dialog.selectForDownload
import org.koitharu.kotatsu.download.ui.floating.FloatingDownloadView
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.domain.DownloadState
import org.koitharu.kotatsu.download.ui.worker.DownloadNotificationFactory
import org.koitharu.kotatsu.download.ui.worker.persistDownloadOwner
import org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.DownloadedContentClassifier
import org.koitharu.kotatsu.favourites.domain.FavouriteDownloadOwnershipIndex
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.domain.NormalTransferDestination
import org.koitharu.kotatsu.favourites.domain.TransferFavouritesToPrivateUseCase
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.lnreader.LnPluginManager
import org.koitharu.kotatsu.lnreader.js.JsHost
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.domain.DownloadedMangaResolver
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.search.domain.SearchExecutionOwner
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchResultCache
import org.koitharu.kotatsu.search.domain.SearchResults
import org.koitharu.kotatsu.search.domain.SearchSourceMode
import org.koitharu.kotatsu.search.domain.SearchSourcePreferences
import org.koitharu.kotatsu.search.domain.SearchV2Helper
import org.koitharu.kotatsu.search.ui.multi.GlobalSearchProgress
import org.koitharu.kotatsu.search.ui.multi.SearchActivity
import org.koitharu.kotatsu.search.ui.multi.SearchResultsListModel
import org.koitharu.kotatsu.search.ui.multi.SearchViewModel
import org.koitharu.kotatsu.search.ui.multi.adapter.SearchAdapter
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider

/** Synthetic archives through the real legacy Local index and global Search publication path. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class UnifiedSearchSessionRuntimeTest {
	@get:Rule val hiltRule = HiltAndroidRule(this)
	@Inject lateinit var db: MangaDatabase
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var data: MangaDataRepository
	@Inject lateinit var repositories: MangaRepository.Factory
	@Inject lateinit var workers: HiltWorkerFactory
	@Inject lateinit var local: LocalMangaRepository
	@Inject lateinit var index: LocalMangaIndex
	@Inject @LocalStorageChanges lateinit var storageEvents: MutableSharedFlow<LocalManga?>
	@Inject lateinit var downloadScheduler: Provider<DownloadWorker.Scheduler>
	@Inject lateinit var ownership: FavouriteDownloadOwnershipIndex
	@Inject lateinit var destinations: DownloadDestinationStore
	@Inject lateinit var resolver: DownloadedMangaResolver
	@Inject lateinit var classifier: DownloadedContentClassifier
	@Inject lateinit var transfer: TransferFavouritesToPrivateUseCase
	@Inject lateinit var transferSession: javax.inject.Provider<org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession>
	@Inject lateinit var notifications: DownloadNotificationFactory.Factory
	@Inject lateinit var favourites: FavouritesRepository
	@Inject lateinit var history: HistoryRepository
	@Inject lateinit var sources: MangaSourcesRepository
	@Inject lateinit var mapper: MangaListMapper
	@Inject lateinit var helper: SearchV2Helper.Factory
	@Inject lateinit var searchPrefs: SearchSourcePreferences
	@Inject lateinit var searchCache: SearchResultCache
	@Inject lateinit var lnManager: Provider<LnPluginManager>
	@Inject lateinit var jsHost: JsHost
	@Inject lateinit var suggestions: SuggestionRepository
	@Inject lateinit var suggestionFilters: Provider<SuggestionsListQuickFilter>
	@Inject lateinit var suggestionScheduler: Provider<SuggestionsWorker.Scheduler>

	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val prefs get() = PreferenceManager.getDefaultSharedPreferences(context)
	private lateinit var root: File
	private lateinit var normalRoot: File
	private lateinit var privateRoot: File
	private var externalFixture: File? = null
	private var savedNormalRoot: String? = null
	private var savedPrivateRoot: String? = null
	private var savedLocalOnly = false
	private var savedFlat = false
	private var savedNsfw = false
	private val ids = HashSet<Long>()
	private val query = "ugsownership" + System.nanoTime().toString().replace("-", "")

	@Before fun prepare() = runBlocking {
		runCatching { WorkManager.getInstance(context) }.getOrElse {
			WorkManager.initialize(context, Configuration.Builder().build())
		}
		hiltRule.inject()
		db.clearAllTables()
		savedNormalRoot = prefs.getString(AppSettings.KEY_LOCAL_STORAGE, null)
		savedPrivateRoot = prefs.getString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, null)
		savedLocalOnly = settings.isSearchLocalOnly
		savedFlat = searchPrefs.globalFlatView
		savedNsfw = settings.isNsfwContentDisabled
		root = File(context.cacheDir, query).canonicalFile.apply { check(mkdirs()) }
		normalRoot = File(root, "normal").apply { check(mkdirs()) }
		privateRoot = File(root, "private").apply { check(mkdirs()) }
		prefs.edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, normalRoot.path)
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path)
		}
		settings.isSearchLocalOnly = true
		settings.isNsfwContentDisabled = false
		searchPrefs.globalFlatView = false
		PrivateFavouritesIsolation.setDisabled(db, false)
		assertEquals(normalRoot, destinations.effectiveRoot(FavouriteSpace.NORMAL)?.canonicalFile)
		assertEquals(privateRoot, destinations.effectiveRoot(FavouriteSpace.PRIVATE)?.canonicalFile)
		// Complete the existing discovery boundary before inserting the test archives.
		index.rebuildIfRequired()
		Unit
	}

	@After fun cleanup() = runBlocking {
		if (!::root.isInitialized) return@runBlocking
		for (id in ids) index.delete(id)
		PrivateFavouritesIsolation.setDisabled(db, false)
		prefs.edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, savedNormalRoot)
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, savedPrivateRoot)
		}
		settings.isSearchLocalOnly = savedLocalOnly
		settings.isNsfwContentDisabled = savedNsfw
		searchPrefs.globalFlatView = savedFlat
		root.deleteRecursively()
		externalFixture?.deleteRecursively()
		db.clearAllTables()
		Unit
	}

	@Test fun privateOnlyPhysicalCopyNeverPublishesOnColdOrWarmNormalSearch(): Unit = runBlocking {
		val normal = remote(820_001L, "Normal")
		val private = remote(820_002L, "Private")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(private, FavouriteSpace.PRIVATE)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val restricted = download(private, FavouriteSpace.PRIVATE)
		val dao = db.getPrivateFavouritesDao()
		assertTrue("Fixture must have protected canonical membership", dao.isPrivateOnly(private.id))
		assertFalse("Fixture must have a distinct physical identity", restricted.manga.id == private.id)
		assertFalse("Physical alias is not itself a Private favourite", dao.isPrivateOnly(restricted.manga.id))
		assertTrue(favourites.search(query, SearchKind.SIMPLE, 100).any { it.id == normal.id })
		assertFalse(favourites.search(query, SearchKind.SIMPLE, 100).any { it.id == private.id })
		val rawIds = index.getAll().map { it.manga.id }.toSet()
		assertFalse(local.getList(0, SortOrder.RELEVANCE, MangaListFilter(query = query)).any { it.id == restricted.manga.id })
		val cold = searchLocalIds(allowed.manga.id)
		PrivateFavouritesIsolation.setDisabled(db, true)
		assertTrue(dao.isIsolationDisabled())
		val exception = searchLocalIds(allowed.manga.id)
		PrivateFavouritesIsolation.setDisabled(db, false)
		assertFalse(dao.isIsolationDisabled())
		val warm = searchLocalIds(allowed.manga.id)
		val restrictedIds = setOf(private.id, restricted.manga.id)
		val rawRestricted = rawIds.any { it in restrictedIds }
		val coldRestricted = cold.any { it in restrictedIds }
		val exceptionRestricted = exception.any { it in restrictedIds }
		val warmRestricted = warm.any { it in restrictedIds }
		Log.i("PrivateLocalSearch", "private-only fixture: raw=$rawRestricted cold=$coldRestricted exception=$exceptionRestricted warm=$warmRestricted")
		assertFalse(
			"Protected Private physical/canonical identity reached normal Local search; raw=$rawRestricted cold=$coldRestricted warm=$warmRestricted",
			coldRestricted || warmRestricted,
		)
		assertTrue("Explicit isolation-disabled policy must permit the formerly restricted copy", exceptionRestricted)
		val ownerIds = local.getNormalSearchList(0, SortOrder.RELEVANCE, MangaListFilter(query = query)).map { it.id }
		assertTrue("Owner projection must keep authorized Normal content", allowed.manga.id in ownerIds)
		assertFalse("Owner projection must reject protected physical/canonical identity before pagination", ownerIds.any { it in restrictedIds })
	}

	@Test fun sharedMembershipDoesNotAuthorizeTheOtherPhysicalCopy(): Unit = runBlocking {
		val shared = remote(820_003L, "Shared")
		favourite(shared, FavouriteSpace.NORMAL)
		favourite(shared, FavouriteSpace.PRIVATE)
		val normal = download(shared, FavouriteSpace.NORMAL)
		val private = download(shared, FavouriteSpace.PRIVATE)
		assertNotEquals("Fixture must have distinct physical paths", normal.file.canonicalPath, private.file.canonicalPath)
		assertNotEquals("Fixture must have distinct physical identities", normal.manga.id, private.manga.id)
		assertFalse("Shared canonical membership is not Private-only", db.getPrivateFavouritesDao().isPrivateOnly(shared.id))
		assertTrue(favourites.search(query, SearchKind.SIMPLE, 100).any { it.id == shared.id })
		val visible = searchLocalIds(normal.manga.id)
		val restricted = private.manga.id in visible
		Log.i("PrivateLocalSearch", "shared fixture: normal=true privatePhysical=$restricted")
		assertFalse("Shared Normal membership must not authorize the separate Private physical copy", restricted)
	}

	@Test fun nestedPrivateRootDoesNotInheritNormalVisibilityFromMissingOrInferredOwnership(): Unit = runBlocking {
		privateRoot = File(normalRoot, "downloads/private-destination").apply { check(mkdirs()) }.canonicalFile
		prefs.edit(commit = true) {
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path)
		}
		assertEquals(privateRoot, destinations.effectiveRoot(FavouriteSpace.PRIVATE)?.canonicalFile)
		val allowedRemote = remote(820_011L, "Normal control")
		val shared = remote(820_012L, "Nested shared")
		favourite(allowedRemote, FavouriteSpace.NORMAL)
		favourite(shared, FavouriteSpace.NORMAL)
		favourite(shared, FavouriteSpace.PRIVATE)
		val allowed = download(allowedRemote, FavouriteSpace.NORMAL)
		val restricted = download(shared, FavouriteSpace.PRIVATE)
		assertTrue(restricted.file.canonicalPath.startsWith(privateRoot.path + File.separator))
		val dao = db.getFavouriteDownloadIndexDao()
		// Explicitly exercise both a misleading inferred Normal row and missing ownership.
		dao.upsert(FavouriteDownloadIndexEntity(restricted.manga.id, FavouriteSpace.NORMAL.dbValue, restricted.file.canonicalPath))
		assertTrue(dao.findEntriesByPath(restricted.file.canonicalPath).any { it.space == FavouriteSpace.NORMAL.dbValue })
		assertTrue(index.getAll().any { it.manga.id == restricted.manga.id })
		assertFalse(local.getList(0, SortOrder.RELEVANCE, MangaListFilter(query = query)).any { it.id == restricted.manga.id })
		assertFalse("A broader Normal root is not authorization for a nested Private copy", restricted.manga.id in searchLocalIds(allowed.manga.id))
		dao.deleteByPath(restricted.file.canonicalPath)
		assertTrue(dao.findEntriesByPath(restricted.file.canonicalPath).isEmpty())
		assertFalse("Missing ownership is not authorization for a nested Private copy", restricted.manga.id in searchLocalIds(allowed.manga.id))
	}

	@Test fun sharedDestinationRequiresPositiveNormalOwnershipForDownloads(): Unit = runBlocking {
		privateRoot = normalRoot
		prefs.edit(commit = true) {
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, normalRoot.path)
		}
		assertEquals(normalRoot, destinations.effectiveRoot(FavouriteSpace.PRIVATE)?.canonicalFile)
		val allowedRemote = remote(820_021L, "Normal control")
		val ambiguous = remote(820_022L, "Unowned shared destination")
		favourite(allowedRemote, FavouriteSpace.NORMAL)
		favourite(ambiguous, FavouriteSpace.NORMAL)
		favourite(ambiguous, FavouriteSpace.PRIVATE)
		val allowed = download(allowedRemote, FavouriteSpace.NORMAL)
		val restricted = download(ambiguous, FavouriteSpace.PRIVATE)
		val dao = db.getFavouriteDownloadIndexDao()
		dao.deleteByPath(restricted.file.canonicalPath)
		assertTrue(dao.findEntriesByPath(restricted.file.canonicalPath).isEmpty())
		assertTrue(index.getAll().any { it.manga.id == restricted.manga.id })
		assertFalse(local.getList(0, SortOrder.RELEVANCE, MangaListFilter(query = query)).any { it.id == restricted.manga.id })
		assertFalse("Unknown space in a shared download destination must not publish", restricted.manga.id in searchLocalIds(allowed.manga.id))
		PrivateFavouritesIsolation.setDisabled(db, true)
		assertTrue("Existing explicit exception still permits the unowned copy", restricted.manga.id in searchLocalIds(allowed.manga.id))
		PrivateFavouritesIsolation.setDisabled(db, false)
		assertFalse(restricted.manga.id in searchLocalIds(allowed.manga.id))
	}

	@Test fun retainedLocalActionRechecksIsolationInSameViewModel(): Unit = runBlocking {
		val normal = remote(820_051L, "Action normal")
		val private = remote(820_052L, "Action private")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(private, FavouriteSpace.PRIVATE)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val restricted = download(private, FavouriteSpace.PRIVATE)
		val both = setOf(allowed.manga.id, restricted.manga.id)
		PrivateFavouritesIsolation.setDisabled(db, true)
		val vm = newSearchViewModel()
		try {
			val initial = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
						group.source == LocalMangaSource && group.list.map { it.id }.containsAll(both)
					} && vm.isRenderEpochCurrent(snapshot.epoch)
				}
			}
			val items = initial.items.filterIsInstance<SearchResultsListModel>().single { it.source == LocalMangaSource }
				.list.filter { it.id in both }
			val oldRender = initial.epoch
			assertEquals(both, vm.authorizeActionItems(items).map { it.id }.toSet())
			PrivateFavouritesIsolation.setDisabled(db, false)
			assertTrue("A storage change must not restart the query", vm.isRenderEpochCurrent(oldRender))
			assertFalse("Restricted Local row must not remain visible",
				vm.currentRenderSnapshot().items.filterIsInstance<SearchResultsListModel>()
					.any { group -> group.source == LocalMangaSource && group.list.any { it.id == restricted.manga.id } })
			assertTrue("Obsolete action rows must be retired", vm.authorizeActionItems(items).isEmpty())
			val fresh = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
						group.source == LocalMangaSource && group.list.map { it.id }.toSet() == setOf(allowed.manga.id)
					} && vm.isRenderEpochCurrent(snapshot.epoch)
				}
			}.items.filterIsInstance<SearchResultsListModel>().single { it.source == LocalMangaSource }.list
			assertEquals(setOf(allowed.manga.id), vm.authorizeActionItems(fresh).map { it.id }.toSet())

			// A new authorized result under the explicit exception must still lose a deleted row.
			PrivateFavouritesIsolation.setDisabled(db, true)
			val exception = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
						group.source == LocalMangaSource && group.list.map { it.id }.containsAll(both)
					} && vm.isRenderEpochCurrent(snapshot.epoch)
				}
			}.items.filterIsInstance<SearchResultsListModel>().single { it.source == LocalMangaSource }.list
			db.getLocalMangaIndexDao().delete(restricted.manga.id)
			assertEquals(setOf(allowed.manga.id), vm.authorizeActionItems(exception).map { it.id }.toSet())
		} finally {
			vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
		}
	}

	@Test fun publicRemoteResultDoesNotExposePrivateDerivedMetadata(): Unit = runBlocking {
		val normal = remote(820_061L, "Metadata normal")
		val restricted = remote(820_062L, "Metadata restricted")
		val shared = remote(820_063L, "Metadata shared")
		val privateRead = remote(820_064L, "Private history without membership")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(restricted, FavouriteSpace.PRIVATE)
		favourite(shared, FavouriteSpace.NORMAL)
		favourite(shared, FavouriteSpace.PRIVATE)
		data.storeManga(privateRead, replaceExisting = true)
		download(normal, FavouriteSpace.NORMAL)
		download(restricted, FavouriteSpace.PRIVATE)
		download(shared, FavouriteSpace.PRIVATE)
		val previousBadges = prefs.getStringSet(AppSettings.KEY_MANGA_LIST_BADGES, null)?.toSet()
		val previousProgress = settings.progressIndicatorMode
		val fixtures = listOf(normal, restricted, shared, privateRead)
		try {
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, setOf("1")) }
			settings.progressIndicatorMode = ProgressIndicatorMode.PERCENT_READ
			for (item in fixtures) {
				data.setOverride(item, MangaOverride(coverUrl = "https://example.invalid/fixture", title = "Fixture override", contentRating = null))
				db.getHistoryDao().upsert(HistoryEntity(
					mangaId = item.id, createdAt = 1L, updatedAt = 1L, chapterId = item.chapters.orEmpty().single().id,
					page = 1, scroll = 0f, percent = 0.5f, deletedAt = 0L, chaptersCount = 1,
					space = if (item.id == normal.id || item.id == shared.id) FavouriteSpace.NORMAL.dbValue else FavouriteSpace.PRIVATE.dbValue,
				))
			}
			suspend fun projection() = mapper.toNormalSearchGridModels(fixtures)
				.filterIsInstance<MangaGridModel>().associateBy { it.id }
			PrivateFavouritesIsolation.setDisabled(db, true)
			val exception = projection().getValue(restricted.id)
			assertTrue("Fixture must have a saved badge before isolation is enabled", exception.isSaved)
			assertNotNull("Fixture must have an override", exception.override)
			assertNull("A Normal result never borrows Private progress, even without a lock", exception.progress)
			PrivateFavouritesIsolation.setDisabled(db, false)
			val safe = projection()
			assertEquals(fixtures.mapTo(HashSet()) { it.id }, safe.keys)
			assertTrue(safe.getValue(normal.id).isSaved)
			assertNotNull(safe.getValue(normal.id).override)
			assertNotNull("Authorized Normal progress remains available", safe.getValue(normal.id).progress)
			val privateHit = safe.getValue(restricted.id)
			assertEquals(restricted.title, privateHit.manga.title)
			assertFalse(privateHit.isSaved)
			assertNull(privateHit.override)
			assertNull(privateHit.progress)
			assertNull(privateHit.unreadCount)
			assertEquals(0, privateHit.counter)
			assertNull("Private read-space is protected without membership", safe.getValue(privateRead.id).progress)
			assertNull(safe.getValue(privateRead.id).unreadCount)
			assertEquals(0, safe.getValue(privateRead.id).counter)
			val historyDao = db.getHistoryDao()
			historyDao.update(checkNotNull(historyDao.find(privateRead.id, 1)).copy(deletedAt = 1L))
			historyDao.gc(2L)
			assertFalse(historyDao.hasAnyCursor(privateRead.id))
			assertTrue(privateRead.id in db.getMangaDao().privateCacheOnlyIds())
			assertNull("Private cache outlives the visit", projection().getValue(privateRead.id).unreadCount)
			val sharedHit = safe.getValue(shared.id)
			assertFalse("Shared membership alone is not proof of a Normal download", sharedHit.isSaved)
			assertNotNull("Existing shared override authority is retained", sharedHit.override)
			assertEquals("Normal progress survives shared membership", 0.5f, sharedHit.progress?.percent)
			db.getHistoryDao().insert(checkNotNull(db.getHistoryDao().find(shared.id, 0)).copy(space = 1, percent = .9f))
			val both = projection().getValue(shared.id)
			assertEquals(.5f, both.progress?.percent)
			assertEquals(sharedHit.unreadCount, both.unreadCount)
			download(shared, FavouriteSpace.NORMAL)
			assertTrue("A separate authorized Normal copy must restore the Saved badge", projection().getValue(shared.id).isSaved)

			// A remote item can be allowed by the provider and become restricted by a local rating override.
			data.setOverride(normal, MangaOverride(coverUrl = null, title = null, contentRating = ContentRating.ADULT))
			settings.isNsfwContentDisabled = true
			assertFalse("The mapped Adult override must not reach the Normal search list", normal.id in projection())
			settings.isNsfwContentDisabled = false
			assertTrue("Permissive policy restores the eligible override result", normal.id in projection())
		} finally {
			settings.isNsfwContentDisabled = false
			settings.progressIndicatorMode = previousProgress
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, previousBadges) }
		}
	}
	@Test fun lnSameIdReplacementAndEligibilityCannotReuseObsoleteSearchCache(): Unit = runBlocking {
		val manager = lnManager.get()
		val pluginId = query + "a"
		val otherId = query + "b"
		val previousHidden = settings.lnHiddenPlugins.toSet()
		fun code(id: String, label: String, name: String = id) = """
			let calls = 0;
			exports.default = {
				id: "$id", name: "$name", site: "https://example.invalid", lang: "en", version: "1",
				searchNovels: async function(query, page) {
					return [{name: query + " $label " + (++calls), path: "/fixture", cover: ""}];
				}
			};
		""".trimIndent()
		suspend fun search(source: org.koitharu.kotatsu.parsers.model.MangaSource): String? =
			helper.create(source)(query, SearchKind.SIMPLE)?.manga?.single()?.title
		try {
			manager.install(pluginId, code(pluginId, "old"))
			manager.install(otherId, code(otherId, "unaffected"))
			val original = requireNotNull(manager.getById(pluginId))
			val other = requireNotNull(manager.getById(otherId))
			val oldTicket = requireNotNull(manager.captureSearchSource(pluginId))
			assertEquals("$query old 1", search(original))
			assertEquals("$query old 1", search(original))
			assertEquals("$query unaffected 1", search(other))
			// Same ID, same manifest metadata, different executable code.
			manager.install(pluginId, code(pluginId, "replacement"))
			assertEquals(original.plugin, manager.getById(pluginId)?.plugin)
			assertFalse(manager.isSearchSourceCurrent(oldTicket))
			assertFalse(manager.publishIfSearchSourceCurrent(oldTicket) { error("Obsolete provider commit") })
			assertEquals("$query replacement 1", search(original))
			assertEquals("$query replacement 1", search(original))
			assertEquals("Unchanged plugin must keep its raw cache entry", "$query unaffected 1", search(other))

			withContext(Dispatchers.Main) { settings.lnHiddenPlugins = previousHidden + pluginId }
			assertNull(manager.captureSearchSource(pluginId))
			assertNull("Disabled source cannot serve a cached hit", search(original))
			withContext(Dispatchers.Main) { settings.lnHiddenPlugins = previousHidden }
			assertEquals("Re-enabled source requires a new validity ticket", "$query replacement 2", search(original))
			manager.uninstall(pluginId)
			assertNull(manager.getById(pluginId))
			assertNull(search(original))
			manager.install(pluginId, code(pluginId, "reinstalled", "New metadata"))
			assertEquals("New metadata", manager.getById(pluginId)?.displayName)
			assertEquals("$query reinstalled 1", search(original))
		} finally {
			withContext(Dispatchers.Main) { settings.lnHiddenPlugins = previousHidden }
			manager.uninstall(pluginId)
			manager.uninstall(otherId)
		}
	}

	@Test fun owningNsfwPreferenceAbaRetiresCacheBeforeMainThreadListener(): Unit = runBlocking {
		val fixture = remote(820_081L, "Policy")
		val value = SearchResults(MangaListFilter(query = query), SortOrder.RELEVANCE, listOf(fixture))
		withContext(Dispatchers.Main) {
			settings.isNsfwContentDisabled = false
			val before = searchCache.capturePolicy()
			assertTrue(searchCache.putIfCurrent(fixture.source, query, SearchKind.SIMPLE, before, 0L, value) { true })
			// Main cannot deliver preference callbacks until this block completes. A background
			// A-B-A must nevertheless retire the captured policy before an old producer can write.
			val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
			val writer = Thread {
				try {
					settings.isNsfwContentDisabled = true
					settings.isNsfwContentDisabled = false
				} catch (error: Throwable) {
					failure.set(error)
				}
			}
			writer.start()
			writer.join(5_000)
			assertFalse("Preference writer blocked", writer.isAlive)
			assertNull(failure.get())
			assertFalse(settings.isNsfwContentDisabled)
			assertFalse(searchCache.isCurrent(before))
			assertFalse(searchCache.putIfCurrent(fixture.source, query, SearchKind.SIMPLE, before, 0L, value) { true })
			assertNull(searchCache.get(fixture.source, query, SearchKind.SIMPLE, searchCache.capturePolicy(), 0L))
		}
	}

	@Test fun allSourcesIgnoresLegacyLanguagePreferenceAndRendersTitleResults(): Unit = runBlocking {
		val manager = lnManager.get()
		val englishId = query + "english"
		val japaneseId = query + "japanese"
		val previousPinned = settings.isSearchPinnedOnly
		val previousHasResults = searchPrefs.globalHasResultsOnly
		val previousHideLibrary = searchPrefs.globalHideLibrary
		val previousLanguages = searchPrefs.preferredLanguages
		val previousAlternativeMode = searchPrefs.alternativeMode
		val globalPrefs = context.getSharedPreferences("noirero_search_preferences", android.content.Context.MODE_PRIVATE)
		val previousGlobalMode = globalPrefs.getString("global_mode", null)
		try {
			for ((id, language) in listOf(englishId to "en", japaneseId to "ja")) {
				manager.install(id, """
					exports.default = {
						id: "$id", name: "$id", site: "https://example.invalid", lang: "$language", version: "1",
						searchNovels: async function(q, page) {
							return [{name: q, path: "/match", cover: ""},
								{name: "XXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXXX", path: "/unrelated", cover: ""}];
						}
					};
				""".trimIndent())
			}
			settings.isSearchLocalOnly = false
			settings.isSearchPinnedOnly = false
			searchPrefs.globalHasResultsOnly = true
			searchPrefs.globalHideLibrary = false
			searchPrefs.preferredLanguages = setOf("en")
			searchPrefs.alternativeMode = SearchSourceMode.PREFERRED_LANGUAGES
			// Simulate an actual persisted legacy mode, rather than using the normalized setter.
			globalPrefs.edit(commit = true) { putString("global_mode", SearchSourceMode.PREFERRED_LANGUAGES.name) }
			assertEquals(SearchSourceMode.ALL_SOURCES, searchPrefs.globalMode)
			val intent = Intent(context, SearchActivity::class.java)
				.putExtra(AppRouter.KEY_QUERY, query)
				.putExtra(AppRouter.KEY_KIND, SearchKind.TITLE)
				.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, true)
			val expected = setOf("LN_$englishId", "LN_$japaneseId")
			ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
				withTimeout(20_000) {
					var shown = false
					while (!shown) {
						scenario.onActivity { activity ->
							val vm = ViewModelProvider(activity)[SearchViewModel::class.java]
							assertEquals(SearchSourceMode.ALL_SOURCES, vm.sourceMode.value)
							val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
							val groups = (recycler.adapter as SearchAdapter).items.filterIsInstance<SearchResultsListModel>()
								.filter { it.source.name in expected && !it.isLoading }
							if (groups.mapTo(HashSet()) { it.source.name } == expected) {
								assertTrue("Results must be visible", recycler.isShown)
								assertTrue("Title search must retain both exact matches and exclude unrelated titles",
									groups.all { it.list.map { row -> row.manga.title } == listOf(query) })
								shown = true
							}
						}
						if (!shown) delay(20)
					}
				}
			}
			searchPrefs.resetGlobal()
			assertEquals(setOf("en"), searchPrefs.preferredLanguages)
			assertEquals(SearchSourceMode.PREFERRED_LANGUAGES, searchPrefs.alternativeMode)
		} finally {
			settings.isSearchLocalOnly = true
			settings.isSearchPinnedOnly = previousPinned
			searchPrefs.globalHasResultsOnly = previousHasResults
			searchPrefs.globalHideLibrary = previousHideLibrary
			searchPrefs.preferredLanguages = previousLanguages
			searchPrefs.alternativeMode = previousAlternativeMode
			globalPrefs.edit(commit = true) { putString("global_mode", previousGlobalMode) }
			for (id in listOf(englishId, japaneseId)) if (manager.isInstalled(id)) manager.uninstall(id)
		}
	}

	@Test fun completedEmptyAndFailureSurviveTabRevisitWithoutAnotherProviderRequest(): Unit = runBlocking {
		val manager = lnManager.get()
		val pluginId = query + "empty"
		val siblingId = query + "sibling"
		val failedId = query + "failed"
		val previousMode = searchPrefs.globalMode
		val previousPinnedOnly = settings.isSearchPinnedOnly
		val previousHasResults = searchPrefs.globalHasResultsOnly
		val previousHideLibrary = searchPrefs.globalHideLibrary
		val previousScope = settings.isGlobalSearchNovelScope
		var vm: SearchViewModel? = null
		var restorePrevious: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		var restoreFixture: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		try {
			manager.install(pluginId, """
				let calls = 0;
				exports.default = {
					id: "$pluginId", name: "$pluginId", site: "https://example.invalid", lang: "en", version: "1",
					searchNovels: async function(query, page) {
						if (query.endsWith("probe")) return [{name: "calls " + calls, path: "/probe", cover: ""}];
						calls++;
						return calls == 1 ? [] : [{name: query + " unexpected retry", path: "/retry", cover: ""}];
					}
				};
			""".trimIndent())
			manager.install(failedId, """
				let calls = 0;
				exports.default = {
					id: "$failedId", name: "$failedId", site: "https://example.invalid", lang: "en", version: "1",
					searchNovels: async function(query, page) {
						if (query.endsWith("probe")) return [{name: "calls " + calls, path: "/probe", cover: ""}];
						calls++;
						if (calls == 1) throw Error("p2 synthetic terminal failure");
						return [{name: query + " retry succeeded", path: "/retry", cover: ""}];
					}
				};
			""".trimIndent())
			val source = requireNotNull(manager.getById(pluginId))
			val failedSource = requireNotNull(manager.getById(failedId))
			val fixtureSources = setOf(source.name, failedSource.name)
			sources.ensureExternalSourcesReady()
			restorePrevious = sources.setIsPinned(sources.getPinnedSources(), false)
			restoreFixture = sources.setIsPinned(listOf(source, failedSource), true)
			settings.isSearchLocalOnly = false
			settings.isSearchPinnedOnly = true
			searchPrefs.globalMode = SearchSourceMode.PINNED_ONLY
			searchPrefs.globalHasResultsOnly = false
			val active = newSearchViewModel(novelScope = true)
			vm = active
			suspend fun completed(after: Long? = null) = withTimeout(20_000) {
				active.renderSnapshots.first { snapshot ->
					(after == null || snapshot.epoch != after) &&
						active.isRenderEpochCurrent(snapshot.epoch) &&
						snapshot.items.filterIsInstance<SearchResultsListModel>().filter { !it.isLoading && it.source.name in fixtureSources }
							.mapTo(HashSet()) { it.source.name } == fixtureSources
				}
			}
			fun assertRetainedFailure(snapshot: SearchViewModel.RenderSnapshot) {
				val failed = snapshot.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == failedSource.name }
				assertTrue(failed.list.isEmpty())
				assertTrue("Expected actual synthetic parser failure", failed.error?.message?.contains("p2 synthetic terminal failure") == true)
			}
			val first = completed()
			assertRetainedFailure(first)
			assertTrue(first.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			val ticket = requireNotNull(manager.captureSearchSource(pluginId))
			val revision = manager.captureSearchRevision()
			manager.install(siblingId, """
				exports.default = {id: "$siblingId", name: "$siblingId", site: "https://example.invalid", lang: "en", version: "1",
					searchNovels: async function(query, page) { return []; }};
			""".trimIndent())
			assertTrue(manager.captureSearchRevision() > revision)
			assertTrue(manager.isSearchSourceCurrent(ticket))
			val siblingInstalled = completed().also { assertEquals(first.epoch, it.epoch) }
			assertTrue(siblingInstalled.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(siblingInstalled)
			manager.uninstall(siblingId)
			assertTrue(manager.isSearchSourceCurrent(ticket))
			val siblingRemoved = completed().also { assertEquals(first.epoch, it.epoch) }
			assertTrue(siblingRemoved.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(siblingRemoved)
			withContext(Dispatchers.Main) { active.setNovelScope(false) }
			val manga = withTimeout(20_000) {
				active.renderSnapshots.first { snapshot ->
					snapshot.epoch != siblingRemoved.epoch && active.isRenderEpochCurrent(snapshot.epoch) &&
						snapshot.items.filterIsInstance<SearchResultsListModel>().none { it.source.name in fixtureSources }
				}
			}
			withContext(Dispatchers.Main) { active.setNovelScope(true) }
			val resumed = completed(manga.epoch)
			assertTrue(resumed.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(resumed)
			withContext(Dispatchers.Main) { active.setHideLibrary(!previousHideLibrary) }
			val filtered = withTimeout(20_000) {
				active.renderSnapshots.first { snapshot ->
					snapshot.epoch == resumed.epoch && snapshot.hideLibrary == !previousHideLibrary &&
						active.isRenderEpochCurrent(snapshot.epoch) &&
						snapshot.items.filterIsInstance<SearchResultsListModel>().filter { !it.isLoading && it.source.name in fixtureSources }
							.mapTo(HashSet()) { it.source.name } == fixtureSources
				}
			}
			assertEquals("Visibility toggles must not restart the search owner", resumed.epoch, filtered.epoch)
			assertTrue(filtered.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(filtered)
			withContext(Dispatchers.Main) { active.setLocalOnly(true) }
			val localSnapshot = withTimeout(20_000) {
				active.renderSnapshots.first { snapshot ->
					snapshot.epoch != filtered.epoch && active.isRenderEpochCurrent(snapshot.epoch) &&
						snapshot.items.filterIsInstance<SearchResultsListModel>().none { it.source.name in fixtureSources }
				}
			}
			withContext(Dispatchers.Main) { active.setLocalOnly(false) }
			val remoteAgain = completed(localSnapshot.epoch)
			assertTrue(remoteAgain.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(remoteAgain)
			val probe = helper.create(source)(query + "probe", SearchKind.SIMPLE)
			assertEquals("calls 1", probe?.manga?.single()?.title)
			assertEquals("calls 1", helper.create(failedSource)(query + "probe", SearchKind.SIMPLE)?.manga?.single()?.title)
			// Explicit Retry remains distinct from filter changes and may execute a completed empty source.
			withContext(Dispatchers.Main) { active.retry() }
			val retried = completed(remoteAgain.epoch)
			assertTrue(retried.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isNotEmpty())
			assertEquals("calls 2", helper.create(source)(query + "retryprobe", SearchKind.SIMPLE)?.manga?.single()?.title)
			val recovered = retried.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == failedSource.name }
			assertNull(recovered.error)
			assertTrue(recovered.list.isNotEmpty())
			assertEquals("calls 2", helper.create(failedSource)(query + "retryprobe", SearchKind.SIMPLE)?.manga?.single()?.title)
		} finally {
			withContext(Dispatchers.Main) { vm?.setSearchActive(false) }
			vm?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
			settings.isSearchLocalOnly = true
			settings.isSearchPinnedOnly = previousPinnedOnly
			searchPrefs.globalMode = previousMode
			searchPrefs.globalHasResultsOnly = previousHasResults
			searchPrefs.globalHideLibrary = previousHideLibrary
			settings.isGlobalSearchNovelScope = previousScope
			restoreFixture?.reverse()
			restorePrevious?.reverse()
			if (manager.isInstalled(siblingId)) manager.uninstall(siblingId)
			if (manager.isInstalled(failedId)) manager.uninstall(failedId)
			manager.uninstall(pluginId)
		}
	}

	@Test fun suggestionsPreferenceAndShowProjectTheSameEligibleCandidates(): Unit = runBlocking {
		val oldHide = prefs.getBoolean(AppSettings.KEY_SUGGESTIONS_HIDE_LIBRARY, true)
		val hadHide = prefs.contains(AppSettings.KEY_SUGGESTIONS_HIDE_LIBRARY)
		val oldQuick = prefs.getBoolean(AppSettings.KEY_QUICK_FILTER, true)
		val hadQuick = prefs.contains(AppSettings.KEY_QUICK_FILTER)
		var vm: SuggestionsViewModel? = null
		try {
			prefs.edit(commit = true) {
				remove(AppSettings.KEY_SUGGESTIONS_HIDE_LIBRARY)
				putBoolean(AppSettings.KEY_QUICK_FILTER, true)
			}
			assertTrue(settings.isSuggestionsHideLibrary)
			val owned = remote(1075_001L, "owned suggestion")
			val restricted = remote(1075_002L, "private suggestion")
			val category = favourites.createCategory("1075 suggestion Normal", ListSortOrder.NEWEST, false, false, true, FavouriteSpace.NORMAL)
			favourites.updateCategoryMemberships(listOf(owned), mapOf(category.id to true), FavouriteSpace.NORMAL)
			favourite(restricted, FavouriteSpace.PRIVATE)
			suggestions.replace(listOf(MangaSuggestion(owned, 1f), MangaSuggestion(restricted, 0.9f)))
			val active = withContext(Dispatchers.Main) {
				SuggestionsViewModel(suggestions, settings, mapper, suggestionFilters.get(),
					suggestionScheduler.get(), data, MutableSharedFlow())
			}
			vm = active
			fun List<org.koitharu.kotatsu.list.ui.model.ListModel>.mangaIds() =
				filterIsInstance<MangaListModel>().map { it.id }
			suspend fun await(predicate: (List<org.koitharu.kotatsu.list.ui.model.ListModel>) -> Boolean) = withTimeout(20_000) {
				active.content.first { it is DiscoveryVisibilityList && it.isCurrent && predicate(it) }
			}
			val hidden = await { it.filterIsInstance<ListHeader>().any { row -> row.payload == SuggestionsViewModel.SHOW_LIBRARY } }
			assertTrue(hidden.mangaIds().isEmpty())
			assertTrue(hidden.none { it is EmptyState })
			val chips = hidden.filterIsInstance<QuickFilter>().single().items
			val hideChip = chips.indexOfFirst { it.data == ListFilterOption.NOT_FAVORITE }
			assertTrue(hideChip > 0)
			assertTrue(chips[hideChip - 1].data is ListFilterOption.State)
			assertTrue(chips[hideChip].isChecked)
			assertEquals(context.resources.getQuantityString(R.plurals.discovery_library_hidden, 1, 1),
				hidden.filterIsInstance<ListHeader>().single().getText(context))
			withContext(Dispatchers.Main) { active.toggleFilterOption(ListFilterOption.NOT_FAVORITE) }
			val shown = await { it.mangaIds() == listOf(owned.id) }
			assertFalse(settings.isSuggestionsHideLibrary)
			assertFalse(shown.filterIsInstance<QuickFilter>().single().items.single { it.data == ListFilterOption.NOT_FAVORITE }.isChecked)
			withContext(Dispatchers.Main) { settings.isSuggestionsHideLibrary = true }
			await { it.mangaIds().isEmpty() && it.any { row -> row is ListHeader } }
			withContext(Dispatchers.Main) {
				prefs.edit(commit = true) { putBoolean(AppSettings.KEY_QUICK_FILTER, false) }
			}
			await { it.none { row -> row is QuickFilter } && it.any { row -> row is ListHeader } }
			withContext(Dispatchers.Main) { active.showLibrary() }
			await { it.mangaIds() == listOf(owned.id) && it.none { row -> row is QuickFilter || row is ListHeader } }
			assertFalse(settings.isSuggestionsHideLibrary)
			withContext(Dispatchers.Main) { settings.isSuggestionsHideLibrary = true }
			await { it.mangaIds().isEmpty() && it.any { row -> row is ListHeader } }
			favourites.updateCategoryMemberships(listOf(owned), mapOf(category.id to false), FavouriteSpace.NORMAL)
			await { it.mangaIds() == listOf(owned.id) && it.none { row -> row is ListHeader } }
			assertTrue(settings.isSuggestionsHideLibrary)
		} finally {
			vm?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
			prefs.edit(commit = true) {
				if (hadHide) putBoolean(AppSettings.KEY_SUGGESTIONS_HIDE_LIBRARY, oldHide) else remove(AppSettings.KEY_SUGGESTIONS_HIDE_LIBRARY)
				if (hadQuick) putBoolean(AppSettings.KEY_QUICK_FILTER, oldQuick) else remove(AppSettings.KEY_QUICK_FILTER)
			}
		}
	}

	@Test fun hideLibraryReprojectsRetainedRemoteRowsWithoutProviderWork(): Unit = runBlocking {
		val manager = lnManager.get()
		val firstId = query + "owned"
		val alternativeId = query + "alternative"
		val oldMode = searchPrefs.globalMode
		val oldPinned = settings.isSearchPinnedOnly
		val oldHasResults = searchPrefs.globalHasResultsOnly
		val oldHide = searchPrefs.globalHideLibrary
		val oldScope = settings.isGlobalSearchNovelScope
		var vm: SearchViewModel? = null
		var restorePins: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		var restoreFixture: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		fun plugin(id: String, includePrivate: Boolean) = """
			let calls = 0;
			exports.default = {
				id: "$id", name: "$id", site: "https://example.invalid", lang: "en", version: "1",
				searchNovels: async function(q, page) {
					if (q === "1075-probe") return calls;
					calls++;
					return [{name: q + " same title", path: "/owned", cover: ""}${if (includePrivate) """, {name: q + " private title", path: "/private", cover: ""}""" else ""}];
				}
			};
		""".trimIndent()
		try {
			manager.install(firstId, plugin(firstId, true))
			manager.install(alternativeId, plugin(alternativeId, false))
			val first = requireNotNull(manager.getById(firstId))
			val alternative = requireNotNull(manager.getById(alternativeId))
			sources.ensureExternalSourcesReady()
			restorePins = sources.setIsPinned(sources.getPinnedSources(), false)
			restoreFixture = sources.setIsPinned(listOf(first, alternative), true)
			settings.isSearchLocalOnly = false
			settings.isSearchPinnedOnly = true
			searchPrefs.globalMode = SearchSourceMode.PINNED_ONLY
			searchPrefs.globalHasResultsOnly = false
			searchPrefs.globalHideLibrary = false
			val active = newSearchViewModel(novelScope = true)
			vm = active
			fun SearchViewModel.RenderSnapshot.group(name: String) =
				items.filterIsInstance<SearchResultsListModel>().firstOrNull { it.source.name == name }
			suspend fun awaitState(predicate: (SearchViewModel.RenderSnapshot) -> Boolean) = withTimeout(20_000) {
				active.renderSnapshots.first { active.isRenderEpochCurrent(it.epoch) && !it.loading && predicate(it) }
			}
			val initial = awaitState { it.group(first.name)?.list?.size == 2 && it.group(alternative.name)?.list?.size == 1 }
			val owned = initial.group(first.name)!!.list.single { it.manga.url.endsWith("/owned") }
			val privateRow = initial.group(first.name)!!.list.single { it.id != owned.id }
			val alternate = initial.group(alternative.name)!!.list.single()
			assertNotEquals(owned.id, alternate.id)
			assertEquals(owned.manga.title, alternate.manga.title)
			val firstCategory = favourites.createCategory("1075 Normal", ListSortOrder.NEWEST, false, false, true, FavouriteSpace.NORMAL)
			val secondCategory = favourites.createCategory("1075 Normal second", ListSortOrder.NEWEST, false, false, true, FavouriteSpace.NORMAL)
			favourites.updateCategoryMemberships(listOf(owned.manga), mapOf(firstCategory.id to true, secondCategory.id to true), FavouriteSpace.NORMAL)
			favourite(privateRow.manga, FavouriteSpace.PRIVATE)
			withContext(Dispatchers.Main) { active.setHideLibrary(true) }
			val hidden = awaitState {
				it.hideLibrary && it.hiddenCount == 1 &&
					it.group(first.name)?.list?.map { row -> row.id } == listOf(privateRow.id) &&
					it.group(alternative.name)?.list?.singleOrNull()?.id == alternate.id &&
					it.items.filterIsInstance<SearchResultsListModel>().any { group -> group.titleResId == R.string.favourites && group.list.any { row -> row.id == owned.id } }
			}
			assertEquals(initial.epoch, hidden.epoch)
			assertTrue(active.authorizeActionItems(listOf(owned)).isEmpty())
			assertFalse((hidden.group(first.name)!!.list.single() as MangaGridModel).isFavorite)
			assertEquals(1, (jsHost.call(firstId, "searchNovels", listOf("1075-probe", 1)) as Number).toInt())
			assertEquals(1, (jsHost.call(alternativeId, "searchNovels", listOf("1075-probe", 1)) as Number).toInt())
			favourites.updateCategoryMemberships(listOf(owned.manga), mapOf(firstCategory.id to false), FavouriteSpace.NORMAL)
			awaitState { it.hideLibrary && it.membership?.isCurrent == true && it.hiddenCount == 1 }
			favourites.updateCategoryMemberships(listOf(owned.manga), mapOf(secondCategory.id to false), FavouriteSpace.NORMAL)
			val restored = awaitState { it.hideLibrary && it.hiddenCount == 0 && it.group(first.name)?.list?.size == 2 }
			assertEquals(initial.epoch, restored.epoch)
			favourites.updateCategoryMemberships(listOf(owned.manga), mapOf(firstCategory.id to true), FavouriteSpace.NORMAL)
			awaitState { it.hideLibrary && it.hiddenCount == 1 }
			withContext(Dispatchers.Main) { active.setFlatView(true) }
			val flat = awaitState { it.flat && it.hiddenCount == 1 }
			assertTrue(flat.items.filterIsInstance<MangaListModel>().any { it.id == alternate.id })
			withContext(Dispatchers.Main) {
				active.setHideLibrary(false)
				active.setHideLibrary(true)
				active.setHideLibrary(false)
			}
			val shown = awaitState { !it.hideLibrary && it.hiddenCount == 0 }
			assertEquals(initial.epoch, shown.epoch)
			assertEquals(1, (jsHost.call(firstId, "searchNovels", listOf("1075-probe", 1)) as Number).toInt())
			assertEquals(1, (jsHost.call(alternativeId, "searchNovels", listOf("1075-probe", 1)) as Number).toInt())
			withContext(Dispatchers.Main) { active.setFlatView(false) }
			val beforeUninstall = awaitState { !it.flat && it.group(first.name)?.list?.size == 2 }
			val staleRow = beforeUninstall.group(first.name)!!.list.first()
			manager.uninstall(firstId)
			assertFalse("Source revision must invalidate an already rendered frame", active.isVisibilitySnapshotCurrent(beforeUninstall))
			val afterUninstall = active.currentRenderSnapshot()
			assertEquals(initial.epoch, afterUninstall.epoch)
			assertNull(afterUninstall.group(first.name))
			assertNotNull(afterUninstall.group(alternative.name))
			assertFalse(active.isCurrentActionItem(staleRow))
		} finally {
			withContext(Dispatchers.Main) { vm?.setSearchActive(false) }
			vm?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
			settings.isSearchLocalOnly = true
			settings.isSearchPinnedOnly = oldPinned
			searchPrefs.globalMode = oldMode
			searchPrefs.globalHasResultsOnly = oldHasResults
			searchPrefs.globalHideLibrary = oldHide
			settings.isGlobalSearchNovelScope = oldScope
			restoreFixture?.reverse()
			restorePins?.reverse()
			if (manager.isInstalled(alternativeId)) manager.uninstall(alternativeId)
			if (manager.isInstalled(firstId)) manager.uninstall(firstId)
		}
	}

	@Test fun filteredEmptyCatalogContinuesFromRawOffsetAndRetainsSessionOnlyState(): Unit = runBlocking {
		val manager = lnManager.get()
		val pluginId = query + "catalog"
		val oldHide = searchPrefs.globalHideLibrary
		try {
			manager.install(pluginId, """
				let pages = [];
				exports.default = {
					id: "$pluginId", name: "$pluginId", site: "https://example.invalid", lang: "en", version: "1",
					popularNovels: async function(page, options) { return []; },
					searchNovels: async function(q, page) {
						if (q === "1075-probe") return pages.join(",");
						if (q === "1075-reset") { pages = []; return []; }
						pages.push(page);
						if (page === 1) return [{name: q + " owned", path: "/owned", cover: ""}];
						if (page === 2) return [{name: q + " next", path: "/next", cover: ""}];
						return [];
					}
				};
			""".trimIndent())
			val source = requireNotNull(manager.getById(pluginId))
			sources.ensureExternalSourcesReady()
			val owned = requireNotNull(helper.create(source)(query, SearchKind.SIMPLE)).manga.single()
			favourite(owned, FavouriteSpace.NORMAL)
			jsHost.call(pluginId, "searchNovels", listOf("1075-reset", 1))
			searchPrefs.globalHideLibrary = false
			val intent = AppRouter.listIntent(context, source, MangaListFilter(query = query), SortOrder.RELEVANCE)
				.putExtra(AppRouter.KEY_CATALOG_HIDE_LIBRARY, true)
			ActivityScenario.launch<MangaListActivity>(intent).use { scenario ->
				lateinit var vm: RemoteListViewModel
				fun bind() {
					scenario.onActivity { activity ->
						val fragment = activity.supportFragmentManager.findFragmentById(R.id.container) as RemoteListFragment
						vm = ViewModelProvider(fragment)[RemoteListViewModel::class.java]
					}
				}
				bind()
				suspend fun awaitContent(predicate: (List<org.koitharu.kotatsu.list.ui.model.ListModel>) -> Boolean) = withTimeout(20_000) {
					vm.content.first { it is DiscoveryVisibilityList && it.isCurrent && predicate(it) }
				}
				val hidden = awaitContent { ButtonFooter(R.string.discovery_load_more) in it && it.none { row -> row is MangaListModel } }
				assertTrue(vm.hideLibraryEnabled)
				assertTrue(hidden.filterIsInstance<ListHeader>().any { it.buttonTextRes == R.string.show })
				assertEquals("1", jsHost.call(pluginId, "searchNovels", listOf("1075-probe", 1)))
				withContext(Dispatchers.Main) { vm.setHideLibrary(false) }
				awaitContent { it.filterIsInstance<MangaListModel>().any { row -> row.id == owned.id } }
				assertEquals("1", jsHost.call(pluginId, "searchNovels", listOf("1075-probe", 1)))
				withContext(Dispatchers.Main) { vm.setHideLibrary(true) }
				awaitContent { ButtonFooter(R.string.discovery_load_more) in it && it.none { row -> row is MangaListModel } }
				withContext(Dispatchers.Main) { vm.loadNextPage(manual = true) }
				awaitContent { it.filterIsInstance<MangaListModel>().any { row -> row.manga.url.endsWith("/next") } }
				val pages = jsHost.call(pluginId, "searchNovels", listOf("1075-probe", 1)).toString().split(",")
				assertEquals(listOf("1", "2"), pages.take(2))
				assertEquals(pages.distinct(), pages)
				scenario.recreate()
				bind()
				assertTrue(vm.hideLibraryEnabled)
				withContext(Dispatchers.Main) { vm.filterCoordinator.reset() }
				assertTrue(vm.hideLibraryEnabled)
				assertFalse(searchPrefs.globalHideLibrary)
			}
			ActivityScenario.launch<MangaListActivity>(AppRouter.listIntent(context, source, null, null)).use { scenario ->
				scenario.onActivity { activity ->
					val fragment = activity.supportFragmentManager.findFragmentById(R.id.container) as RemoteListFragment
					assertFalse(ViewModelProvider(fragment)[RemoteListViewModel::class.java].hideLibraryEnabled)
				}
			}
		} finally {
			searchPrefs.globalHideLibrary = oldHide
			if (manager.isInstalled(pluginId)) manager.uninstall(pluginId)
		}
	}

	@Test fun switchingDuringDrainKeepsTabsResponsiveAndResumesOnlyUnfinishedSources(): Unit = runBlocking {
		val manager = lnManager.get()
		val fastId = query + "fast"
		val slowId = query + "slow"
		val emptyId = query + "emptydrain"
		val previousMode = searchPrefs.globalMode
		val previousPinnedOnly = settings.isSearchPinnedOnly
		val previousHasResults = searchPrefs.globalHasResultsOnly
		val previousScope = settings.isGlobalSearchNovelScope
		val owner = SearchExecutionOwner.globalSearch
		val entered = CompletableDeferred<Unit>()
		val release = CompletableDeferred<Unit>()
		var barrier: Job? = null
		var restorePrevious: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		var restoreFixture: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		fun plugin(id: String, slow: Boolean, empty: Boolean = false) = """
			let calls = 0;
			const id = "$id";
			const gates = [];
			exports.default = {
				id: "$id", name: "$id", site: "https://example.invalid", lang: "en", version: "1",
				searchNovels: async function(q, page) {
					if (q === "ugs-probe") return calls;
					if (q === "ugs-release") {
						while (gates.length) gates.pop()();
						return calls;
					}
					calls++;
					${if (slow) "await new Promise(resolve => gates.push(resolve));" else ""}
					return ${if (empty) "[]" else """[{name: q + " " + id, path: "/result", cover: ""}]"""};
				}
			};
		""".trimIndent()
		suspend fun calls(id: String): Int =
			(jsHost.call(id, "searchNovels", listOf("ugs-probe", 1)) as Number).toInt()
		suspend fun awaitCalls(id: String, expected: Int) = withTimeout(20_000) {
			while (calls(id) < expected) delay(20)
		}
		try {
			manager.install(fastId, plugin(fastId, false))
			manager.install(slowId, plugin(slowId, true))
			manager.install(emptyId, plugin(emptyId, false, true))
			val fast = requireNotNull(manager.getById(fastId))
			val slow = requireNotNull(manager.getById(slowId))
			val empty = requireNotNull(manager.getById(emptyId))
			sources.ensureExternalSourcesReady()
			restorePrevious = sources.setIsPinned(sources.getPinnedSources(), false)
			restoreFixture = sources.setIsPinned(listOf(fast, slow, empty), true)
			settings.isSearchLocalOnly = false
			settings.isSearchPinnedOnly = true
			searchPrefs.globalMode = SearchSourceMode.PINNED_ONLY
			searchPrefs.globalHasResultsOnly = false
			val intent = Intent(context, SearchActivity::class.java)
				.putExtra(AppRouter.KEY_QUERY, query)
				.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
				.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, true)
			ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
				lateinit var vm: SearchViewModel
				lateinit var original: SearchActivity
				scenario.onActivity {
					original = it
					vm = ViewModelProvider(it)[SearchViewModel::class.java]
				}
				suspend fun awaitRetained(after: Long? = null) = withTimeout(20_000) {
					vm.renderSnapshots.first { snapshot ->
						(after == null || snapshot.epoch != after) &&
							vm.isRenderEpochCurrent(snapshot.epoch) &&
							snapshot.progress == GlobalSearchProgress(2, 3) &&
							snapshot.items.filterIsInstance<SearchResultsListModel>().any {
								it.source.name == fast.name && it.list.isNotEmpty() && !it.isLoading
							}
					}
				}
				try {
					val initial = awaitRetained()
					awaitCalls(slowId, 1)
					assertEquals(1, calls(fastId))
					assertEquals(1, calls(emptyId))
					// Covering Search must not reset the valid partial session or its requests.
					scenario.moveToState(Lifecycle.State.CREATED)
					assertTrue("Covered session must retain its valid frame", vm.isRenderEpochCurrent(initial.epoch))
					scenario.moveToState(Lifecycle.State.RESUMED)
					assertTrue("Returning must preserve the current session", vm.isRenderEpochCurrent(initial.epoch))
					assertEquals(GlobalSearchProgress(2, 3), vm.renderSnapshots.value.progress)
					assertEquals(1, calls(fastId))
					assertEquals(1, calls(emptyId))
					assertEquals(1, calls(slowId))
					// A superseding owner, unlike a covered Activity, must retire the old request.
					scenario.moveToState(Lifecycle.State.STARTED)
					val token = owner.begin {}
					jsHost.call(slowId, "searchNovels", listOf("ugs-release", 1))
					val blocked = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
						owner.run(token) {
							withContext(NonCancellable) {
								entered.complete(Unit)
								release.await()
							}
						}
					}
					barrier = blocked
					owner.attach(token, blocked)
					blocked.start()
					withTimeout(20_000) { entered.await() }
					scenario.moveToState(Lifecycle.State.RESUMED)
					awaitRetained(initial.epoch)
					scenario.onActivity { activity ->
						assertSame(original, activity)
						val manga = activity.findViewById<View>(R.id.button_search_manga)
						val novel = activity.findViewById<View>(R.id.button_search_novel)
						manga.performClick()
						assertFalse(vm.isNovelScope)
						assertTrue(manga.isEnabled && novel.isEnabled)
						novel.performClick()
						assertTrue(vm.isNovelScope)
						assertTrue(manga.isEnabled && novel.isEnabled)
					}
					val restored = awaitRetained(initial.epoch)
					assertFalse("Predecessor must still hold the barrier", blocked.isCompleted)
					assertEquals(1, calls(fastId))
					assertEquals(1, calls(emptyId))
					assertEquals("No new remote request before drain", 1, calls(slowId))
					// Check actual rendered visibility rather than only the view model.
					withTimeout(20_000) {
						var shown = false
						while (!shown) {
							scenario.onActivity { activity ->
								val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
								val adapter = recycler.adapter as SearchAdapter
								shown = recycler.isShown && adapter.items.any {
									it is SearchResultsListModel && it.source.name == fast.name && it.list.isNotEmpty()
								}
							}
							if (!shown) delay(20)
						}
					}
					assertTrue(vm.isRenderEpochCurrent(restored.epoch))
					release.complete(Unit)
					withTimeout(20_000) { blocked.join() }
					awaitCalls(slowId, 2)
					jsHost.call(slowId, "searchNovels", listOf("ugs-release", 1))
					withTimeout(20_000) {
						vm.renderSnapshots.first {
							vm.isRenderEpochCurrent(it.epoch) && it.progress == GlobalSearchProgress(3, 3) && !it.loading
						}
					}
					assertEquals(1, calls(fastId))
					assertEquals(1, calls(emptyId))
					assertEquals(2, calls(slowId))
				} finally {
					release.complete(Unit)
					barrier?.cancelAndJoin()
					jsHost.call(slowId, "searchNovels", listOf("ugs-release", 1))
				}
			}
		} finally {
			release.complete(Unit)
			barrier?.cancelAndJoin()
			settings.isSearchLocalOnly = true
			settings.isSearchPinnedOnly = previousPinnedOnly
			settings.isGlobalSearchNovelScope = previousScope
			searchPrefs.globalMode = previousMode
			searchPrefs.globalHasResultsOnly = previousHasResults
			restoreFixture?.reverse()
			restorePrevious?.reverse()
			for (id in listOf(fastId, slowId, emptyId)) if (manager.isInstalled(id)) manager.uninstall(id)
		}
	}

	@Test fun coveredSearchRejectsObsoletePrivateVisibilityOnReturn(): Unit = runBlocking {
		val normal = remote(820_093L, "Covered normal")
		val private = remote(820_094L, "Covered private")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(private, FavouriteSpace.PRIVATE)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val restricted = download(private, FavouriteSpace.PRIVATE)
		val both = setOf(allowed.manga.id, restricted.manga.id)
		PrivateFavouritesIsolation.setDisabled(db, true)
		val intent = Intent(context, SearchActivity::class.java)
			.putExtra(AppRouter.KEY_QUERY, query)
			.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
			.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
		ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
			lateinit var vm: SearchViewModel
			scenario.onActivity { vm = ViewModelProvider(it)[SearchViewModel::class.java] }
			val initial = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					!snapshot.loading && vm.isRenderEpochCurrent(snapshot.epoch) &&
						snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
							group.source == LocalMangaSource && group.list.map { it.id }.containsAll(both)
						}
				}
			}
			val oldRows = initial.items.filterIsInstance<SearchResultsListModel>()
				.single { it.source == LocalMangaSource }.list.filter { it.id in both }
			scenario.moveToState(Lifecycle.State.CREATED)
			assertTrue(vm.isRenderEpochCurrent(initial.epoch))
			PrivateFavouritesIsolation.setDisabled(db, false)
			assertTrue("Isolation changes must not restart the entire query", vm.isRenderEpochCurrent(initial.epoch))
			assertTrue(vm.authorizeActionItems(oldRows).isEmpty())
			scenario.moveToState(Lifecycle.State.RESUMED)
			val fresh = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					!snapshot.loading && snapshot.epoch == initial.epoch && vm.isRenderEpochCurrent(snapshot.epoch) &&
						snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
							group.source == LocalMangaSource && group.list.map { it.id }.toSet() == setOf(allowed.manga.id)
						}
				}
			}
			val rows = fresh.items.filterIsInstance<SearchResultsListModel>().single { it.source == LocalMangaSource }.list
			assertEquals(setOf(allowed.manga.id), vm.authorizeActionItems(rows).map { it.id }.toSet())
			assertTrue(vm.authorizeActionItems(oldRows).isEmpty())
			withTimeout(20_000) {
				var rendered = false
				while (!rendered) {
					scenario.onActivity { activity ->
						val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
						val groups = (recycler.adapter as SearchAdapter).items.filterIsInstance<SearchResultsListModel>()
							.filter { it.source == LocalMangaSource }
						if (recycler.isShown) {
							assertFalse("Protected row must not be rendered after return",
								groups.any { group -> group.list.any { it.id == restricted.manga.id } })
							rendered = groups.any { group -> group.list.any { it.id == allowed.manga.id } }
						}
					}
					if (!rendered) delay(20)
				}
			}
		}
	}

	@Test fun normalFavouriteEditsKeepTheGridAndRetireOldActions(): Unit = runBlocking {
		val manager = lnManager.get()
		val pluginId = query + "favourites"
		val oldMode = settings.listMode
		val oldBadges = prefs.getStringSet(AppSettings.KEY_MANGA_LIST_BADGES, null)?.toSet()
		try {
			settings.listMode = ListMode.GRID
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, setOf("4")) }
			val first = favourites.createCategory("First", ListSortOrder.NEWEST, false, false, true, FavouriteSpace.NORMAL)
			val second = favourites.createCategory("Second", ListSortOrder.NEWEST, false, false, true, FavouriteSpace.NORMAL)
			manager.install(pluginId, """
				let pages = [];
				exports.default = {
					id: "$pluginId", name: "$pluginId", site: "https://example.invalid", lang: "en", version: "1",
					popularNovels: async function(page, options) { return []; },
					searchNovels: async function(q, page) {
						if (q === "pages") return pages.join(",");
						pages.push(page);
						let rows = [];
						if (page === 1) for (let i = 0; i < 96; i++) rows.push({name: q + i, path: "/book/" + i, cover: ""});
						return rows;
					}
				};
			""".trimIndent())
			val source = requireNotNull(manager.getById(pluginId))
			sources.ensureExternalSourcesReady()
			val intent = AppRouter.listIntent(context, source, MangaListFilter(query = query), SortOrder.RELEVANCE)
				.putExtra(AppRouter.KEY_CATALOG_HIDE_LIBRARY, false)
			ActivityScenario.launch<MangaListActivity>(intent).use { scenario ->
				lateinit var fragment: RemoteListFragment
				lateinit var vm: RemoteListViewModel
				lateinit var list: RecyclerView
				lateinit var adapter: MangaListAdapter
				scenario.onActivity { activity ->
					fragment = activity.supportFragmentManager.findFragmentById(R.id.container) as RemoteListFragment
					vm = ViewModelProvider(fragment)[RemoteListViewModel::class.java]
					list = fragment.requireView().findViewById(R.id.recyclerView)
					adapter = list.adapter as MangaListAdapter
				}
				suspend fun awaitUi(ready: () -> Boolean) = withTimeout(20_000) {
					while (!withContext(Dispatchers.Main) { ready() }) delay(16)
				}
				val position = 36
				awaitUi { adapter.items.getOrNull(position) is MangaGridModel && !list.isLayoutRequested }
				val layout = withContext(Dispatchers.Main) { list.layoutManager as LinearLayoutManager }
				withContext(Dispatchers.Main) { layout.scrollToPositionWithOffset(position, -17) }
				fun offset() = layout.findViewByPosition(position)?.let { layout.getDecoratedTop(it) - list.paddingTop }
				awaitUi { offset() != null && !list.isLayoutRequested }
				var cleared = false
				val (before, top) = withContext(Dispatchers.Main) {
					adapter.addListListener { _, rows -> if (rows.none { it is MangaListModel }) cleared = true }
					adapter.items.drop(position).take(2).filterIsInstance<MangaGridModel>() to checkNotNull(offset())
				}
				assertEquals(2, before.size)
				assertTrue(before.none { it.isFavorite })
				val titles = before.map { it.manga }
				val original = vm.content.value as DiscoveryVisibilityList
				val loading = launch(start = CoroutineStart.UNDISPATCHED) { vm.content.first { LoadingState in it } }
				try {
					suspend fun awaitBadges(expected: Boolean) = awaitUi {
						(vm.content.value as? DiscoveryVisibilityList)?.isCurrent == true &&
							before.indices.all { index ->
								val row = adapter.items.getOrNull(position + index) as? MangaGridModel
								row?.id == before[index].id && row.isFavorite == expected
							} && !list.isLayoutRequested
					}
					favourites.updateCategoryMemberships(titles, mapOf(first.id to true))
					awaitBadges(true)
					assertTrue(original.visibilityValid)
					assertFalse(original.isCurrent)
					withContext(Dispatchers.Main) { assertFalse(fragment.onItemLongClick(before.first(), list)) }
					favourites.updateCategoryMemberships(titles, mapOf(first.id to false, second.id to true))
					awaitBadges(true)
					val undo = favourites.removeFromFavourites(titles.map { it.id })
					awaitBadges(false)
					undo.reverse()
					awaitBadges(true)
					favourites.removeCategories(listOf(second.id))
					awaitBadges(false)
					withContext(Dispatchers.Main) {
						assertFalse(cleared)
						assertEquals(top, checkNotNull(offset()))
					}
					assertFalse("No intermediate loading state", loading.isCompleted)
					assertEquals(original.revision, PrivateFavouritesIsolation.searchRevision.value)
					assertEquals("1", jsHost.call(pluginId, "searchNovels", listOf("pages", 1)))
				} finally {
					loading.cancelAndJoin()
				}
				withContext(Dispatchers.Main) { vm.setHideLibrary(true) }
				awaitUi { adapter.items.firstOrNull() is ListHeader && !list.isLayoutRequested }
				withContext(Dispatchers.Main) { cleared = false }
				favourites.updateCategoryMemberships(titles.take(1), mapOf(first.id to true))
				awaitUi { adapter.items.none { it is MangaGridModel && it.id == titles.first().id } &&
					adapter.items.any { it is MangaGridModel && it.id == titles.last().id } }
				withContext(Dispatchers.Main) { assertFalse(cleared) }
				favourite(titles.first(), FavouriteSpace.PRIVATE)
				val shared = withTimeout(20_000) { vm.content.first { it is DiscoveryVisibilityList && it.isCurrent } }
				favourites.removeFromFavourites(listOf(titles.first().id))
				assertFalse((shared as DiscoveryVisibilityList).visibilityValid)
				assertTrue(db.getPrivateFavouritesDao().isPrivateOnly(titles.first().id))
			}
		} finally {
			settings.listMode = oldMode
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, oldBadges) }
			if (manager.isInstalled(pluginId)) manager.uninstall(pluginId)
		}
	}

	@Test fun gridDownloadCompletion(): Unit = catalogCompletion(ListMode.GRID, FavouriteSpace.NORMAL)
	@Test fun listDownloadCompletion(): Unit = catalogCompletion(ListMode.DETAILED_LIST, FavouriteSpace.NORMAL)
	@Test fun privateGridDownloadCompletion(): Unit = catalogCompletion(ListMode.GRID, FavouriteSpace.PRIVATE)
	@Test fun privateListDownloadCompletion(): Unit = catalogCompletion(ListMode.DETAILED_LIST, FavouriteSpace.PRIVATE)

	@Test fun nestedGridDownloadCompletion(): Unit = catalogCompletion(ListMode.GRID, FavouriteSpace.NORMAL, nested = true)
	@Test fun nestedListDownloadCompletion(): Unit = catalogCompletion(ListMode.DETAILED_LIST, FavouriteSpace.NORMAL, nested = true)
	@Test fun nestedPrivateGridDownloadCompletion(): Unit = catalogCompletion(ListMode.GRID, FavouriteSpace.PRIVATE, nested = true)
	@Test fun nestedPrivateListDownloadCompletion(): Unit = catalogCompletion(ListMode.DETAILED_LIST, FavouriteSpace.PRIVATE, nested = true)
	@Test fun mangaGridDownloadCompletion(): Unit = catalogCompletion(ListMode.GRID, FavouriteSpace.NORMAL, mangaCatalog = true)
	@Test fun mangaListDownloadCompletion(): Unit = catalogCompletion(ListMode.DETAILED_LIST, FavouriteSpace.NORMAL, mangaCatalog = true)
	@Test fun nestedMangaGridDownloadCompletion(): Unit = catalogCompletion(ListMode.GRID, FavouriteSpace.NORMAL, true, true)
	@Test fun nestedMangaListDownloadCompletion(): Unit = catalogCompletion(ListMode.DETAILED_LIST, FavouriteSpace.NORMAL, true, true)

	@Test fun chapterTapsMangaGrid() = chapterTaps(ListMode.GRID, manga = true)
	@Test fun chapterTapsMangaList() = chapterTaps(ListMode.DETAILED_LIST, manga = true)
	@Test fun chapterTapsNovelGrid() = chapterTaps(ListMode.GRID, manga = false)
	@Test fun chapterTapsNovelList() = chapterTaps(ListMode.DETAILED_LIST, manga = false)
	@Test fun separateChapterTapsManga() = chapterTaps(ListMode.GRID, manga = true, nested = false)
	@Test fun separateChapterTapsNovel() = chapterTaps(ListMode.DETAILED_LIST, manga = false, nested = false)
	@Test fun separateChapterTapsMangaList() = chapterTaps(ListMode.DETAILED_LIST, manga = true, nested = false)
	@Test fun separateChapterTapsNovelGrid() = chapterTaps(ListMode.GRID, manga = false, nested = false)
	@Test fun toolbarChapterBatch() = chapterTaps(ListMode.GRID, manga = true, request = Request.TOOLBAR)
	@Test fun firstFiveDialogBatch() = chapterTaps(ListMode.DETAILED_LIST, manga = false, request = Request.FIRST_FIVE)

	private enum class Request { ALL, TAPS, TOOLBAR, FIRST_FIVE }

	private fun chapterTaps(mode: ListMode, manga: Boolean, nested: Boolean = true, request: Request = Request.TAPS) {
		val external = File(checkNotNull(context.getExternalFilesDir(null)), query)
		check(external.mkdir())
		externalFixture = external
		normalRoot = File(external, "Library Root").apply { check(mkdir()) }
		privateRoot = File(if (nested) normalRoot else external, "01. Other Space").apply { check(mkdir()) }
		prefs.edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, normalRoot.path)
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path)
		}
		catalogCompletion(mode, FavouriteSpace.NORMAL, nested, manga, request)
	}

	private fun useNestedDestination() {
		privateRoot = File(normalRoot, "dedicated").apply { check(mkdir()) }
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path) }
		assertEquals(privateRoot, destinations.effectiveRoot(FavouriteSpace.PRIVATE)?.canonicalFile)
	}

	// Keep ActivityScenario cleanup out of the large suspend state machine on ART.
	private suspend fun withCatalogActivity(
		intent: android.content.Intent,
		block: suspend (ActivityScenario<MangaListActivity>) -> Unit,
	) {
		ActivityScenario.launch<MangaListActivity>(intent).use { block(it) }
	}

	private fun catalogCompletion(
		mode: ListMode, space: FavouriteSpace, nested: Boolean = false, mangaCatalog: Boolean = false,
		request: Request = Request.ALL,
	): Unit = runBlocking {
		val individual = request == Request.TAPS
		if (nested && request == Request.ALL) useNestedDestination()
		val manager = lnManager.get()
		val pluginId = query + "completion"
		// Use the same two-page provider for both formats, with local pages for the real worker.
		@Suppress("UNCHECKED_CAST")
		val cache = MangaRepository.Factory::class.java.getDeclaredField("cache")
			.apply { isAccessible = true }.get(repositories) as MutableMap<MangaSource, java.lang.ref.WeakReference<MangaRepository>>
		var fixtureSource: MangaSource? = null
		val oldMode = prefs.getString(AppSettings.KEY_LIST_MODE, null)
		val oldBadges = prefs.getStringSet(AppSettings.KEY_MANGA_LIST_BADGES, null)?.toSet()
		try {
			settings.listMode = mode
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, setOf("1")) }
			manager.install(pluginId, """
				let pages = [];
				exports.default = {
					id: "$pluginId", name: "$pluginId", site: "https://example.invalid", lang: "en", version: "1",
					popularNovels: async function(page, options) { return []; },
					searchNovels: async function(q, page) {
						if (q === "pages") return pages.join(",");
						pages.push(page);
						let rows = [];
						if (page <= 2) for (let i = 0; i < 60; i++) {
							let n = (page - 1) * 60 + i;
							rows.push({name: q + n, path: "/book/" + n, cover: ""});
						}
						return rows;
					}
				};
			""".trimIndent())
			val novelSource = requireNotNull(manager.getById(pluginId))
			sources.ensureExternalSourcesReady()
			val provider = repositories.create(novelSource)
			val catalogSource = if (mangaCatalog) MissingMangaSource("COMIC_$query") else novelSource
			fixtureSource = catalogSource
			val cover = fixtureImage()
			val page = if (mangaCatalog) cover else File(root, "page.html").apply { writeText("<p>Chapter</p>") }
			val fixture = object : MangaRepository by provider {
				override val source = catalogSource
				override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?) =
					provider.getList(offset, order, filter).map {
						it.copy(source = source, coverUrl = Uri.fromFile(cover).toString(), largeCoverUrl = null)
					}
				override suspend fun getPages(chapter: MangaChapter) = listOf(
					MangaPage(id = chapter.id, url = Uri.fromFile(page).toString(), preview = null, source = source),
				)
				override suspend fun getPageUrl(page: MangaPage) = page.url
			}
			cache[catalogSource] = java.lang.ref.WeakReference<MangaRepository>(fixture)
			val source = catalogSource
			val intent = AppRouter.listIntent(context, source, MangaListFilter(query = query), SortOrder.RELEVANCE, space)
				.putExtra(AppRouter.KEY_CATALOG_HIDE_LIBRARY, true)
			withCatalogActivity(intent) { scenario ->
				lateinit var vm: RemoteListViewModel
				lateinit var list: RecyclerView
				lateinit var content: ViewGroup
				scenario.onActivity { activity ->
					val fragment = activity.supportFragmentManager.findFragmentById(R.id.container) as RemoteListFragment
					vm = ViewModelProvider(fragment)[RemoteListViewModel::class.java]
					list = fragment.requireView().findViewById(R.id.recyclerView)
					content = activity.findViewById(android.R.id.content)
				}
				val adapter = withContext(Dispatchers.Main) { list.adapter as MangaListAdapter }
				fun cards() = adapter.items.filterIsInstance<MangaListModel>()
				fun hasBadge() = (0 until content.childCount).any { content.getChildAt(it) is FloatingDownloadView }
				suspend fun awaitUi(ready: () -> Boolean) = withTimeout(20_000) {
					while (!withContext(Dispatchers.Main) { !list.isLayoutRequested && !list.hasPendingAdapterUpdates() && ready() }) delay(16)
				}
				awaitUi { cards().size == 60 }
				withContext(Dispatchers.Main) { list.scrollToPosition(adapter.itemCount - 1) }
				awaitUi { cards().size == 120 }
				val position = 63
				val layout = withContext(Dispatchers.Main) { list.layoutManager as LinearLayoutManager }
				fun offset() = layout.findViewByPosition(position)?.let { layout.getDecoratedTop(it) - list.paddingTop }
				withContext(Dispatchers.Main) { layout.scrollToPositionWithOffset(position, -17) }
				awaitUi { offset() != null }
				val before = withContext(Dispatchers.Main) { cards().map { it.id } }
				val top = withContext(Dispatchers.Main) { checkNotNull(offset()) }
				val filter = withContext(Dispatchers.Main) { vm.filterCoordinator.snapshot() }
				val visible = withContext(Dispatchers.Main) { (adapter.items[position] as MangaListModel).manga }
				assertEquals(!mangaCatalog, visible.source.isNovelSource)
				assertSame(fixture, repositories.create(visible.source))
				fun adjacentCover() = layout.findViewByPosition(position + 1)
					?.findViewById<android.widget.ImageView>(R.id.imageView_cover)
				awaitUi { adjacentCover()?.drawable != null }
				val adjacent = withContext(Dispatchers.Main) { checkNotNull(adjacentCover()) }
				fun saved() = when (val row = adapter.items.getOrNull(position)) {
					is MangaGridModel -> row.isSaved
					is MangaDetailedListModel -> row.isSaved
					else -> false
				}
				assertEquals(query, filter.listFilter.query)
				assertEquals(space == FavouriteSpace.NORMAL, vm.hideLibraryEnabled)
				withContext(Dispatchers.Main) { assertFalse(saved()) }

				// Only synthetic event names leave the fixture. Record draws separately from adapter commits.
				val trace = java.util.concurrent.CopyOnWriteArrayList<String>()
				val initial = PrivateFavouritesIsolation.searchRevision.value
				var frames = 0
				var travel = 0
				var steps = 0
				val changes = object : RecyclerView.AdapterDataObserver() {
					override fun onChanged() { trace.add("reset") }
					override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) {
						trace.add(if (start == position && count == 1) "target" else "unrelated:$start+$count")
					}
					override fun onItemRangeRemoved(start: Int, count: Int) { trace.add("remove:$count") }
					override fun onItemRangeInserted(start: Int, count: Int) { trace.add("insert:$count") }
				}
				// Exercise scrolling on every frame without reaching the pagination threshold.
				val motion = object : Runnable {
					override fun run() {
						val dy = if (steps++ % 16 < 8) 2 else -2
						list.scrollBy(0, dy)
						travel += dy
						list.postOnAnimation(this)
					}
				}
				val observer = ViewTreeObserver.OnDrawListener {
					frames++
					val event = when {
						adapter.items.none { it is MangaListModel } -> "blank"
						offset() != top - travel -> "moved"
						adjacentCover() !== adjacent || !adjacent.isShown || adjacent.drawable == null -> "cover-lost"
						saved() -> "saved"
						else -> "stable"
					}
					if ((event == "blank" || event == "moved") && PrivateFavouritesIsolation.searchRevision.value == initial) {
						trace.add("unguarded")
					}
					if (trace.lastOrNull() != event) trace.add(event)
				}
				val scroll = object : RecyclerView.OnScrollListener() {
					override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
						if ((dx != 0 || dy != 0) && "scroll" !in trace) trace.add("scroll")
					}
				}
				withContext(Dispatchers.Main) {
					adapter.registerAdapterDataObserver(changes)
					list.viewTreeObserver.addOnDrawListener(observer)
					list.addOnScrollListener(scroll)
					adapter.addListListener { old, rows ->
						if (PrivateFavouritesIsolation.searchRevision.value != initial && "revision" !in trace) trace.add("revision")
						if (old.size == rows.size) {
							val changed = old.indices.filter { old[it] != rows[it] }
							if (changed.isEmpty()) trace.add("equal")
							else if (changed != listOf(position)) trace.add("changed:$changed")
						}
						trace.add(if (rows.any { it is MangaListModel }) "rows" else "clear")
					}
				}
				val work = OneTimeWorkRequest.Builder(CatalogCompletionWorker::class.java).addTag("download").build()
				val gate = CompletableDeferred<Unit>()
				completionGates[work.id] = gate
				val scheduler = downloadScheduler.get()
				suspend fun exerciseQueue() {
					// Separate the floating indicator's WorkManager transition from all storage writes.
					trace.add("queue")
					WorkManager.getInstance(context).enqueue(work).await()
					withTimeout(20_000) {
						scheduler.observeWorks().first { rows -> rows.any { it.id == work.id && it.state == WorkInfo.State.RUNNING } }
					}
					awaitUi { hasBadge() }
					withContext(Dispatchers.Main) { list.postOnAnimation(motion) }
					awaitUi { steps >= 2 }
					trace.add("running")
					// HiltTestApplication omits both BaseApp collectors. Deliver the actual storage
					// event and run the two consumers in opposite orders on the two layouts.
					suspend fun publish(copy: LocalManga) {
						ids += copy.manga.id
						if (mode == ListMode.GRID) ownership.emit(copy)
						index.emit(copy)
						if (mode != ListMode.GRID) ownership.emit(copy)
						trace.add("indexed")
					}
					suspend fun complete(manga: Manga, owner: FavouriteSpace) {
						data.storeManga(manga, replaceExisting = true)
						val file = writeChapter(manga, owner)
						trace.add("owner")
						val previous = PrivateFavouritesIsolation.searchRevision.value
						persistDownloadOwner(db, manga.id, owner, file, strict = true, destinations = destinations)
						if (previous != PrivateFavouritesIsolation.searchRevision.value) trace.add("retired")
						val copy = LocalMangaParser(file).getManga(withDetails = false)
						local.rememberDownloadedIdentity(manga, copy)
						trace.add("storage")
						storageEvents.emit(copy)
						publish(copy)
					}
					ids += visible.id
					trace.add("visible")
					suspend fun downloadFive(title: Manga, owner: FavouriteSpace, firstId: Long) {
						val book = title.copy(source = source, description = "Fixture", chapters = (1..5).map { n ->
							SampleData.chapter.copy(id = firstId + n, number = n.toFloat(), title = "Chapter $n", source = source)
						})
						data.storeManga(book, replaceExisting = true)
						// Details queues a distinct DownloadTask per tap. Keep the same book and
						// directory, but do not reuse the worker or its open directory descriptor.
						var firstChapter: Pair<File, ByteArray>? = null
						repeat(if (individual) 5 else 1) { n ->
							val storage = async(start = CoroutineStart.UNDISPATCHED) { storageEvents.first { it != null }!! }
							val revision = PrivateFavouritesIsolation.searchRevision.value.generation
							val subset = when (request) {
								Request.ALL -> null
								Request.TAPS -> longArrayOf(firstId + n + 1)
								Request.TOOLBAR -> book.chapters.orEmpty().map { it.id }.toSet().toLongArray()
								Request.FIRST_FIVE -> ChaptersSelectMacro.FirstChapters(5, 5, book.chapters.orEmpty().first().branch)
									.selectForDownload(listOf(book)).single().second!!.toLongArray()
							}
							assertEquals(if (individual) 1 else 5, subset?.size ?: 5)
							runCatalogDownload(book, owner, trace, subset)
							val result = withTimeout(5_000) { storage.await() }
							val afterWorker = PrivateFavouritesIsolation.searchRevision.value.generation
							val parsed = LocalMangaParser(result.file).getManga(withDetails = true)
							assertEquals(if (individual) n + 1 else 5, parsed.manga.chapters.orEmpty().size)
							publish(result)
							if (individual) {
								val afterIndex = PrivateFavouritesIsolation.searchRevision.value.generation
								if (n == 0) {
									val archive = result.file.listFiles().orEmpty().single { it.extension in setOf("cbz", "epub") }
									firstChapter = archive to archive.readBytes()
								}
								firstChapter?.let { (file, bytes) -> assertTrue(bytes.contentEquals(file.readBytes())) }
								val start = withContext(Dispatchers.Main) { list.invalidate(); frames }
								awaitUi { frames > start && cards().size == 120 && saved() }
								val requests = jsHost.call(pluginId, "searchNovels", listOf("pages", 1))
								withContext(Dispatchers.Main) {
									Log.i("CatalogCompletion", "tap=${n + 1} owner=$owner workerDelta=${afterWorker - revision} " +
										"indexDelta=${afterIndex - afterWorker} rows=${adapter.items.size} frames=$frames " +
										"steps=$steps pages=$requests anchor=${offset()} expected=${top - travel} " +
										"clear=${trace.count { it == "clear" }} blank=${"blank" in trace} moved=${"moved" in trace} " +
										"coverLost=${"cover-lost" in trace} saved=${saved()} equal=${trace.count { it == "equal" }} " +
										"changes=${trace.filter { ':' in it || it == "target" }}")
								}
							}
						}
					}
					downloadFive(visible, space, 820_270L)
					awaitUi { saved() }
					trace.add("success-request")
					gate.complete(Unit)
					withTimeout(20_000) {
						scheduler.observeWorks().first { rows -> rows.any { it.id == work.id && it.state == WorkInfo.State.SUCCEEDED } }
					}
					awaitUi { !hasBadge() }
					trace.add("badge-gone")
					trace.add("other")
					complete(remote(820_201L, "other"), space)
					complete(remote(820_202L, "next"), space)
					if (space == FavouriteSpace.NORMAL) {
						assertEquals("Worker or index retired the catalog $trace", initial, PrivateFavouritesIsolation.searchRevision.value)
						assertFalse("Interruption before Private write $trace", "blank" in trace || "moved" in trace)
						trace.add("other-space")
						val separate = remote(820_203L, "separate")
						val additions = LocalMangaIndex.normalDownloadAdditions.value
						downloadFive(separate, FavouriteSpace.PRIVATE, 820_280L)
						assertEquals("Fresh isolated download retired the catalog $trace", initial, PrivateFavouritesIsolation.searchRevision.value)
						assertEquals(additions, LocalMangaIndex.normalDownloadAdditions.value)
						assertFalse(separate.id in index.normalSearchSavedIds(listOf(separate.id)))
					}
					val last = PrivateFavouritesIsolation.searchRevision.value
					val count = withContext(Dispatchers.Main) {
						list.invalidate()
						frames
					}
					awaitUi {
						val rows = vm.content.value
						frames > count && saved() && cards().size == 120 &&
							(!vm.discoveryEnabled || rows is DiscoveryVisibilityList && rows.revision == last && rows.isCurrent)
					}
					val pages = jsHost.call(pluginId, "searchNovels", listOf("pages", 1))
					trace.add(if (pages == "1,2") "pages-stable" else "requests-changed")
					assertEquals("1,2", pages)
					withContext(Dispatchers.Main) {
						list.removeCallbacks(motion)
						assertTrue(steps > 2)
						Log.i("CatalogCompletion", "comic=$mangaCatalog mode=$mode nested=$nested space=$space frames=$frames steps=$steps " +
							"clear=${trace.count { it == "clear" }} blank=${"blank" in trace} moved=${"moved" in trace} " +
							"equal=${trace.count { it == "equal" }} updates=${trace.filter { ':' in it || it == "target" }}")
						assertTrue(before == cards().map { it.id })
						assertTrue(filter == vm.filterCoordinator.snapshot())
						assertEquals("Unexpected anchor shift $trace", top - travel, offset())
						assertTrue(saved())
					}
					assertTrue("No scroll callback $trace", "scroll" in trace)
					if (space == FavouriteSpace.NORMAL) {
						assertFalse("Equivalent rows committed again $trace", "equal" in trace)
						assertTrue("Missing target update $trace", "target" in trace)
					}
					assertFalse("Visible catalog interruption $trace", trace.any {
						it in setOf("clear", "blank", "moved", "reset", "cover-lost") || ':' in it
					})
				}
				try {
					exerciseQueue()
				} finally {
					withContext(NonCancellable + Dispatchers.Main) {
						list.removeCallbacks(motion)
						adapter.unregisterAdapterDataObserver(changes)
						list.viewTreeObserver.takeIf { it.isAlive }?.removeOnDrawListener(observer)
						list.removeOnScrollListener(scroll)
						Log.i("CatalogCompletion", trace.joinToString(" ", limit = 80))
					}
					gate.complete(Unit)
					completionGates.remove(work.id)
					withContext(NonCancellable) { scheduler.delete(listOf(work.id)) }
				}
			}
		} finally {
			fixtureSource?.let { cache.remove(it) }
			prefs.edit(commit = true) {
				putString(AppSettings.KEY_LIST_MODE, oldMode)
				putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, oldBadges)
			}
			if (manager.isInstalled(pluginId)) manager.uninstall(pluginId)
			assertEquals(oldMode, prefs.getString(AppSettings.KEY_LIST_MODE, null))
			assertEquals(oldBadges, prefs.getStringSet(AppSettings.KEY_MANGA_LIST_BADGES, null))
		}
	}

	// WorkManager's queue control stays live while the injected worker publishes real chapter files.
	@Suppress("RestrictedApi")
	private suspend fun runCatalogDownload(book: Manga, space: FavouriteSpace, trace: MutableList<String>, subset: LongArray?) {
		val task = DownloadTask(book.id, false, true, subset, destinations.effectiveRoot(space),
			DownloadFormat.MULTIPLE_CBZ, true, space)
		val executor = java.util.concurrent.Executor { it.run() }
		var completed = 0
		val parameters = WorkerParameters(
			java.util.UUID.randomUUID(), task.toData(), emptyList(), WorkerParameters.RuntimeExtras(), 0, 0,
			executor, Dispatchers.IO, WorkManagerTaskExecutor(executor), workers,
			{ _, _, data ->
				val count = DownloadState.getDownloadedChapters(data)
				if (count > completed) {
					completed = count
					trace.add("chapter$count")
				}
				Futures.immediateVoidFuture()
			},
			{ _, _, _ -> Futures.immediateVoidFuture() },
		)
		val worker = workers.createWorker(context, DownloadWorker::class.java.name, parameters) as DownloadWorker
		val outcome = withContext(Dispatchers.IO) { worker.doWork() }
		assertTrue("Worker failed: $outcome", outcome is androidx.work.ListenableWorker.Result.Success)
		assertEquals(subset?.size ?: 5, completed)
	}

	@Test fun normalDownloadUpdatesVisibleCardAndUncertainOwnershipClearsBeforeRedraw(): Unit = runBlocking {
		val manager = lnManager.get()
		val pluginId = query + "download"
		val oldMode = settings.listMode
		val oldBadges = prefs.getStringSet(AppSettings.KEY_MANGA_LIST_BADGES, null)?.toSet()
		try {
			settings.listMode = ListMode.GRID
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, setOf("1")) }
			manager.install(pluginId, """
				let pages = [];
				exports.default = {
					id: "$pluginId", name: "$pluginId", site: "https://example.invalid", lang: "en", version: "1",
					popularNovels: async function(page, options) { return []; },
					searchNovels: async function(q, page) {
						if (q === "pages") return pages.join(",");
						pages.push(page);
						let rows = [];
						if (page === 1) for (let i = 0; i < 96; i++) rows.push({name: q + i, path: "/book/" + i, cover: ""});
						return rows;
					}
				};
			""".trimIndent())
			val source = requireNotNull(manager.getById(pluginId))
			sources.ensureExternalSourcesReady()
			val intent = AppRouter.listIntent(context, source, MangaListFilter(query = query), SortOrder.RELEVANCE)
				.putExtra(AppRouter.KEY_CATALOG_HIDE_LIBRARY, false)
			ActivityScenario.launch<MangaListActivity>(intent).use { scenario ->
				lateinit var fragment: RemoteListFragment
				lateinit var list: RecyclerView
				lateinit var adapter: MangaListAdapter
				scenario.onActivity { activity ->
					fragment = activity.supportFragmentManager.findFragmentById(R.id.container) as RemoteListFragment
					list = fragment.requireView().findViewById(R.id.recyclerView)
					adapter = list.adapter as MangaListAdapter
				}
				suspend fun awaitUi(ready: () -> Boolean) = withTimeout(20_000) {
					while (!withContext(Dispatchers.Main) { ready() }) delay(16)
				}
				val position = 36
				awaitUi { adapter.items.getOrNull(position) is MangaGridModel && !list.isLayoutRequested }
				val layout = withContext(Dispatchers.Main) { list.layoutManager as LinearLayoutManager }
				withContext(Dispatchers.Main) { layout.scrollToPositionWithOffset(position, -17) }
				awaitUi { layout.findViewByPosition(position) != null && !list.isLayoutRequested }
				fun offset() = layout.findViewByPosition(position)?.let { layout.getDecoratedTop(it) - list.paddingTop }
				var cleared = false
				val (before, top) = withContext(Dispatchers.Main) {
					adapter.addListListener { _, rows -> if (rows.none { it is MangaListModel }) cleared = true }
					(adapter.items[position] as MangaGridModel) to checkNotNull(offset())
				}
				assertFalse(before.isSaved)
				val revision = PrivateFavouritesIsolation.searchRevision.value
				val copy = newDownloadCopy(before.manga, 820_095L)
				// The UI need not win the storage-event race. Only the post-commit signal runs here.
				persistDownloadOwner(db, before.id, FavouriteSpace.NORMAL, copy.file, strict = true)
				local.rememberDownloadedIdentity(before.manga, copy)
				index.emit(copy)
				ownership.emit(copy)
				assertEquals(revision, PrivateFavouritesIsolation.searchRevision.value)
				awaitUi { (adapter.items.getOrNull(position) as? MangaGridModel)?.isSaved == true && !list.isLayoutRequested }
				withContext(Dispatchers.Main) {
					assertFalse("Even a transient empty submission retires the covers", cleared)
					assertEquals(before.id, (adapter.items[position] as MangaGridModel).id)
					assertEquals(top, checkNotNull(offset()))
					assertFalse(fragment.onItemLongClick(before, list))
				}
				// Hold a real ownership change open so a fast re-query cannot mask a stale draw.
				PrivateFavouritesIsolation.withSearchVisibilityMutation {
					ownership.removePath(copy.file)
					awaitUi { cleared && adapter.items.none { it is MangaListModel } }
					withContext(Dispatchers.Main) { assertFalse(fragment.onItemLongClick(before, list)) }
				}
				awaitUi { (adapter.items.getOrNull(position) as? MangaGridModel)?.id == before.id && offset() == top }
				assertEquals("1", jsHost.call(pluginId, "searchNovels", listOf("pages", 1)))
			}
		} finally {
			settings.listMode = oldMode
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, oldBadges) }
			if (manager.isInstalled(pluginId)) manager.uninstall(pluginId)
		}
	}

	@Test fun nestedDownloadStaysOutOfNormalSearchAcrossRescanAndDetailsLookup(): Unit = runBlocking {
		useNestedDestination()
		val normal = FavouriteSpace.NORMAL
		val restricted = FavouriteSpace.PRIVATE
		val control = remote(820_210L, "control")
		data.storeManga(control, replaceExisting = true)
		val allowed = download(control, normal)
		val book = remote(820_211L, "nested")
		data.storeManga(book, replaceExisting = true)
		val file = writeChapter(book, restricted)
		assertTrue(file.canonicalPath.startsWith(File(privateRoot, "downloads").path + File.separator))
		val previous = DiscoveryVisibilityList(PrivateFavouritesIsolation.searchRevision.value, emptyList())
		persistDownloadOwner(db, book.id, restricted, file, strict = true, destinations = destinations)
		assertTrue(previous.isCurrent)
		val copy = LocalMangaParser(file).getManga(withDetails = true)
		ids += copy.manga.id
		local.rememberDownloadedIdentity(book, copy)
		storageEvents.emit(copy)
		index.emit(copy)
		ownership.emit(copy)
		assertTrue(previous.isCurrent)
		val candidates = setOf(book.id, copy.manga.id)
		suspend fun verifyProjection() {
			assertTrue(index.getAll().any { it.file.canonicalFile == file.canonicalFile })
			assertTrue(searchLocalIds(allowed.manga.id).intersect(candidates).isEmpty())
			assertTrue(index.normalSearchSavedIds(candidates).isEmpty())
			assertTrue(classifier.getDownloadedIds(normal, candidates).isEmpty())
			assertTrue(book.id in classifier.getDownloadedIds(restricted, candidates))
		}
		verifyProjection()
		index.update()
		verifyProjection()
		val oldBadges = prefs.getStringSet(AppSettings.KEY_MANGA_LIST_BADGES, null)?.toSet()
		try {
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, setOf("1")) }
			val generic = mapper.toListModel(book, ListMode.GRID) as MangaGridModel
			val discovery = mapper.toNormalDiscoveryModels(listOf(book), ListMode.GRID).single() as MangaGridModel
			Log.i("CatalogCompletion", "nested genericSaved=${generic.isSaved} discoverySaved=${discovery.isSaved}")
			assertFalse(generic.isSaved)
			assertFalse(discovery.isSaved)
		} finally {
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, oldBadges) }
		}
		val dao = db.getFavouriteDownloadIndexDao()
		assertNull(dao.findEntry(normal.dbValue, book.id))
		assertTrue(resolver.findSavedManga(book, restricted)?.file?.canonicalFile == file.canonicalFile)
		// Probe the generic Details reader separately. A pass here checks the Normal
		// search boundary even if a different reader manufactures conflicting ownership.
		val resolved = resolver.findSavedManga(book, normal, forExhentaiDetails = true)
		val claimed = dao.findEntry(normal.dbValue, book.id)?.path == file.canonicalPath
		val sameFile = resolved?.file?.canonicalFile == file.canonicalFile
		Log.i("CatalogCompletion", "nested normalResolved=$sameFile normalClaimed=$claimed")
		assertNull(resolved)
		assertFalse(claimed)
		verifyProjection()
	}

	@Test fun nestedAmbiguityAndEscapesRetireNormalSnapshots(): Unit = runBlocking {
		useNestedDestination()
		val space = FavouriteSpace.PRIVATE
		suspend fun expectGuard(id: Long, path: File) {
			data.storeManga(remote(id, "guard"), replaceExisting = true)
			val before = DiscoveryVisibilityList(PrivateFavouritesIsolation.searchRevision.value, emptyList())
			persistDownloadOwner(db, id, space, path, strict = true, destinations = destinations)
			assertFalse("Uncertain write retained the old snapshot", before.isCurrent)
		}
		val downloads = File(privateRoot, "downloads").apply { check(mkdir()) }
		val outside = File(normalRoot, "outside").apply { check(createNewFile()) }
		expectGuard(820_212L, File(normalRoot, "other").apply { check(createNewFile()) })
		val link = File(downloads, "link")
		android.system.Os.symlink(outside.path, link.path)
		try {
			assertTrue(link.canonicalFile == outside)
			expectGuard(820_213L, link)
		} finally {
			check(link.delete())
			assertTrue(outside.isFile)
		}
		val original = File(downloads, "original").apply { check(createNewFile()) }
		data.storeManga(remote(820_214L, "guard"), replaceExisting = true)
		persistDownloadOwner(db, 820_214L, space, original, strict = true, destinations = destinations)
		val oldSnapshot = DiscoveryVisibilityList(PrivateFavouritesIsolation.searchRevision.value, emptyList())
		check(original.renameTo(File(downloads, "previous")))
		check(original.createNewFile())
		persistDownloadOwner(db, 820_214L, space, original, strict = true, destinations = destinations)
		Log.i("CatalogCompletion", "samePathReplacement retired=${!oldSnapshot.isCurrent}")
		assertFalse(oldSnapshot.isCurrent)
		assertTrue(index.normalSearchSavedIds(listOf(820_214L)).isEmpty())
		expectGuard(820_215L, original)
		expectGuard(820_214L, File(downloads, "replacement").apply { check(createNewFile()) })
		favourite(remote(820_216L, "membership"), space)
		expectGuard(820_216L, File(downloads, "ambiguous").apply { check(createNewFile()) })
		expectGuard(820_220L, File(downloads, "missing"))
		val conflict = File(downloads, "conflict").apply { check(createNewFile()) }
		data.storeManga(remote(820_221L, "guard"), replaceExisting = true)
		persistDownloadOwner(db, 820_221L, FavouriteSpace.NORMAL, conflict, strict = true, destinations = destinations)
		val beforeConflict = DiscoveryVisibilityList(PrivateFavouritesIsolation.searchRevision.value, emptyList())
		assertTrue(runCatching {
			persistDownloadOwner(db, 820_221L, space, conflict, strict = true, destinations = destinations)
		}.exceptionOrNull() is IllegalStateException)
		assertFalse(beforeConflict.isCurrent)
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(space.dbValue, 820_221L))
		val pending = File(downloads, "pending").apply { check(createNewFile()) }
		prefs.edit(commit = true) { putString(AppSettings.KEY_LOCAL_STORAGE, File(root, "unmounted").path) }
		expectGuard(820_222L, File(downloads, "unavailable").apply { check(createNewFile()) })
		prefs.edit(commit = true) { putString(AppSettings.KEY_LOCAL_STORAGE, normalRoot.path) }
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, normalRoot.path) }
		expectGuard(820_217L, pending)
		val shared = File(normalRoot, "downloads").apply { mkdirs() }
		expectGuard(820_218L, File(shared, "shared").apply { check(createNewFile()) })
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, root.path) }
		val ancestor = File(root, "downloads").apply { mkdirs() }
		expectGuard(820_219L, File(ancestor, "ancestor").apply { check(createNewFile()) })
	}

	@Test fun privateOwnerRequiresAnExclusiveFreshDestinationToRetainNormalRows(): Unit = runBlocking {
		suspend fun register(id: Long, file: File): Boolean {
			data.storeManga(remote(id, "guard"), replaceExisting = true)
			file.parentFile!!.mkdirs()
			if (!file.exists()) check(file.createNewFile())
			val before = PrivateFavouritesIsolation.searchRevision.value
			persistDownloadOwner(db, id, FavouriteSpace.PRIVATE, file, strict = true, destinations = destinations)
			return before == PrivateFavouritesIsolation.searchRevision.value
		}
		val path = File(privateRoot, "downloads/fresh")
		assertTrue(register(820_204L, path))
		assertFalse(register(820_205L, path))
		assertFalse(register(820_204L, File(privateRoot, "downloads/replaced")))
		assertFalse(register(820_206L, File(normalRoot, "downloads/normal")))
		val nested = File(normalRoot, "nested")
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, nested.path) }
		assertTrue(register(820_207L, File(nested, "downloads/nested")))
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, normalRoot.path) }
		assertFalse(register(820_208L, File(normalRoot, "downloads/shared")))
	}

	private suspend fun nestedCopy(folder: String = "dedicated"): Pair<Manga, LocalManga> {
		privateRoot = File(normalRoot, folder).apply { check(mkdirs()) }.canonicalFile
		prefs.edit(commit = true) { putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path) }
		val book = remote(820_231L, "nested")
		data.storeManga(book, replaceExisting = true)
		return book to download(book, FavouriteSpace.PRIVATE)
	}

	@Test fun nestedCopyDoesNotSetGenericNormalBadge(): Unit = runBlocking {
		val (book, copy) = nestedCopy()
		val before = prefs.getStringSet(AppSettings.KEY_MANGA_LIST_BADGES, null)?.toSet()
		try {
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, setOf("1")) }
			repeat(2) { pass ->
				if (pass == 1) index.update()
				assertTrue(index.getAll().any { it.file.canonicalFile == copy.file.canonicalFile })
				assertFalse((mapper.toListModel(book, ListMode.GRID) as MangaGridModel).isSaved)
				assertTrue((mapper.toListModel(book, ListMode.GRID, space = FavouriteSpace.PRIVATE) as MangaGridModel).isSaved)
				val other = book.copy(source = MissingMangaSource("OTHER_SOURCE"))
				assertFalse((mapper.toListModel(other, ListMode.GRID, space = FavouriteSpace.PRIVATE) as MangaGridModel).isSaved)
				assertFalse((mapper.toNormalDiscoveryModels(listOf(book), ListMode.GRID).single() as MangaGridModel).isSaved)
			}
		} finally {
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, before) }
		}
	}

	@Test fun nestedDetailsCannotClaimOrReadAcrossSpaces(): Unit = runBlocking {
		val (book, copy) = nestedCopy()
		val dao = db.getFavouriteDownloadIndexDao()
		val owned = resolver.findSavedManga(book, FavouriteSpace.PRIVATE)
		assertEquals(copy.file.canonicalFile, owned?.file?.canonicalFile)
		assertTrue(owned?.manga?.chapters.orEmpty().isNotEmpty())
		assertNull(dao.findEntry(FavouriteSpace.NORMAL.dbValue, book.id))
		val normal = resolver.findSavedManga(book, FavouriteSpace.NORMAL, forExhentaiDetails = true)
		assertNull(dao.findEntry(FavouriteSpace.NORMAL.dbValue, book.id))
		assertNull(normal)
		assertNull(resolver.findSavedManga(book, null))
		assertTrue(runCatching { local.getDetails(copy.manga) }.exceptionOrNull() is IllegalStateException)
		assertTrue(local.getDetails(copy.manga, FavouriteSpace.PRIVATE).chapters.orEmpty().isNotEmpty())
		assertTrue(runCatching {
			local.deleteChapters(copy.manga, setOf(copy.manga.chapters.orEmpty().first().id), FavouriteSpace.NORMAL)
		}.exceptionOrNull() is IllegalStateException)
		assertTrue(local.getPages(copy.manga.chapters.orEmpty().first()).isNotEmpty())
		assertTrue(copy.file.exists())
	}

	@Test fun nestedUnderDownloadsDoesNotInferSecondOwner(): Unit = runBlocking {
		val (book, copy) = nestedCopy("downloads/dedicated")
		val candidates = setOf(book.id, copy.manga.id)
		assertTrue(db.getFavouriteDownloadIndexDao().findEntriesByPath(copy.file.canonicalPath)
			.all { it.space == FavouriteSpace.PRIVATE.dbValue })
		repeat(2) { pass ->
			if (pass == 1) index.update()
			assertTrue(classifier.getDownloadedIds(FavouriteSpace.NORMAL, candidates).isEmpty())
			assertTrue(book.id in classifier.getDownloadedIds(FavouriteSpace.PRIVATE, candidates))
			assertTrue(index.normalSearchSavedIds(candidates).isEmpty())
		}
	}

	@Test fun nestedCopiesKeepIndependentOfflineChaptersAfterRescan(): Unit = runBlocking {
		val (book, restricted) = nestedCopy()
		val normal = download(book, FavouriteSpace.NORMAL)
		assertNotEquals(normal.file.canonicalFile, restricted.file.canonicalFile)
		val copies = mapOf(FavouriteSpace.NORMAL to normal, FavouriteSpace.PRIVATE to restricted)
		val before = copies.values.associate { copy ->
			copy.file to copy.file.walkTopDown().filter { it.isFile }.associate { it to it.readBytes() }
		}
		assertTrue(before.values.all { it.isNotEmpty() })
		repeat(2) { pass ->
			if (pass == 1) index.update()
			for ((space, copy) in copies) {
				val offline = checkNotNull(resolver.findSavedManga(book, space))
				assertEquals(copy.file.canonicalFile, offline.file.canonicalFile)
				assertTrue(local.getPages(offline.manga.chapters.orEmpty().first()).isNotEmpty())
				val otherSource = book.copy(source = MissingMangaSource("DIFFERENT_FIXTURE"))
				assertNull(resolver.findSavedManga(otherSource, space))
			}
		}
		before.values.forEach { files -> files.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) } }
	}

	@Test fun nestedCopyCannotSupplyNormalHistoryOrRemovalEvenWithStaleOwner(): Unit = runBlocking {
		val (book, copy) = nestedCopy("downloads/dedicated")
		val dao = db.getFavouriteDownloadIndexDao()
		val stale = FavouriteDownloadIndexEntity(book.id, FavouriteSpace.NORMAL.dbValue, copy.file.canonicalPath)
		dao.upsert(stale)
		db.getHistoryDao().upsert(HistoryEntity(
			mangaId = book.id, createdAt = 1L, updatedAt = 1L, chapterId = book.chapters.orEmpty().single().id,
			page = 1, scroll = 0f, percent = 0.5f, deletedAt = 0L, chaptersCount = 1, space = FavouriteSpace.NORMAL.dbValue,
		))
		assertEquals(book.id, history.getLastOrNull(FavouriteSpace.NORMAL)?.id)
		assertTrue(history.observeAllWithHistory(ListSortOrder.NEWEST, setOf(ListFilterOption.Downloaded), 10, space = FavouriteSpace.NORMAL)
			.first().isEmpty())
		assertEquals(book.id, history.observeAllWithHistory(ListSortOrder.NEWEST, setOf(ListFilterOption.NOT_DOWNLOADED), 1, space = FavouriteSpace.NORMAL)
			.first().single().manga.id)
		assertFalse(book.id in classifier.getDownloadedIds(FavouriteSpace.NORMAL))
		assertNull(resolver.findSavedManga(book, FavouriteSpace.NORMAL))
		assertFalse(local.delete(copy.manga, FavouriteSpace.NORMAL))
		assertTrue(copy.file.exists())
		assertEquals(stale.path, dao.findEntry(stale.space, book.id)?.path)
		assertEquals(stale.path, dao.findEntry(FavouriteSpace.PRIVATE.dbValue, book.id)?.path)
	}

	@Test fun transferringMembershipDoesNotTransferPrivateFilesOrCounts(): Unit = runBlocking {
		val (book, copy) = nestedCopy()
		favourite(book, FavouriteSpace.PRIVATE)
		val ownerDao = db.getFavouriteDownloadIndexDao()
		val before = ownerDao.findEntriesByPath(copy.file.canonicalPath).toSet()
		assertTrue(before.any { it.mangaId == book.id && it.space == FavouriteSpace.PRIVATE.dbValue })
		lateinit var session: org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
		InstrumentationRegistry.getInstrumentation().runOnMainSync { session = transferSession.get() }
		val original = session.isUnlocked.value
		val result = try {
			session.unlock()
			transfer.transferToNormal(setOf(book.id), NormalTransferDestination.PreserveCategories)
		} finally {
			if (original) session.unlock() else session.lock()
			check(session.isUnlocked.value == original)
		}
		assertTrue(result.isComplete)
		assertTrue(favourites.isFavorite(book.id, FavouriteSpace.NORMAL))
		assertTrue(favourites.getDownloadedCountsBySource(FavouriteSpace.NORMAL).isEmpty())
		assertEquals(listOf(book.id), favourites.getDownloadedEntries(FavouriteSpace.PRIVATE).map { it.mangaId })
		assertTrue(favourites.observeAll(ListSortOrder.NEWEST, setOf(ListFilterOption.Downloaded), 1).first().isEmpty())
		assertNull(resolver.findSavedManga(book, FavouriteSpace.NORMAL))
		assertEquals(copy.file.canonicalFile, resolver.findSavedManga(book, FavouriteSpace.PRIVATE)?.file?.canonicalFile)
		assertEquals(before, ownerDao.findEntriesByPath(copy.file.canonicalPath).toSet())
	}

	@Suppress("RestrictedApi")
	@Test
	fun runningPrivateWorkerRefreshesDetailsWithoutAnotherDownloadedPage(): Unit = runBlocking {
		val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
		if (android.os.Build.VERSION.SDK_INT >= 33 && !manager.areNotificationsEnabled()) {
			// Only grant the instrumented app notification access on a disposable emulator.
			check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
			InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
				context.packageName, android.Manifest.permission.POST_NOTIFICATIONS,
			)
		}
		val book = remote(820_232L, "paused").copy(coverUrl = Uri.fromFile(fixtureImage()).toString())
		data.storeManga(book, replaceExisting = true)
		val task = DownloadTask(
			book.id, isPaused = true, isSilent = true, chaptersIds = null, destination = privateRoot,
			format = DownloadFormat.MULTIPLE_CBZ, allowMeteredNetwork = true, favouriteSpace = FavouriteSpace.PRIVATE,
		)
		val id = java.util.UUID.randomUUID()
		val executor = java.util.concurrent.Executor { it.run() }
		val paused = CompletableDeferred<Unit>()
		val parameters = WorkerParameters(
			id, task.toData(), emptyList(), WorkerParameters.RuntimeExtras(), 0, 0,
			executor, Dispatchers.IO, WorkManagerTaskExecutor(executor), workers,
			{ _, _, progress ->
				if (DownloadState.isPaused(progress)) paused.complete(Unit)
				Futures.immediateVoidFuture()
			},
			{ _, _, _ -> Futures.immediateVoidFuture() },
		)
		val worker = workers.createWorker(context, DownloadWorker::class.java.name, parameters) as DownloadWorker
		val key = AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS
		val old = prefs.all[key] as? Boolean
		prefs.edit(commit = true) { remove(key) }
		val running = launch(Dispatchers.IO) { worker.doWork() }
		try {
			withTimeout(15_000) { paused.await() }
			for (enabled in listOf(null, true, false)) {
				if (enabled != null) prefs.edit(commit = true) { putBoolean(key, enabled) }
				assertEquals(enabled == true, settings.isPrivateDownloadNotificationDetailsEnabled)
				val expected = if (enabled == true) book.title else context.getString(R.string.manga_downloading_)
				withTimeout(15_000) {
					while (true) {
						check(running.isActive)
						val card = manager.activeNotifications.singleOrNull { it.id == id.hashCode() }?.notification
						if (card != null && card.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() == expected) {
							if (enabled == true) {
								assertNotNull(card.getLargeIcon())
							} else {
								assertEquals(Notification.VISIBILITY_SECRET, card.visibility)
								assertNull(card.getLargeIcon())
								assertNull(card.publicVersion)
								assertEquals(0, card.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
								assertEquals(expected, card.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
							}
							break
						}
						delay(50)
					}
				}
			}
		} finally {
			running.cancelAndJoin()
			manager.cancel(id.hashCode())
			prefs.edit(commit = true) { if (old == null) remove(key) else putBoolean(key, old) }
		}
	}

	@Test fun privateTaskWithoutMembershipRedactsProgressAndCompletion(): Unit = runBlocking {
		val (book, copy) = nestedCopy()
		assertFalse(db.getPrivateFavouritesDao().isPrivateOnly(book.id))
		val key = AppSettings.KEY_PRIVATE_DOWNLOAD_NOTIFICATION_DETAILS
		val old = prefs.all[key] as? Boolean
		try {
			prefs.edit(commit = true) { putBoolean(key, false) }
			val factory = notifications.create(java.util.UUID.randomUUID(), FavouriteSpace.PRIVATE, true)
			val state = DownloadState(book, isIndeterminate = false, overallTotalPages = 37, currentPage = 19)
			for (snapshot in listOf(state, state.copy(localManga = copy))) {
				val notification = factory.create(snapshot)
				assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
				assertEquals(0, notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
				assertFalse(notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains(book.title))
				assertNull(notification.getLargeIcon())
			}
			favourite(book, FavouriteSpace.PRIVATE)
			assertTrue(db.getPrivateFavouritesDao().isPrivateOnly(book.id))
			val normalTask = notifications.create(java.util.UUID.randomUUID(), FavouriteSpace.NORMAL, true)
			val card = normalTask.create(state)
			assertEquals(Notification.VISIBILITY_SECRET, card.visibility)
			assertEquals(context.getString(R.string.manga_downloading_), card.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
			assertEquals(0, card.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
			assertNull(card.getLargeIcon())
		} finally {
			prefs.edit(commit = true) { if (old == null) remove(key) else putBoolean(key, old) }
		}
	}

	@Test fun chapterPublicationCannotBeReplayedOrUsedAfterDirectoryReplacement(): Unit = runBlocking {
		val (book, copy) = nestedCopy()
		val space = FavouriteSpace.PRIVATE
		val path = copy.file.canonicalPath
		fun publish() {
			val fd = android.system.Os.open(path, android.system.OsConstants.O_RDONLY, 0)
			try {
				ChapterPublications.publish(book.id, space, copy, fd)
			} finally {
				android.system.Os.close(fd)
			}
		}
		publish()
		assertNull(ChapterPublications.previous(book.id, FavouriteSpace.NORMAL, path))
		assertNull(ChapterPublications.previous(book.id + 1, space, path))
		assertNull(ChapterPublications.consume(copy.copy()))
		val initial = PrivateFavouritesIsolation.searchRevision.value
		index.emit(copy)
		assertEquals(initial, PrivateFavouritesIsolation.searchRevision.value)
		index.emit(copy)
		assertNotEquals(initial, PrivateFavouritesIsolation.searchRevision.value)

		publish()
		val before = PrivateFavouritesIsolation.searchRevision.value
		val previous = File(root, "previous-directory")
		check(copy.file.renameTo(previous))
		check(previous.copyRecursively(copy.file))
		check(copy.file.setLastModified(previous.lastModified()))
		persistDownloadOwner(db, book.id, space, copy.file, strict = true, destinations = destinations, singleChapter = true)
		assertNotEquals(before, PrivateFavouritesIsolation.searchRevision.value)
		val after = PrivateFavouritesIsolation.searchRevision.value
		index.emit(copy)
		assertNotEquals(after, PrivateFavouritesIsolation.searchRevision.value)
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, book.id))
	}

	@Test fun independentStorageEventRetiresReplacedContainerWithoutClaimingAnotherSpace(): Unit = runBlocking {
		val (book, copy) = nestedCopy()
		val snapshot = DiscoveryVisibilityList(PrivateFavouritesIsolation.searchRevision.value, emptyList())
		val previous = File(root, "old-copy")
		check(copy.file.renameTo(previous))
		check(previous.copyRecursively(copy.file))
		check(copy.file.setLastModified(previous.lastModified()))
		index.emit(copy)
		assertFalse(snapshot.isCurrent)
		ownership.emit(copy)
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, book.id))
		assertTrue(previous.exists() && copy.file.exists())
	}

	@Test fun replacementAtUnchangedPathRetiresSnapshot(): Unit = runBlocking {
		val book = remote(820_232L, "replacement")
		data.storeManga(book, replaceExisting = true)
		val file = File(privateRoot, "downloads/item").apply { check(parentFile!!.mkdirs()); writeText("a") }
		persistDownloadOwner(db, book.id, FavouriteSpace.PRIVATE, file, strict = true)
		val previous = DiscoveryVisibilityList(PrivateFavouritesIsolation.searchRevision.value, emptyList())
		val old = File(privateRoot, "previous")
		check(file.renameTo(old))
		file.writeText("b")
		check(file.setLastModified(old.lastModified()))
		persistDownloadOwner(db, book.id, FavouriteSpace.PRIVATE, file, strict = true)
		assertFalse(previous.isCurrent)
		assertEquals("a", old.readText())
		assertEquals("b", file.readText())
	}

	@Test fun ownershipReplacementAndPrivateMembershipStillRetireSnapshots(): Unit = runBlocking {
		val manga = remote(820_096L, "Normal owner")
		val copy = newDownloadCopy(manga, manga.id)
		val snapshot = DiscoveryVisibilityList(PrivateFavouritesIsolation.searchRevision.value, emptyList())
		persistDownloadOwner(db, manga.id, FavouriteSpace.NORMAL, copy.file, strict = true)
		index.emit(copy)
		assertTrue(snapshot.isCurrent)
		assertTrue(manga.id in index.normalSearchSavedIds(listOf(manga.id)))
		persistDownloadOwner(db, manga.id, FavouriteSpace.NORMAL, File(normalRoot, "moved"), strict = true)
		assertFalse(snapshot.isCurrent)

		val protected = remote(820_097L, "Protected owner")
		favourite(protected, FavouriteSpace.PRIVATE)
		val current = DiscoveryVisibilityList(PrivateFavouritesIsolation.searchRevision.value, emptyList())
		persistDownloadOwner(db, protected.id, FavouriteSpace.NORMAL, File(normalRoot, "other"), strict = true)
		assertFalse(current.isCurrent)
	}

	@Test fun ownershipFirstRefreshesSearchAndSuggestionsWithoutRetiringTheirRows(): Unit = runBlocking {
		val manga = remote(820_098L, "Added copy")
		favourite(manga, FavouriteSpace.NORMAL)
		suggestions.replace(listOf(MangaSuggestion(manga, 1f)))
		val copy = newDownloadCopy(manga, 820_099L)
		val oldMode = settings.suggestionsListMode
		val oldHide = settings.isSuggestionsHideLibrary
		val oldBadges = prefs.getStringSet(AppSettings.KEY_MANGA_LIST_BADGES, null)?.toSet()
		var search: SearchViewModel? = null
		var suggested: SuggestionsViewModel? = null
		try {
			settings.suggestionsListMode = ListMode.GRID
			settings.isSuggestionsHideLibrary = false
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, setOf("1")) }
			val vm = newSearchViewModel()
			search = vm
			val cards = withContext(Dispatchers.Main) {
				SuggestionsViewModel(suggestions, settings, mapper, suggestionFilters.get(),
					suggestionScheduler.get(), data, MutableSharedFlow())
			}
			suggested = cards
			suspend fun searchResult(saved: Boolean) = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
						group.titleResId == R.string.favourites && group.list.any {
							it is MangaGridModel && it.id == manga.id && it.isSaved == saved
						}
					}
				}
			}
			suspend fun suggestion(saved: Boolean) = withTimeout(20_000) {
				cards.content.first { rows ->
					rows is DiscoveryVisibilityList && rows.isCurrent && rows.any {
						it is MangaGridModel && it.id == manga.id && it.isSaved == saved
					}
				} as DiscoveryVisibilityList
			}
			val before = searchResult(false)
			val original = suggestion(false)
			persistDownloadOwner(db, manga.id, FavouriteSpace.NORMAL, copy.file, strict = true)
			local.rememberDownloadedIdentity(manga, copy)
			ownership.emit(copy)
			index.emit(copy)
			assertTrue(original.isCurrent)
			assertEquals(original.revision, suggestion(true).revision)
			assertEquals(before.epoch, searchResult(true).epoch)
			assertTrue(vm.isVisibilitySnapshotCurrent(before))
		} finally {
			search?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
			suggested?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
			settings.suggestionsListMode = oldMode
			settings.isSuggestionsHideLibrary = oldHide
			prefs.edit(commit = true) { putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, oldBadges) }
		}
	}

	private suspend fun newDownloadCopy(remote: Manga, physicalId: Long): LocalManga {
		data.storeManga(remote, replaceExisting = true)
		ids += remote.id
		ids += physicalId
		val file = File(normalRoot, "downloads/book-$physicalId").apply { check(mkdirs()) }
		return LocalManga(remote.copy(id = physicalId, source = LocalMangaSource, url = Uri.fromFile(file).toString()), file)
	}

	@Test fun unchangedDownloadOwnershipDoesNotRetireSearchVisibility(): Unit = runBlocking {
		val manga = remote(820_091L, "Stable ownership")
		favourite(manga, FavouriteSpace.NORMAL)
		val copy = download(manga, FavouriteSpace.NORMAL)
		val dao = db.getFavouriteDownloadIndexDao()
		assertEquals(copy.file.canonicalPath, dao.findEntry(FavouriteSpace.NORMAL.dbValue, copy.manga.id)?.path)
		val before = PrivateFavouritesIsolation.searchRevision.value
		ownership.emit(copy)
		assertEquals("Unchanged ownership must not retire Search visibility",
			before, PrivateFavouritesIsolation.searchRevision.value)
		ownership.removePath(copy.file)
		val removed = PrivateFavouritesIsolation.searchRevision.value
		assertNull(dao.findEntry(FavouriteSpace.NORMAL.dbValue, copy.manga.id))
		ownership.emit(copy)
		assertTrue("An actual ownership write must advance the revision",
			PrivateFavouritesIsolation.searchRevision.value.generation > removed.generation)
		assertEquals(copy.file.canonicalPath, dao.findEntry(FavouriteSpace.NORMAL.dbValue, copy.manga.id)?.path)
	}

	@Test fun ordinaryDetailsRoundTripRetainsCurrentSearchFrame(): Unit = runBlocking {
		val manga = remote(820_092L, "Details return control")
		favourite(manga, FavouriteSpace.NORMAL)
		val allowed = download(manga, FavouriteSpace.NORMAL)
		val intent = Intent(context, SearchActivity::class.java)
			.putExtra(AppRouter.KEY_QUERY, query)
			.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
			.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val monitor = instrumentation.addMonitor(DetailsExpressiveActivity::class.java.name, null, false)
		var details: DetailsExpressiveActivity? = null
		try {
			ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
				lateinit var search: SearchActivity
				lateinit var vm: SearchViewModel
				lateinit var recycler: RecyclerView
				lateinit var adapter: SearchAdapter
				scenario.onActivity {
					search = it
					vm = ViewModelProvider(it)[SearchViewModel::class.java]
					recycler = it.findViewById(R.id.recyclerView)
					adapter = recycler.adapter as SearchAdapter
				}
				data class BoundRow(val epoch: Long, val model: MangaListModel, val view: View)
				fun currentRow(): BoundRow? {
					val snapshot = vm.renderSnapshots.value
					if (snapshot.loading || !vm.isRenderEpochCurrent(snapshot.epoch) ||
						!recycler.isShown || recycler.hasPendingAdapterUpdates()) return null
					val position = adapter.items.indexOfFirst {
						it is SearchResultsListModel && it.source == LocalMangaSource &&
							it.list.any { row -> row.id == allowed.manga.id }
					}
					val group = adapter.items.getOrNull(position) as? SearchResultsListModel ?: return null
					val holder = recycler.findViewHolderForAdapterPosition(position)
					if (holder == null) {
						recycler.scrollToPosition(position)
						return null
					}
					val groupHolder = holder as? AdapterDelegateViewBindingViewHolder<*, *> ?: return null
					if (groupHolder.item !== group || !holder.itemView.isShown) return null
					val nested = holder.itemView.findViewById<RecyclerView>(R.id.recyclerView)
					if (nested.hasPendingAdapterUpdates()) return null
					val cardPosition = group.list.indexOfFirst { it.id == allowed.manga.id }
					val card = nested.findViewHolderForAdapterPosition(cardPosition) as? AdapterDelegateViewBindingViewHolder<*, *> ?: return null
					val model = group.list[cardPosition]
					return if (card.item === model && card.itemView.isShown) BoundRow(snapshot.epoch, model, card.itemView) else null
				}
				suspend fun awaitRow(): BoundRow = withTimeout(20_000) {
					var row: BoundRow? = null
					while (row == null) {
						row = withContext(Dispatchers.Main) { currentRow() }
						if (row == null) delay(20)
					}
					checkNotNull(row)
				}
				val initial = awaitRow()
				val revision = PrivateFavouritesIsolation.searchRevision.value
				val policy = searchCache.capturePolicy()
				var returning = false
				var returnFrames = 0
				var blankFrames = 0
				var changedFrames = 0
				val returnDraw = CompletableDeferred<Unit>()
				val observer = ViewTreeObserver.OnDrawListener {
					if (returning && search.viewBinding.root.isShown && recycler.windowVisibility == View.VISIBLE) {
						returnFrames++
						if (PrivateFavouritesIsolation.searchRevision.value != revision || !searchCache.isCurrent(policy)) {
							changedFrames++
						} else if (!recycler.isShown || !vm.isRenderEpochCurrent(initial.epoch) ||
							adapter.items.filterIsInstance<SearchResultsListModel>().none { group -> group.list.any { it === initial.model } }) {
							blankFrames++
						}
						returnDraw.complete(Unit)
					}
				}
				try {
					withContext(Dispatchers.Main) {
						search.viewBinding.root.viewTreeObserver.addOnDrawListener(observer)
						assertSame(initial.model, checkNotNull(currentRow()).model)
						assertTrue("Bound Local card must open Details", initial.view.performClick())
					}
					val opened = instrumentation.waitForMonitorWithTimeout(monitor, 20_000) as? DetailsExpressiveActivity
						?: error("The Search card did not open Details")
					details = opened
					withTimeout(20_000) {
						while (!withContext(Dispatchers.Main) {
							opened.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && opened.hasWindowFocus()
						}) delay(20)
					}
					assertTrue("Ordinary Details must not retire a valid result frame", vm.isRenderEpochCurrent(initial.epoch))
					withContext(Dispatchers.Main) {
						returning = true
						opened.onBackPressedDispatcher.onBackPressed()
					}
					withTimeout(20_000) { returnDraw.await() }
					val restored = awaitRow()
					withContext(Dispatchers.Main) {
						returning = false
						val evidence = "returnFrames=$returnFrames blankFrames=$blankFrames changedFrames=$changedFrames"
						Log.i("UnifiedSearchSession", evidence)
						assertTrue("No return frame was observed: $evidence", returnFrames > 0)
						assertEquals("Controlled fixture changed visibility dependencies: $evidence", 0, changedFrames)
						assertEquals("Valid results must not disappear on Details return: $evidence", 0, blankFrames)
						assertEquals(initial.epoch, restored.epoch)
						assertSame(initial.model, restored.model)
					}
				} finally {
					withContext(NonCancellable + Dispatchers.Main) {
						returning = false
						search.viewBinding.root.viewTreeObserver.takeIf { it.isAlive }?.removeOnDrawListener(observer)
						details?.takeUnless { it.isFinishing || it.isDestroyed }?.finish()
					}
				}
			}
		} finally {
			instrumentation.removeMonitor(monitor)
		}
	}

	private suspend fun searchLocalIds(normalControl: Long): Set<Long> {
		val vm = newSearchViewModel()
		return try {
			// A missing allowed control is a fixture/harness failure, not a successful privacy test.
			val models = withTimeout(20_000) {
				vm.list.first { items ->
					items.filterIsInstance<SearchResultsListModel>().any { group ->
						group.source == LocalMangaSource && group.list.any { it.id == normalControl }
					}
				}
			}
			models.filterIsInstance<SearchResultsListModel>()
				.filter { it.source == LocalMangaSource }
				.flatMap { it.list }.mapTo(HashSet()) { it.id }
		} finally {
			vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
		}
	}

	private suspend fun newSearchViewModel(novelScope: Boolean = false): SearchViewModel = withContext(Dispatchers.Main) {
		SearchViewModel(
			SavedStateHandle(mapOf(
				AppRouter.KEY_QUERY to query,
				AppRouter.KEY_KIND to SearchKind.SIMPLE,
				AppRouter.KEY_CATALOG_NOVEL_SCOPE to novelScope,
			)),
			mapper, helper, sources, history, favourites, settings, searchPrefs, searchCache,
		).also { it.setSearchActive(true) }
	}

	private suspend fun favourite(manga: Manga, space: FavouriteSpace) {
		data.storeManga(manga, replaceExisting = true)
		val category = favourites.createCategory("UGS fixture ${manga.id}", ListSortOrder.NEWEST, false, false, true, space)
		favourites.updateCategoryMemberships(listOf(manga), mapOf(category.id to true), space)
	}

	private fun remote(id: Long, suffix: String): Manga {
		ids += id
		val source = MissingMangaSource("P2_FIXTURE")
		return SampleData.manga.copy(
			id = id, title = "$query $suffix", altTitles = emptySet(), source = source,
			url = "/p2/$id", contentRating = null, tags = emptySet(), coverUrl = null, largeCoverUrl = null,
			chapters = listOf(SampleData.chapter.copy(
				id = id * 10, title = "Chapter 1", number = 1f, scanlator = null, source = source,
			)),
		)
	}

	private fun fixtureImage(): File = File(root, "fixture.png").apply {
		if (!exists()) {
			val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
			bitmap.eraseColor(android.graphics.Color.WHITE)
			try { outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
			finally { bitmap.recycle() }
		}
	}

	private suspend fun writeChapter(remote: Manga, space: FavouriteSpace): File {
		val destination = if (space == FavouriteSpace.NORMAL) normalRoot else privateRoot
		val image = fixtureImage()
		val chapter = remote.chapters.orEmpty().single()
		val output = LocalMangaOutput.getOrCreate(destination, remote, DownloadFormat.MULTIPLE_CBZ)
		try {
			output.addPage(IndexedValue(0, chapter), image, 0, MimeType("image/png"))
			assertTrue(output.flushChapter(chapter))
			output.finish()
		} finally { output.close() }
		return output.rootFile
	}

	private suspend fun download(remote: Manga, space: FavouriteSpace): LocalManga {
		val copy = LocalMangaParser(writeChapter(remote, space)).getManga(withDetails = true)
		ids += copy.manga.id
		assertTrue(copy.file.exists())
		index.put(copy)
		ownership.emit(copy)
		db.getFavouriteDownloadIndexDao().upsert(listOf(
			FavouriteDownloadIndexEntity(remote.id, space.dbValue, copy.file.canonicalPath),
		))
		local.rememberDownloadedIdentity(remote, copy)
		assertEquals(copy.file.canonicalPath, db.getFavouriteDownloadIndexDao().findEntry(space.dbValue, remote.id)?.path)
		assertTrue(index.getAll().any { it.manga.id == copy.manga.id && it.file.canonicalFile == copy.file.canonicalFile })
		return copy
	}
}

private val completionGates = java.util.concurrent.ConcurrentHashMap<java.util.UUID, CompletableDeferred<Unit>>()

/** Queue-only control. No network, title, file or download metadata. */
class CatalogCompletionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
	override suspend fun doWork(): Result {
		withTimeout(30_000) { checkNotNull(completionGates[id]).await() }
		return Result.success()
	}
}
