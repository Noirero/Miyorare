package org.koitharu.kotatsu.search.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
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
import androidx.work.Configuration
import androidx.work.WorkManager
import com.hannesdorfmann.adapterdelegates4.dsl.AdapterDelegateViewBindingViewHolder
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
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
import org.koitharu.kotatsu.alternatives.domain.AlternativeSearchEvent
import org.koitharu.kotatsu.alternatives.domain.AlternativesUseCase
import org.koitharu.kotatsu.alternatives.domain.MigrationGlobalSearchBridge
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.model.parcelable.ParcelableMangaListFilter
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.DownloadFormat
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteDownloadOwnershipIndex
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.domain.LegacyFavouriteDownloadReconciler
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.lnreader.LnPluginManager
import org.koitharu.kotatsu.lnreader.js.JsHost
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.index.LocalMangaIndexEntity
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.local.library.LocalContentType
import org.koitharu.kotatsu.local.library.LocalReadingFilter
import org.koitharu.kotatsu.local.library.SmartLocalLibrary
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.toTitleCase
import org.koitharu.kotatsu.search.domain.SearchExecutionOwner
import org.koitharu.kotatsu.search.domain.MangaSearchRepository
import org.koitharu.kotatsu.suggestions.data.SuggestionEntity
import org.koitharu.kotatsu.parsers.model.MangaTag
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
import org.koitharu.kotatsu.backup.local.data.model.MangaBackup
import org.koitharu.kotatsu.sync.data.SyncSettings
import org.koitharu.kotatsu.sync.data.model.SyncContent
import org.koitharu.kotatsu.sync.data.model.SyncFavourite
import org.koitharu.kotatsu.sync.data.model.SyncSnapshot
import org.koitharu.kotatsu.sync.domain.GoogleDriveSyncRepository
import org.koitharu.kotatsu.tsuki.TsukiPluginManager
import org.koitharu.kotatsu.tsuki.model.TsukiPluginProvider
import org.koitharu.kotatsu.tsuki.model.TsukiSourceIdentity
import org.koitharu.kotatsu.tsuki.model.TsukiPluginState
import org.koitharu.kotatsu.tsuki.runtime.TsukiPluginRuntime
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipFile
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider

/** Synthetic archives through the real legacy Local index and global Search publication path. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class PrivateLocalSearchRuntimeTest {
	@get:Rule val hiltRule = HiltAndroidRule(this)
	@Inject lateinit var db: MangaDatabase
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var data: MangaDataRepository
	@Inject lateinit var local: LocalMangaRepository
	@Inject lateinit var index: LocalMangaIndex
	@Inject lateinit var ownership: FavouriteDownloadOwnershipIndex
	@Inject lateinit var legacyReconciler: Provider<LegacyFavouriteDownloadReconciler>
	@Inject lateinit var destinations: DownloadDestinationStore
	@Inject lateinit var favourites: FavouritesRepository
	@Inject lateinit var history: HistoryRepository
	@Inject lateinit var sources: MangaSourcesRepository
	@Inject lateinit var mapper: MangaListMapper
	@Inject lateinit var helper: SearchV2Helper.Factory
	@Inject lateinit var searchPrefs: SearchSourcePreferences
	@Inject lateinit var searchCache: SearchResultCache
	@Inject lateinit var suggestionRepository: MangaSearchRepository
	@Inject lateinit var lnManager: Provider<LnPluginManager>
	@Inject lateinit var tsukiManager: Provider<TsukiPluginManager>
	@Inject lateinit var tsukiRuntime: Provider<TsukiPluginRuntime>
	@Inject lateinit var jsHost: JsHost
	@Inject lateinit var alternatives: AlternativesUseCase
	@Inject lateinit var migrationBridge: MigrationGlobalSearchBridge
	@Inject lateinit var smartLocal: SmartLocalLibrary
	@Inject lateinit var nativeBackup: Provider<org.koitharu.kotatsu.backup.local.data.LocalBackupRepository>
	@Inject lateinit var privateBackupSecurity: Provider<org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore>
	@Inject lateinit var driveSync: Provider<GoogleDriveSyncRepository>
	@Inject lateinit var driveSyncSettings: Provider<SyncSettings>

	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val prefs get() = PreferenceManager.getDefaultSharedPreferences(context)
	private lateinit var root: File
	private lateinit var normalRoot: File
	private lateinit var privateRoot: File
	private var savedNormalRoot: String? = null
	private var savedPrivateRoot: String? = null
	private var savedLocalOnly = false
	private var savedFlat = false
	private var savedNsfw = false
	private val ids = HashSet<Long>()
	private val query = "p2ownership" + System.nanoTime().toString().replace("-", "")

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
		db.clearAllTables()
		Unit
	}

	@Test fun temporarilyUnavailablePrivateRootPreservesIndexAndIsolationAcrossRebuild(): Unit = runBlocking {
		val normal = remote(820_151L, "Available control")
		val restricted = remote(820_152L, "Unavailable private")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(restricted, FavouriteSpace.PRIVATE)
		val allowedCopy = download(normal, FavouriteSpace.NORMAL)
		val privateCopy = download(restricted, FavouriteSpace.PRIVATE)
		val dao = db.getLocalMangaIndexDao()
		val originalPath = requireNotNull(dao.findPath(privateCopy.manga.id))
		val originalAlias = index.getDownloadAliasPaths(listOf(restricted.id))
		assertEquals(privateCopy.file.canonicalPath, originalAlias[restricted.id])
		assertTrue(db.getPrivateFavouritesDao().isPrivateOnly(restricted.id))
		val protectedIds = setOf(restricted.id, privateCopy.manga.id)
		assertFalse(searchLocalIds(allowedCopy.manga.id).any { it in protectedIds })

		// Only move the test-owned root; the configured destination remains unchanged.
		val unavailable = File(root, "private-unavailable")
		assertFalse(unavailable.exists())
		assertTrue(privateRoot.renameTo(unavailable))
		try {
			assertFalse(privateRoot.exists())
			assertEquals(privateRoot, destinations.effectiveRoot(FavouriteSpace.PRIVATE)?.canonicalFile)
			index.update()
			val retainedPath = dao.findPath(privateCopy.manga.id)
			val retainedAlias = index.getDownloadAliasPaths(listOf(restricted.id))
			assertFalse("Normal search must exclude the protected fixture while storage is unavailable",
				searchLocalIds(allowedCopy.manga.id).any { it in protectedIds })
			assertEquals("An unavailable configured root is not evidence of deletion", originalPath, retainedPath)
			assertEquals("Unavailable storage must not discard the download alias", originalAlias, retainedAlias)
		} finally {
			check(unavailable.renameTo(privateRoot)) { "Could not restore the test-owned root" }
		}
		assertTrue(privateCopy.file.exists())
		index.update()
		assertFalse("Reconnect must preserve Normal isolation",
			searchLocalIds(allowedCopy.manga.id).any { it in protectedIds })
		assertEquals(originalPath, dao.findPath(privateCopy.manga.id))
		assertEquals(originalAlias, index.getDownloadAliasPaths(listOf(restricted.id)))
	}

	@Test fun unavailableNestedPrivateRootSurvivesLookupPruneAndConfirmedReconnectDeletion(): Unit = runBlocking {
		privateRoot = File(normalRoot, "downloads/private-destination").apply { check(mkdirs()) }.canonicalFile
		prefs.edit(commit = true) {
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path)
		}
		val normal = remote(820_171L, "Nested Normal control")
		val restricted = remote(820_172L, "Nested offline Private")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(restricted, FavouriteSpace.PRIVATE)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val copy = download(restricted, FavouriteSpace.PRIVATE)
		val dao = db.getLocalMangaIndexDao()
		val originalPath = requireNotNull(dao.findPath(copy.manga.id))
		val originalAlias = index.getDownloadAliasPaths(listOf(restricted.id))
		assertEquals(copy.file.canonicalPath, originalAlias[restricted.id])
		assertFalse(searchLocalIds(allowed.manga.id).any { it == restricted.id || it == copy.manga.id })
		val unavailable = File(root, "nested-unavailable")
		assertTrue(privateRoot.renameTo(unavailable))
		try {
			assertTrue(normalRoot.isDirectory)
			assertFalse(privateRoot.exists())
			assertNull(index.get(copy.manga.id, false))
			assertNull(index.get(restricted.id, false))
			assertEquals(originalPath, dao.findPath(copy.manga.id))
			assertEquals(originalAlias, index.getDownloadAliasPaths(listOf(restricted.id)))
			// Inserting another fixture invalidates the list; download() exercises cold-list pruning.
			val control = remote(820_173L, "Fresh Normal control")
			favourite(control, FavouriteSpace.NORMAL)
			val fresh = download(control, FavouriteSpace.NORMAL)
			assertEquals(originalPath, dao.findPath(copy.manga.id))
			assertEquals(originalAlias, index.getDownloadAliasPaths(listOf(restricted.id)))
			index.update()
			assertEquals(originalPath, dao.findPath(copy.manga.id))
			assertEquals(originalAlias, index.getDownloadAliasPaths(listOf(restricted.id)))
			assertFalse(searchLocalIds(fresh.manga.id).any { it == restricted.id || it == copy.manga.id })
		} finally {
			check(unavailable.renameTo(privateRoot)) { "Could not restore the test-owned nested root" }
		}
		assertTrue(copy.file.exists())
		index.update()
		assertEquals(originalPath, dao.findPath(copy.manga.id))
		assertEquals(originalAlias, index.getDownloadAliasPaths(listOf(restricted.id)))
		assertFalse(searchLocalIds(allowed.manga.id).any { it == restricted.id || it == copy.manga.id })

		// A confirmed deletion on readable storage must still retire the exact row and alias.
		assertTrue(copy.file.deleteRecursively())
		assertNull(index.get(copy.manga.id, false))
		assertNull(index.get(restricted.id, false))
		assertNull(dao.findPath(copy.manga.id))
		assertTrue(index.getDownloadAliasPaths(listOf(restricted.id)).isEmpty())
		assertTrue(allowed.manga.id in searchLocalIds(allowed.manga.id))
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
		val rawIds = local.getList(0, SortOrder.RELEVANCE, MangaListFilter(query = query)).map { it.id }.toSet()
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
		assertTrue(local.getList(0, SortOrder.RELEVANCE, MangaListFilter(query = query)).any { it.id == restricted.manga.id })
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
		assertTrue(local.getList(0, SortOrder.RELEVANCE, MangaListFilter(query = query)).any { it.id == restricted.manga.id })
		assertFalse("Unknown space in a shared download destination must not publish", restricted.manga.id in searchLocalIds(allowed.manga.id))
		PrivateFavouritesIsolation.setDisabled(db, true)
		assertTrue("Existing explicit exception still permits the unowned copy", restricted.manga.id in searchLocalIds(allowed.manga.id))
		PrivateFavouritesIsolation.setDisabled(db, false)
		assertFalse(restricted.manga.id in searchLocalIds(allowed.manga.id))
	}

	@Test fun legacySharedOwnershipRepairRetiresPublishedNormalSearchRows(): Unit = runBlocking {
		// Actual startup repair, not a test-only direct DAO deletion. The historical duplicate
		// rows are deliberate fixture input; the reconciler is the only mutation after publication.
		privateRoot = normalRoot
		prefs.edit(commit = true) {
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, normalRoot.path)
		}
		assertEquals(normalRoot, destinations.effectiveRoot(FavouriteSpace.PRIVATE)?.canonicalFile)
		val control = remote(820_161L, "Legacy Normal control")
		val shared = remote(820_162L, "Legacy ambiguous ownership")
		favourite(control, FavouriteSpace.NORMAL)
		favourite(shared, FavouriteSpace.NORMAL)
		favourite(shared, FavouriteSpace.PRIVATE)
		val allowed = download(control, FavouriteSpace.NORMAL)
		val candidate = download(shared, FavouriteSpace.NORMAL)
		val dao = db.getFavouriteDownloadIndexDao()
		dao.upsert(FavouriteDownloadIndexEntity(shared.id, FavouriteSpace.PRIVATE.dbValue, candidate.file.canonicalPath))
		val beforeRows = dao.findEntries(listOf(shared.id))
		assertEquals(setOf(FavouriteSpace.NORMAL.dbValue, FavouriteSpace.PRIVATE.dbValue), beforeRows.map { it.space }.toSet())
		assertEquals(setOf(candidate.file.canonicalPath), beforeRows.map { it.path }.toSet())
		val beforeIds = setOf(allowed.manga.id, candidate.manga.id)
		assertEquals(beforeIds, local.revalidateNormalSearchTargets(listOf(allowed, candidate)).map { it.manga.id }.toSet())
		val migrationPrefs = context.getSharedPreferences("legacy_favourite_download_reconcile", android.content.Context.MODE_PRIVATE)
		val completeKey = "v3_all_spaces_complete"
		val hadComplete = migrationPrefs.contains(completeKey)
		val savedComplete = migrationPrefs.getBoolean(completeKey, false)
		val vm = newSearchViewModel()
		try {
			suspend fun current(expected: Set<Long>) = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					val rows = snapshot.items.filterIsInstance<SearchResultsListModel>()
						.filter { it.source == LocalMangaSource }.flatMap { it.list }
					rows.map { it.id }.toSet() == expected && vm.renderEpochFor(snapshot.items) == snapshot.epoch
				}
			}
			val published = current(beforeIds)
			val retained = published.items.filterIsInstance<SearchResultsListModel>().single { it.source == LocalMangaSource }
				.list.single { it.id == candidate.manga.id }
			assertEquals(listOf(retained), vm.authorizeActionItems(listOf(retained)))
			val revisionBefore = PrivateFavouritesIsolation.searchRevision.value
			check(migrationPrefs.edit().remove(completeKey).commit())
			legacyReconciler.get().reconcileOnce()
			// Verify the actual repair committed and did not delete the files, before judging Search.
			assertTrue("Legacy repair must remove both ambiguous ownership rows", dao.findEntries(listOf(shared.id)).isEmpty())
			assertTrue(candidate.file.exists())
			assertEquals(setOf(allowed.manga.id), local.revalidateNormalSearchTargets(listOf(allowed, candidate)).map { it.manga.id }.toSet())
			val renderCurrent = vm.isRenderEpochCurrent(published.epoch)
			Log.i("PrivateLocalSearch", "Legacy repair: revisionBefore=$revisionBefore revisionAfter=${PrivateFavouritesIsolation.searchRevision.value} renderCurrent=$renderCurrent")
			assertTrue("The old physical action must be rejected after actual repair", vm.authorizeActionItems(listOf(retained)).isEmpty())
			assertFalse("Committed ownership repair must retire the previous render epoch", renderCurrent)
			current(setOf(allowed.manga.id))
		} finally {
			withContext(Dispatchers.Main) { vm.setSearchActive(false) }
			vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
			check(migrationPrefs.edit().apply {
				if (hadComplete) putBoolean(completeKey, savedComplete) else remove(completeKey)
			}.commit())
		}
	}

	@Test fun ambiguousCanonicalAliasesCannotHideProtectedIdentity(): Unit = runBlocking {
		val allowedRemote = remote(820_031L, "Normal control")
		val normal = remote(820_032L, "Ambiguous")
		val protected = remote(820_033L, "Private alias")
		favourite(allowedRemote, FavouriteSpace.NORMAL)
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(protected, FavouriteSpace.PRIVATE)
		val allowed = download(allowedRemote, FavouriteSpace.NORMAL)
		val ambiguous = download(normal, FavouriteSpace.NORMAL)
		local.rememberDownloadedIdentity(protected, ambiguous)
		assertTrue(db.getPrivateFavouritesDao().isPrivateOnly(protected.id))
		assertEquals(ambiguous.file.canonicalPath, index.getDownloadAliasPaths(listOf(protected.id))[protected.id])
		assertNull("Fixture must exercise an ambiguous canonical identity", index.getCanonicalRemoteIds(listOf(ambiguous.manga.id))[ambiguous.manga.id])
		assertFalse("A protected alias cannot be discarded as an authorization decision", ambiguous.manga.id in searchLocalIds(allowed.manga.id))
	}

	@Test fun capturedLocalTargetsRecheckIsolationAndCurrentIndexIdentity(): Unit = runBlocking {
		val normal = remote(820_041L, "Retained normal")
		val private = remote(820_042L, "Retained private")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(private, FavouriteSpace.PRIVATE)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val restricted = download(private, FavouriteSpace.PRIVATE)
		val retained = listOf(allowed, restricted)
		val both = retained.mapTo(HashSet()) { it.manga.id }
		val normalOnly = setOf(allowed.manga.id)
		val filter = MangaListFilter(query = query)
		val dao = db.getLocalMangaIndexDao()

		PrivateFavouritesIsolation.setDisabled(db, true)
		assertEquals(both, local.revalidateNormalSearchTargets(retained).map { it.manga.id }.toSet())
		assertTrue(local.getNormalSearchList(0, SortOrder.RELEVANCE, filter).map { it.id }.containsAll(both))
		val search = helper.create(LocalMangaSource)
		val captured = requireNotNull(search(query, SearchKind.SIMPLE))
		assertEquals("The helper must preserve both physical targets before re-enabling isolation",
			both, captured.localTargets.map { it.manga.id }.toSet())
		assertEquals(both, search.revalidateLocalResultIds(captured, both))
		PrivateFavouritesIsolation.setDisabled(db, false)
		assertEquals("The retained exception snapshot must not authorize the old Private target",
			normalOnly, local.revalidateNormalSearchTargets(retained).map { it.manga.id }.toSet())
		assertEquals("Revalidation after mapping must reject the retained Private search result",
			normalOnly, search.revalidateLocalResultIds(captured, both))

		PrivateFavouritesIsolation.setDisabled(db, true)
		assertEquals(both, local.revalidateNormalSearchTargets(retained).map { it.manga.id }.toSet())
		// Model the interval after a Room path update but before an in-memory snapshot is discarded.
		val changed = File(root, "changed-index-path").canonicalPath
		dao.upsert(LocalMangaIndexEntity(restricted.manga.id, changed))
		assertEquals(changed, dao.findPath(restricted.manga.id))
		assertEquals("The old physical target must not survive an index path change",
			normalOnly, local.revalidateNormalSearchTargets(retained).map { it.manga.id }.toSet())
		assertEquals(normalOnly, search.revalidateLocalResultIds(captured, both))
		dao.delete(restricted.manga.id)
		assertNull(dao.findPath(restricted.manga.id))
		assertEquals("The exception cannot resurrect a confirmed removed row",
			normalOnly, local.revalidateNormalSearchTargets(retained).map { it.manga.id }.toSet())
		assertEquals(normalOnly, search.revalidateLocalResultIds(captured, both))
		val current = local.getNormalSearchList(0, SortOrder.RELEVANCE, filter).map { it.id }.toSet()
		assertTrue("Normal control must remain available", allowed.manga.id in current)
		assertFalse("A stale owning list must not resurrect the removed row", restricted.manga.id in current)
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
					} && vm.renderEpochFor(snapshot.items) == snapshot.epoch
				}
			}
			val items = initial.items.filterIsInstance<SearchResultsListModel>().single { it.source == LocalMangaSource }
				.list.filter { it.id in both }
			val oldRender = requireNotNull(vm.renderEpochFor(initial.items))
			assertEquals(both, vm.authorizeActionItems(items).map { it.id }.toSet())
			PrivateFavouritesIsolation.setDisabled(db, false)
			assertFalse("The old adapter generation must not remain renderable", vm.isRenderEpochCurrent(oldRender))
			assertNull("Old rows must not be relabeled with a fresh epoch", vm.renderEpochFor(initial.items))
			assertTrue("Obsolete action rows must be retired", vm.authorizeActionItems(items).isEmpty())
			val fresh = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
						group.source == LocalMangaSource && group.list.map { it.id }.toSet() == setOf(allowed.manga.id)
					} && vm.renderEpochFor(snapshot.items) == snapshot.epoch
				}
			}.items.filterIsInstance<SearchResultsListModel>().single { it.source == LocalMangaSource }.list
			assertEquals(setOf(allowed.manga.id), vm.authorizeActionItems(fresh).map { it.id }.toSet())

			// A new authorized result under the explicit exception must still lose a deleted row.
			PrivateFavouritesIsolation.setDisabled(db, true)
			val exception = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
						group.source == LocalMangaSource && group.list.map { it.id }.containsAll(both)
					} && vm.renderEpochFor(snapshot.items) == snapshot.epoch
				}
			}.items.filterIsInstance<SearchResultsListModel>().single { it.source == LocalMangaSource }.list
			db.getLocalMangaIndexDao().delete(restricted.manga.id)
			assertEquals(setOf(allowed.manga.id), vm.authorizeActionItems(exception).map { it.id }.toSet())
		} finally {
			vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
		}
	}

	@Test fun activeSearchActivityConcealsRestrictedRowsBeforeDrawAfterIsolationReenabled(): Unit = runBlocking {
		val normal = remote(820_101L, "Activity normal")
		val private = remote(820_102L, "Activity private")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(private, FavouriteSpace.PRIVATE)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val restricted = download(private, FavouriteSpace.PRIVATE)
		val restrictedIds = setOf(private.id, restricted.manga.id)
		searchPrefs.globalFlatView = true
		PrivateFavouritesIsolation.setDisabled(db, true)
		val transitionBaseline = AtomicReference<PrivateFavouritesIsolation.SearchRevision?>(null)
		val intent = Intent(context, SearchActivity::class.java)
			.putExtra(AppRouter.KEY_QUERY, query)
			.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
			.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
		val ready = CountDownLatch(1)
		val clean = CountDownLatch(1)
		val failure = AtomicReference<String?>(null)

		fun containsProtectedTitle(view: View): Boolean {
			if (!view.isShown) return false
			if (view is TextView && view.text.contains("$query Activity private", ignoreCase = true)) return true
			return view is ViewGroup && (0 until view.childCount).any { containsProtectedTitle(view.getChildAt(it)) }
		}

		ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
			var listener: ViewTreeObserver.OnPreDrawListener? = null
			var scrollRequested = false
			var lastFrame = ""
			var loggedFrames = 0
			fun describeRows(items: List<org.koitharu.kotatsu.list.ui.model.ListModel>): String =
				items.joinToString(",") { item ->
					when (item) {
						is MangaListModel -> "${item.source.name}:${item.id}"
						is SearchResultsListModel -> "${item.source.name}:[${item.list.joinToString(",") { it.id.toString() }}]"
						else -> item.javaClass.simpleName
					}
				}
			fun capture(activity: SearchActivity): String {
				val vm = ViewModelProvider(activity)[SearchViewModel::class.java]
				val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
				val adapter = recycler.adapter as SearchAdapter
				val snapshot = vm.renderSnapshots.value
				val position = adapter.items.indexOfFirst { it is MangaListModel && it.id == restricted.manga.id }
				val holderShown = position >= 0 && recycler.findViewHolderForAdapterPosition(position)?.itemView?.isShown == true
				return "queryMatches=${vm.query == query} localOnly=${vm.isLocalOnly} flat=${vm.flatView.value} " +
					"loading=${vm.isLoading.value} snapshotEpoch=${snapshot.epoch} snapshotCurrent=${vm.isRenderEpochCurrent(snapshot.epoch)} " +
					"snapshotRows=${describeRows(snapshot.items)} adapterEpoch=${vm.renderEpochFor(adapter.items)} " +
					"adapterRows=${describeRows(adapter.items)} shown=${recycler.isShown} visibility=${recycler.visibility} " +
					"pending=${recycler.hasPendingAdapterUpdates()} laidOut=${recycler.isLaidOut} focus=${recycler.hasWindowFocus()} " +
					"children=${recycler.childCount} restrictedPosition=$position holderShown=$holderShown scrollRequested=$scrollRequested " +
					"revision=${PrivateFavouritesIsolation.searchRevision.value}"
			}
			try {
				scenario.onActivity { activity ->
					val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
					val adapter = recycler.adapter as SearchAdapter
					// Registered after SearchActivity's own render guard. Inspect every prospective
					// visible frame, not just the eventual ViewModel snapshot.
					listener = ViewTreeObserver.OnPreDrawListener {
						// Bounded synthetic-fixture telemetry. Do not grant visibility or force a draw.
						if (loggedFrames < 20) {
							val state = capture(activity)
							if (state != lastFrame) {
								lastFrame = state
								loggedFrames++
								Log.i("PrivateLocalSearch", "Activity frame: $state")
							}
						}
						val models = adapter.items.filterIsInstance<MangaListModel>()
						val shown = recycler.isShown
						val normalPresent = models.any { it.id == allowed.manga.id }
						val before = transitionBaseline.get()
						if (before == null || PrivateFavouritesIsolation.searchRevision.value == before) {
							val position = adapter.items.indexOfFirst { it is MangaListModel && it.id == restricted.manga.id }
							if (shown && normalPresent && position >= 0 && !recycler.hasPendingAdapterUpdates()) {
								if (recycler.findViewHolderForAdapterPosition(position)?.itemView?.isShown == true) {
									ready.countDown()
								} else if (!scrollRequested) {
									scrollRequested = true
									recycler.post { recycler.scrollToPosition(position) }
								}
							}
						} else {
							val protectedVisible = shown && (models.any { it.id in restrictedIds } || containsProtectedTitle(recycler))
							if (protectedVisible) failure.compareAndSet(null, "Protected row or title survived the render boundary")
							if (shown && normalPresent && !protectedVisible && !recycler.hasPendingAdapterUpdates()) clean.countDown()
						}
						true
					}.also { recycler.viewTreeObserver.addOnPreDrawListener(it) }
					recycler.postInvalidateOnAnimation()
				}
				val positiveControl = ready.await(20, TimeUnit.SECONDS)
				if (!positiveControl) {
					// Capture the live Activity before ActivityScenario.close() destroys the failing UI.
					scenario.onActivity { activity ->
						Log.i("PrivateLocalSearch", "Activity positive-control timeout: ${capture(activity)}")
					}
					val ownerIds = local.getNormalSearchList(0, SortOrder.RELEVANCE, MangaListFilter(query = query)).map { it.id }
					Log.i("PrivateLocalSearch", "Activity owner control: isolationDisabled=${db.getPrivateFavouritesDao().isIsolationDisabled()} " +
						"expectedNormal=${allowed.manga.id} expectedPrivate=${restricted.manga.id} actual=$ownerIds")
				}
				assertTrue("The exception must first show an actual bound Private copy and retain the Normal control", positiveControl)
				// Arm after the positive control: startup/index repair can advance revisions too.
				transitionBaseline.set(PrivateFavouritesIsolation.searchRevision.value)
				PrivateFavouritesIsolation.setDisabled(db, false)
				assertFalse(db.getPrivateFavouritesDao().isIsolationDisabled())
				scenario.onActivity { it.findViewById<RecyclerView>(R.id.recyclerView).postInvalidateOnAnimation() }
				val recovered = clean.await(20, TimeUnit.SECONDS)
				if (!recovered) scenario.onActivity { activity ->
					Log.i("PrivateLocalSearch", "Activity recovery timeout: ${capture(activity)}")
				}
				assertTrue("The authorized Normal frame must recover after re-enabling isolation", recovered)
				assertNull(failure.get())
			} finally {
				scenario.onActivity { activity ->
					val observer = activity.findViewById<RecyclerView>(R.id.recyclerView).viewTreeObserver
					listener?.let { if (observer.isAlive) observer.removeOnPreDrawListener(it) }
				}
			}
		}
	}

	@Test fun membershipAndIndexOwnersRetirePublishedLocalRows(): Unit = runBlocking {
		val shared = remote(820_091L, "Membership change")
		val control = remote(820_092L, "Index control")
		favourite(shared, FavouriteSpace.NORMAL)
		favourite(shared, FavouriteSpace.PRIVATE)
		favourite(control, FavouriteSpace.NORMAL)
		val normal = download(shared, FavouriteSpace.NORMAL)
		val allowed = download(control, FavouriteSpace.NORMAL)
		val vm = newSearchViewModel()
		try {
			suspend fun current(expected: Set<Long>) = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					val localIds = snapshot.items.filterIsInstance<SearchResultsListModel>()
						.filter { it.source == LocalMangaSource }.flatMap { it.list }.map { it.id }.toSet()
					localIds == expected && vm.renderEpochFor(snapshot.items) == snapshot.epoch
				}
			}
			val both = current(setOf(normal.manga.id, allowed.manga.id))
			val oldRows = both.items.filterIsInstance<SearchResultsListModel>()
				.single { it.source == LocalMangaSource }.list
			assertEquals(2, vm.authorizeActionItems(oldRows).size)
			val undo = favourites.removeFromFavourites(listOf(shared.id), FavouriteSpace.NORMAL)
			assertTrue(db.getPrivateFavouritesDao().isPrivateOnly(shared.id))
			assertFalse(vm.isRenderEpochCurrent(both.epoch))
			assertTrue(vm.authorizeActionItems(oldRows).isEmpty())
			current(setOf(allowed.manga.id))
			undo.reverse()
			val restored = current(setOf(normal.manga.id, allowed.manga.id))
			val restoredRows = restored.items.filterIsInstance<SearchResultsListModel>()
				.single { it.source == LocalMangaSource }.list
			index.delete(normal.manga.id)
			assertFalse(vm.isRenderEpochCurrent(restored.epoch))
			assertTrue(vm.authorizeActionItems(restoredRows).isEmpty())
			current(setOf(allowed.manga.id))
		} finally {
			withContext(Dispatchers.Main) { vm.setSearchActive(false) }
			vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
		}
	}

	@Test fun replacingSearchViewModelRetiresPreviousRenderAndActionsWithoutRetiringSuccessor(): Unit = runBlocking {
		val normal = remote(820_071L, "Lifecycle normal")
		favourite(normal, FavouriteSpace.NORMAL)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val first = newSearchViewModel()
		var second: SearchViewModel? = null
		try {
			suspend fun current(vm: SearchViewModel) = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					snapshot.items.filterIsInstance<SearchResultsListModel>().any { group ->
						group.source == LocalMangaSource && group.list.any { it.id == allowed.manga.id }
					} && vm.renderEpochFor(snapshot.items) == snapshot.epoch
				}
			}
			val original = current(first)
			val oldItem = original.items.filterIsInstance<SearchResultsListModel>()
				.single { it.source == LocalMangaSource }.list.single { it.id == allowed.manga.id }
			val successor = newSearchViewModel()
			second = successor
			val replacement = current(successor)
			assertFalse(first.isRenderEpochCurrent(original.epoch))
			assertTrue(first.authorizeActionItems(listOf(oldItem)).isEmpty())
			withContext(Dispatchers.Main) { first.retry() }
			assertTrue("An obsolete retry cannot replace the successor", successor.isRenderEpochCurrent(replacement.epoch))
			assertFalse(first.isRenderEpochCurrent(original.epoch))
			withContext(Dispatchers.Main) { first.setSearchActive(false) }
			assertTrue("Retiring the old ViewModel cannot retire the successor", successor.isRenderEpochCurrent(replacement.epoch))
			withContext(Dispatchers.Main) { successor.setSearchActive(false) }
			assertFalse(successor.isRenderEpochCurrent(replacement.epoch))
			withContext(Dispatchers.Main) { successor.setSearchActive(true) }
			val resumed = current(successor)
			assertTrue(resumed.epoch != replacement.epoch)
			assertTrue(successor.isRenderEpochCurrent(resumed.epoch))
		} finally {
			withContext(Dispatchers.Main) {
				first.setSearchActive(false)
				second?.setSearchActive(false)
			}
			first.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
			second?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
		}
	}

	@Test fun historyProgressOnlyPreservesSearchRevision(): Unit = runBlocking {
		val item = remote(820_084L, "History progress control")
		val chapter = item.chapters.orEmpty().single().id
		history.addOrUpdate(item, chapter, 0, 0, 0.25f, true, FavouriteSpace.NORMAL)
		val before = PrivateFavouritesIsolation.searchRevision.value
		history.addOrUpdate(item, chapter, 1, 0, 0.5f, true, FavouriteSpace.NORMAL)
		assertEquals(before, PrivateFavouritesIsolation.searchRevision.value)
		assertEquals(0.5f, db.getHistoryDao().find(item.id)?.percent ?: -1f, 0.001f)
		history.addOrUpdate(item, chapter, 1, 0, 0.5f, true, FavouriteSpace.PRIVATE)
		val changed = PrivateFavouritesIsolation.searchRevision.value
		assertTrue(changed.generation > before.generation)
		assertEquals(0, changed.mutations)
		assertEquals(FavouriteSpace.PRIVATE.dbValue, db.getHistoryDao().find(item.id)?.space)
		history.addOrUpdate(item, chapter, 2, 0, 0.75f, true, FavouriteSpace.PRIVATE)
		assertEquals(changed, PrivateFavouritesIsolation.searchRevision.value)
	}

	@Test fun nativeRestoreRetiresCapturedHistoryPublication(): Unit = runBlocking {
		val restricted = remote(860_001L, "Restore restricted")
		val control = remote(860_002L, "Restore control")
		val repository = nativeBackup.get()
		val security = privateBackupSecurity.get()
		val previousBackup = security.includePrivateInBackup
		val previousProgress = settings.progressIndicatorMode
		try {
			settings.progressIndicatorMode = ProgressIndicatorMode.PERCENT_READ
			favourite(restricted, FavouriteSpace.PRIVATE)
			security.includePrivateInBackup = true
			val bytes = java.io.ByteArrayOutputStream()
			java.util.zip.ZipOutputStream(bytes).use { repository.createBackup(it, progress = null) }
			val privateDao = db.getPrivateFavouritesDao()
			privateDao.delete(restricted.id)
			assertFalse(privateDao.isPrivateOnly(restricted.id))
			for (item in listOf(restricted, control)) {
				data.storeManga(item, replaceExisting = true)
				db.getHistoryDao().upsert(HistoryEntity(
					mangaId = item.id, createdAt = 1L, updatedAt = 1L,
					chapterId = item.chapters.orEmpty().single().id, page = 1, scroll = 0f,
					percent = 0.5f, deletedAt = 0L, chaptersCount = 1,
					space = FavouriteSpace.NORMAL.dbValue,
				))
			}
			assertEquals(setOf(restricted.id, control.id), history.search(query, SearchKind.SIMPLE, Int.MAX_VALUE).map { it.id }.toSet())
			assertOwningMutationRetiresPublication("Native restore", restricted.id, control.id,
				{ it.titleResId == R.string.history }) {
				val restored = java.util.zip.ZipInputStream(bytes.toByteArray().inputStream()).use {
					repository.restoreBackup(it, emptySet(), null, restorePrivateFavourites = true)
				}
				assertTrue("Native restore failed: ${restored.failures}", restored.isAllSuccess)
				assertTrue("Restore must commit Private-only membership", privateDao.isPrivateOnly(restricted.id))
				assertEquals(setOf(control.id), history.search(query, SearchKind.SIMPLE, Int.MAX_VALUE).map { it.id }.toSet())
			}
			val unchanged = PrivateFavouritesIsolation.searchRevision.value
			val repeated = java.util.zip.ZipInputStream(bytes.toByteArray().inputStream()).use {
				repository.restoreBackup(it, emptySet(), null, restorePrivateFavourites = true)
			}
			assertTrue("Repeated native restore failed: ${repeated.failures}", repeated.isAllSuccess)
			assertTrue(privateDao.isPrivateOnly(restricted.id))
			assertEquals("Unchanged Private membership must preserve Search revision", unchanged, PrivateFavouritesIsolation.searchRevision.value)
		} finally {
			security.includePrivateInBackup = previousBackup
			settings.progressIndicatorMode = previousProgress
		}
	}

	@Test fun driveSyncRetiresCapturedLocalPublication(): Unit = runBlocking {
		val shared = remote(820_121L, "Drive membership")
		val control = remote(820_122L, "Drive control")
		favourite(shared, FavouriteSpace.NORMAL)
		favourite(shared, FavouriteSpace.PRIVATE)
		favourite(control, FavouriteSpace.NORMAL)
		val restricted = download(shared, FavouriteSpace.NORMAL)
		val allowed = download(control, FavouriteSpace.NORMAL)
		val membership = db.getFavouritesDao().findAllForSync().single { it.mangaId == shared.id }
		val sync = driveSync.get()
		val syncSettings = driveSyncSettings.get()
		val previousDeletionSetting = syncSettings.isDeletionSyncDisabled
		try {
			syncSettings.isDeletionSyncDisabled = false
			val snapshot = SyncSnapshot(
				categorySets = sync.localCategorySets(),
				categories = sync.localCategories(),
				favourites = listOf(SyncFavourite(
					membership.copy(deletedAt = membership.createdAt + 1),
					MangaBackup(id = shared.id, title = shared.title, url = shared.url,
						publicUrl = shared.publicUrl, coverUrl = shared.coverUrl.orEmpty(), source = shared.source.name),
				)),
			)
			assertFalse(db.getPrivateFavouritesDao().isPrivateOnly(shared.id))
			assertEquals(setOf(restricted.manga.id, allowed.manga.id), local.revalidateNormalSearchTargets(listOf(restricted, allowed)).map { it.manga.id }.toSet())
			assertOwningMutationRetiresPublication("Drive sync", restricted.manga.id, allowed.manga.id,
				{ it.source == LocalMangaSource }) {
				sync.applyToDatabase(snapshot, false, setOf(SyncContent.FAVOURITES))
				assertTrue("Sync must commit Private-only membership", db.getPrivateFavouritesDao().isPrivateOnly(shared.id))
				assertTrue("Visibility change must not delete the archive", restricted.file.exists())
				assertEquals(setOf(allowed.manga.id), local.revalidateNormalSearchTargets(listOf(restricted, allowed)).map { it.manga.id }.toSet())
			}
			val unchanged = PrivateFavouritesIsolation.searchRevision.value
			sync.applyToDatabase(snapshot, false, setOf(SyncContent.FAVOURITES))
			assertTrue(db.getPrivateFavouritesDao().isPrivateOnly(shared.id))
			assertTrue(restricted.file.exists())
			assertEquals("Unchanged Normal membership must preserve Search revision", unchanged, PrivateFavouritesIsolation.searchRevision.value)
		} finally {
			syncSettings.isDeletionSyncDisabled = previousDeletionSetting
		}
	}

	// Compose with the existing real-Activity pre-draw and metadata tests. Exercise the actual
	// owning write and the same SearchViewModel guards without another graphics-heavy fixture.
	private suspend fun assertOwningMutationRetiresPublication(
		label: String,
		restrictedId: Long,
		controlId: Long,
		matchesGroup: (SearchResultsListModel) -> Boolean,
		mutate: suspend () -> Unit,
	) {
		val vm = newSearchViewModel()
		try {
			fun rows(snapshot: SearchViewModel.RenderSnapshot) = snapshot.items
				.filterIsInstance<SearchResultsListModel>().filter(matchesGroup).flatMap { it.list }
			suspend fun current(expected: Set<Long>) = withTimeout(20_000) {
				vm.renderSnapshots.first { rows(it).map { row -> row.id }.toSet() == expected && vm.renderEpochFor(it.items) == it.epoch }
			}
			val both = setOf(restrictedId, controlId)
			val captured = current(both)
			val retained = rows(captured)
			val authorized = vm.authorizeActionItems(retained)
			assertEquals(both, authorized.map { it.id }.toSet())
			var initialDispatch = false
			withContext(Dispatchers.Main) { vm.dispatchCurrentItems(authorized) { initialDispatch = true } }
			assertTrue("Initial captured rows must be dispatchable", initialDispatch)
			val before = PrivateFavouritesIsolation.searchRevision.value
			assertTrue(vm.isRenderEpochCurrent(captured.epoch))
			assertTrue(PrivateFavouritesIsolation.publishIfCurrent(before) {})
			mutate()
			val after = PrivateFavouritesIsolation.searchRevision.value
			val oldRender = vm.isRenderEpochCurrent(captured.epoch)
			val relabeled = vm.renderEpochFor(captured.items) != null
			val oldPublication = PrivateFavouritesIsolation.publishIfCurrent(before) {}
			var dispatched = false
			// Use the previously authorized rows to exercise the pre-authorized-action race.
			withContext(Dispatchers.Main) { vm.dispatchCurrentItems(authorized) { dispatched = true } }
			val staleActions = vm.authorizeActionItems(retained)
			val diagnostic = "$label: before=$before after=$after oldRender=$oldRender relabeled=$relabeled oldPublication=$oldPublication dispatched=$dispatched staleActions=${staleActions.size}"
			Log.i("PrivateLocalSearch", diagnostic)
			assertTrue(diagnostic, after.generation > before.generation && after.mutations == 0 &&
				!oldRender && !relabeled && !oldPublication && !dispatched && staleActions.isEmpty())
			val fresh = rows(current(setOf(controlId)))
			assertEquals(setOf(controlId), vm.authorizeActionItems(fresh).map { it.id }.toSet())
		} finally {
			withContext(Dispatchers.Main) { vm.setSearchActive(false) }
			vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
		}
	}

	@Test fun historyOnlySpaceChangeRetiresVisibleNormalSearch(): Unit = runBlocking {
		val restricted = remote(820_081L, "History-only transition")
		val control = remote(820_082L, "History normal control")
		val allowed = remote(820_083L, "Normal favourite with private reading")
		val previousProgress = settings.progressIndicatorMode
		val dao = db.getHistoryDao()
		try {
			settings.progressIndicatorMode = ProgressIndicatorMode.PERCENT_READ
			searchPrefs.globalFlatView = true
			favourite(allowed, FavouriteSpace.NORMAL)
			for (item in listOf(restricted, control, allowed)) {
				data.storeManga(item, replaceExisting = true)
				dao.upsert(HistoryEntity(
					mangaId = item.id, createdAt = 1L, updatedAt = 1L,
					chapterId = item.chapters.orEmpty().single().id, page = 1, scroll = 0f,
					percent = 0.5f, deletedAt = 0L, chaptersCount = 1,
					space = FavouriteSpace.NORMAL.dbValue,
				))
			}
			assertEquals(setOf(restricted.id, control.id, allowed.id),
				history.search(query, SearchKind.SIMPLE, Int.MAX_VALUE).mapTo(HashSet()) { it.id })
			val intent = Intent(context, SearchActivity::class.java)
				.putExtra(AppRouter.KEY_QUERY, query)
				.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
				.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
			ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
				lateinit var vm: SearchViewModel
				scenario.onActivity { vm = ViewModelProvider(it)[SearchViewModel::class.java] }
				// Require an actual bound Normal result and settled positive controls.
				val oldRow = withTimeout(20_000) {
					var bound: MangaGridModel? = null
					while (bound == null) {
						scenario.onActivity { activity ->
							val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
							val adapter = recycler.adapter as SearchAdapter
							if (vm.isLoading.value || vm.renderEpochFor(adapter.items) == null ||
								!recycler.isShown || recycler.hasPendingAdapterUpdates()) return@onActivity
							val rows = adapter.items.filterIsInstance<MangaGridModel>()
							if (!listOf(restricted.id, control.id, allowed.id).all { id ->
								rows.any { it.id == id && it.progress != null }
							}) return@onActivity
							val position = adapter.items.indexOfFirst { it is MangaGridModel && it.id == restricted.id }
							val row = adapter.items[position] as MangaGridModel
							val holder = recycler.findViewHolderForAdapterPosition(position)
								as? AdapterDelegateViewBindingViewHolder<*, *>
							if (holder == null) {
								recycler.scrollToPosition(position)
							} else if (holder.item === row && holder.itemView.isShown) {
								bound = row
							}
						}
						if (bound == null) delay(20)
					}
					checkNotNull(bound)
				}
				assertSame(oldRow, vm.authorizeActionItems(listOf(oldRow)).single())
				val committed = java.util.concurrent.atomic.AtomicBoolean(false)
				val observed = CountDownLatch(1)
				val exposure = AtomicReference<String?>(null)
				var listener: ViewTreeObserver.OnPreDrawListener? = null
				try {
					scenario.onActivity { activity ->
						val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
						val adapter = recycler.adapter as SearchAdapter
						listener = ViewTreeObserver.OnPreDrawListener {
							if (committed.get() && recycler.isShown) {
								val rows = adapter.items.filterIsInstance<MangaGridModel>()
								val privateHistory = rows.any { it.id == restricted.id }
								val staleReading = rows.any { it.id == allowed.id &&
									(it.progress != null || it.unreadCount != null || it.counter != 0) }
								if (privateHistory || staleReading) {
									val message = "History-only transition: historyRow=$privateHistory privateDerivedMetadata=$staleReading"
									exposure.compareAndSet(null, message)
									Log.i("PrivateLocalSearch", message)
									observed.countDown()
								} else if (!recycler.hasPendingAdapterUpdates() &&
									rows.any { it.id == control.id && it.progress != null } &&
									rows.any { it.id == allowed.id } &&
									vm.renderEpochFor(adapter.items) != null) {
									observed.countDown()
								}
							}
							true
						}.also { recycler.viewTreeObserver.addOnPreDrawListener(it) }
					}
					// Same owning DAO write as context-aware reading; no other dependency mutation.
					// Observe after both writes commit, without pause/resume or explicit search refresh.
					dao.updateSpace(restricted.id, FavouriteSpace.PRIVATE.dbValue)
					dao.updateSpace(allowed.id, FavouriteSpace.PRIVATE.dbValue)
					committed.set(true)
					assertEquals(FavouriteSpace.PRIVATE.dbValue, dao.find(restricted.id)?.space)
					assertEquals(FavouriteSpace.PRIVATE.dbValue, dao.find(allowed.id)?.space)
					assertEquals(setOf(control.id),
						history.search(query, SearchKind.SIMPLE, Int.MAX_VALUE).mapTo(HashSet()) { it.id })
					val fresh = mapper.toNormalSearchGridModels(listOf(allowed)).filterIsInstance<MangaGridModel>().single()
					assertNull("Fresh authorized public projection must suppress Private reading progress", fresh.progress)
					assertTrue("Old History action must be rejected by current ownership", vm.authorizeActionItems(listOf(oldRow)).isEmpty())
					scenario.onActivity { it.findViewById<RecyclerView>(R.id.recyclerView).postInvalidateOnAnimation() }
					assertTrue("Post-commit frame must retain authorized controls or expose the regression", observed.await(20, TimeUnit.SECONDS))
					assertNull("No Private History row or derived reading metadata may remain visible after commit", exposure.get())
				} finally {
					scenario.onActivity { activity ->
						val observer = activity.findViewById<RecyclerView>(R.id.recyclerView).viewTreeObserver
						listener?.let { if (observer.isAlive) observer.removeOnPreDrawListener(it) }
					}
				}
			}
		} finally {
			settings.progressIndicatorMode = previousProgress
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
			assertNotNull("Fixture must have reading progress", exception.progress)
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
			val sharedHit = safe.getValue(shared.id)
			assertFalse("Shared membership alone is not proof of a Normal download", sharedHit.isSaved)
			assertNotNull("Existing shared override authority is retained", sharedHit.override)
			assertNull("Existing Normal History predicate excludes shared Private membership", sharedHit.progress)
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

	// The APKs are instrumentation assets, never linked into the host or test classpath.
	private fun executableFixture(name: String): File = File(root, name).also { target ->
		InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input ->
			target.outputStream().use { input.copyTo(it) }
		}
		check(target.length() > 0)
	}

	private fun dexJar(apk: File, name: String): File = File(root, name).also { target ->
		val manifest = Manifest().apply {
			mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
			mainAttributes.putValue("Tsuki-Api-Version", "1.0.5")
		}
		ZipFile(apk).use { archive ->
			val entries = archive.entries().toList().filter { it.name.matches(Regex("classes(\\d*)\\.dex")) }
			check(entries.isNotEmpty()) { "Executable fixture APK must contain DEX code" }
			JarOutputStream(target.outputStream(), manifest).use { out ->
				for (entry in entries) {
					out.putNextEntry(JarEntry(entry.name))
					archive.getInputStream(entry).use { it.copyTo(out) }
					out.closeEntry()
				}
			}
		}
	}

	@Test fun executableTsukiReplacementAndChecksumRejectionRetireSearchCache(): Unit = runBlocking {
		val manager = tsukiManager.get()
		val runtime = tsukiRuntime.get()
		val provider = TsukiPluginProvider.CUSTOM
		val pluginId = query + "tsuki"
		val coldId = query + "cold"
		val identity = TsukiSourceIdentity(provider, pluginId, "P2_SEARCH")
		val sibling = TsukiSourceIdentity(provider, pluginId, "P2_SIBLING")
		val coldIdentity = TsukiSourceIdentity(provider, coldId, "P2_SEARCH")
		check(manager.findPlugin(provider, pluginId) == null)
		check(manager.findPlugin(provider, coldId) == null)
		val firstJar = dexJar(executableFixture("p2-provider-v1.apk"), "first.jar")
		val secondJar = dexJar(executableFixture("p2-provider-v2.apk"), "second.jar")
		fun install(id: String, jar: File, version: String) = manager.installLocalJar(
			jar, TsukiPluginManager.InstallRequest(id, "P2 executable fixture", provider, "local://p2-fixture", version),
		)
		suspend fun search(source: org.koitharu.kotatsu.parsers.model.MangaSource): String? =
			helper.create(source)(query, SearchKind.SIMPLE)?.manga?.single()?.title
		try {
			val installed = install(pluginId, firstJar, "1")
			assertEquals(setOf("P2_SEARCH", "P2_SIBLING"), installed.sources.map { it.name }.toSet())
			assertTrue(installed.enabledSourceNames.isEmpty())
			assertNull(manager.captureSearchSource(identity.storedName, false))
			manager.setSourceEnabled(identity, true)
			manager.setSourceEnabled(sibling, true)
			val first = requireNotNull(manager.captureSearchSource(identity.storedName, false))
			val other = requireNotNull(manager.captureSearchSource(sibling.storedName, false))
			assertEquals("$query v1 1", search(first.source))
			assertEquals("$query v1 1", search(first.source))
			assertEquals("$query v1 1", search(other.source))
			val parser = requireNotNull(runtime.peekHandle(first.source)).parser
			assertTrue(parser.javaClass.classLoader !== context.classLoader)
			assertTrue(runCatching { context.classLoader.loadClass("tsuki.MangaParserFactoryKt") }.exceptionOrNull() is ClassNotFoundException)

			manager.setSourceEnabled(identity, false)
			assertNull(search(first.source))
			assertFalse(manager.publishIfSearchSourceCurrent(first) { fail("Disabled Tsuki ticket published") })
			assertSame(other, manager.captureSearchSource(sibling.storedName, false))
			assertEquals("$query v1 1", search(other.source))
			manager.setSourceEnabled(identity, true)
			val restored = requireNotNull(manager.captureSearchSource(identity.storedName, false))
			assertEquals("$query v1 2", search(first.source))

			val updated = install(pluginId, secondJar, "2")
			assertEquals(installed.enabledSourceNames + setOf("P2_SEARCH", "P2_SIBLING"), updated.enabledSourceNames)
			assertNotEquals(installed.sha256, updated.sha256)
			val replacement = requireNotNull(manager.captureSearchSource(identity.storedName, false))
			assertEquals(first.source.name, replacement.source.name)
			assertFalse(manager.publishIfSearchSourceCurrent(restored) { fail("Replaced Tsuki ticket published") })
			assertEquals("$query v2 1", search(first.source))
			assertEquals("$query v2 1", search(first.source))
			assertNotSame(parser, requireNotNull(runtime.peekHandle(replacement.source)).parser)
			manager.setEnabled(provider, pluginId, false)
			assertNull(search(first.source))
			assertFalse(manager.isSearchSourceCurrent(replacement))
			manager.setEnabled(provider, pluginId, true)
			assertEquals("$query v2 2", search(first.source))

			// Verify the existing checksum boundary on a cold plugin, not a claim that
			// every already-loaded parser rehashes its archive on each search.
			val cold = install(coldId, firstJar, "1")
			manager.setSourceEnabled(coldIdentity, true)
			val coldTicket = requireNotNull(manager.captureSearchSource(coldIdentity.storedName, false))
			val installedJar = requireNotNull(manager.pluginJar(cold))
			val staged = File(installedJar.parentFile, "p2-fixture-tamper.jar")
			secondJar.copyTo(staged)
			assertTrue(staged.setReadOnly())
			assertTrue(staged.renameTo(installedJar))
			val failure = runCatching { search(coldTicket.source) }.exceptionOrNull()
			assertTrue("Actual runtime must reject the changed checksum: $failure",
				failure?.message.orEmpty().contains("checksum changed"))
			assertEquals(TsukiPluginState.BROKEN, manager.findPlugin(provider, coldId)?.state)
			assertFalse(manager.publishIfSearchSourceCurrent(coldTicket) { fail("Rejected Tsuki ticket published") })
			assertNull(search(coldTicket.source))

			manager.remove(provider, pluginId)
			assertNull(search(first.source))
			assertNull(manager.captureSearchSource(identity.storedName, false))
		} finally {
			manager.remove(provider, pluginId)
			manager.remove(provider, coldId)
		}
	}

	@Test fun warmTsukiSearchCacheCannotSurviveRuntimeChecksumRevocation(): Unit = runBlocking {
		val manager = tsukiManager.get()
		val runtime = tsukiRuntime.get()
		val provider = TsukiPluginProvider.CUSTOM
		val pluginId = query + "warmtrust"
		val evictionIds = (0 until 4).map { query + "warmevict" + it }
		val fixtureIds = listOf(pluginId) + evictionIds
		check(fixtureIds.all { manager.findPlugin(provider, it) == null })
		val identity = TsukiSourceIdentity(provider, pluginId, "P2_SEARCH")
		val firstJar = dexJar(executableFixture("p2-provider-v1.apk"), "warm-trust-v1.jar")
		val secondJar = dexJar(executableFixture("p2-provider-v2.apk"), "warm-trust-v2.jar")
		fun install(id: String) = manager.installLocalJar(
			firstJar, TsukiPluginManager.InstallRequest(id, "P2 warm trust fixture", provider, "local://p2-fixture", "1"),
		)
		suspend fun search(source: org.koitharu.kotatsu.parsers.model.MangaSource): String? =
			helper.create(source)(query, SearchKind.SIMPLE)?.manga?.single()?.title
		try {
			val installed = install(pluginId)
			manager.setSourceEnabled(identity, true)
			val ticket = requireNotNull(manager.captureSearchSource(identity.storedName, false))
			assertEquals("$query v1 1", search(ticket.source))
			assertEquals("$query v1 1", search(ticket.source))
			assertNotNull(runtime.peekHandle(ticket.source))

			// Evict the loader through the real four-entry runtime LRU, without
			// retiring the search ticket or clearing its independent semantic cache.
			for (id in evictionIds) assertTrue(runtime.rawSources(install(id)).isNotEmpty())
			assertNull("Fixture loader must have been evicted", runtime.peekHandle(ticket.source))
			assertTrue(manager.isSearchSourceCurrent(ticket))
			assertEquals("Warm semantic result must still be present", "$query v1 1", search(ticket.source))
			assertNull("A cache hit must not reload the evicted parser", runtime.peekHandle(ticket.source))

			val installedJar = requireNotNull(manager.pluginJar(installed))
			val staged = File(installedJar.parentFile, "p2-fixture-tamper.jar")
			secondJar.copyTo(staged)
			assertTrue(staged.setReadOnly())
			assertTrue(staged.renameTo(installedJar))
			val failure = runCatching { runtime.rawSources(installed) }.exceptionOrNull()
			assertTrue("Runtime must actually reject the altered checksum: $failure",
				failure?.message.orEmpty().contains("checksum changed"))
			assertEquals(TsukiPluginState.BROKEN, manager.findPlugin(provider, pluginId)?.state)
			assertNull(manager.captureSearchSource(identity.storedName, false))
			assertFalse(manager.publishIfSearchSourceCurrent(ticket) { fail("Revoked Tsuki ticket published") })
			assertNull("A previously warm result must not survive trust revocation", search(ticket.source))
		} finally {
			for (id in fixtureIds.reversed()) {
				if (manager.findPlugin(provider, id) != null) manager.remove(provider, id)
			}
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

	@Test fun partialRemoteResumeRestoresBoundRowsBeforePredecessorDrain(): Unit = runBlocking {
		val manager = lnManager.get()
		val fastId = query + "fast"
		val slowId = query + "slow"
		val previousMode = searchPrefs.globalMode
		val previousPinnedOnly = settings.isSearchPinnedOnly
		val previousHasResults = searchPrefs.globalHasResultsOnly
		val previousHideLibrary = searchPrefs.globalHideLibrary
		var barrierJob: Job? = null
		var restorePrevious: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		var restoreFixture: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		val entered = CompletableDeferred<Unit>()
		val release = CompletableDeferred<Unit>()
		val owner = SearchExecutionOwner.globalSearch
		fun plugin(id: String, slow: Boolean) = """
			let calls = 0;
			const gates = [];
			exports.default = {
				id: "$id", name: "$id", site: "https://example.invalid", lang: "en", version: "1",
				searchNovels: async function(q, page) {
					if (q === "p2-probe") return calls;
					if (q === "p2-release") {
						while (gates.length) gates.pop()();
						return calls;
					}
					calls++;
					${if (slow) "await new Promise(resolve => gates.push(resolve));" else ""}
					return [{name: q + " $id", path: "/result", cover: ""}];
				}
			};
		""".trimIndent()
		suspend fun calls(id: String): Int =
			(jsHost.call(id, "searchNovels", listOf("p2-probe", 1)) as Number).toInt()
		suspend fun waitForCalls(id: String, expected: Int) = withTimeout(20_000) {
			while (calls(id) < expected) delay(20)
		}
		try {
			manager.install(fastId, plugin(fastId, false))
			manager.install(slowId, plugin(slowId, true))
			val fast = requireNotNull(manager.getById(fastId))
			val slow = requireNotNull(manager.getById(slowId))
			sources.ensureExternalSourcesReady()
			restorePrevious = sources.setIsPinned(sources.getPinnedSources(), false)
			restoreFixture = sources.setIsPinned(listOf(fast, slow), true)
			settings.isSearchLocalOnly = false
			settings.isSearchPinnedOnly = true
			searchPrefs.globalMode = SearchSourceMode.PINNED_ONLY
			searchPrefs.globalHasResultsOnly = true
			searchPrefs.globalHideLibrary = false
			val intent = Intent(context, SearchActivity::class.java)
				.putExtra(AppRouter.KEY_QUERY, query)
				.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
				.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, true)
			val initialStart = System.nanoTime()
			ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
				lateinit var vm: SearchViewModel
				scenario.onActivity { vm = ViewModelProvider(it)[SearchViewModel::class.java] }
				data class BoundRow(val epoch: Long, val model: MangaListModel)
				// Use actual current holders, not only the submitted adapter list. A structurally
				// equal new epoch can otherwise leave a holder bound to an obsolete action target.
				suspend fun awaitBoundRow(after: Long? = null): BoundRow = withTimeout(20_000) {
					var found: BoundRow? = null
					while (found == null) {
						scenario.onActivity { activity ->
							val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
							val adapter = recycler.adapter as SearchAdapter
							val epoch = vm.renderEpochFor(adapter.items) ?: return@onActivity
							if (epoch == after || !recycler.isShown || recycler.hasPendingAdapterUpdates()) return@onActivity
							val position = adapter.items.indexOfFirst {
								it is SearchResultsListModel && it.source.name == fast.name && !it.isLoading && it.list.isNotEmpty()
							}
							if (position < 0) return@onActivity
							val group = adapter.items[position] as SearchResultsListModel
							val holder = recycler.findViewHolderForAdapterPosition(position)
							if (holder == null) {
								recycler.scrollToPosition(position)
								return@onActivity
							}
							val groupHolder = holder as? AdapterDelegateViewBindingViewHolder<*, *> ?: return@onActivity
							if (groupHolder.item !== group || !holder.itemView.isShown) return@onActivity
							val nested = holder.itemView.findViewById<RecyclerView>(R.id.recyclerView)
							val card = nested.findViewHolderForAdapterPosition(0) as? AdapterDelegateViewBindingViewHolder<*, *> ?: return@onActivity
							val row = group.list.single()
							if (card.item === row && card.itemView.isShown && !nested.hasPendingAdapterUpdates()) {
								found = BoundRow(epoch, row)
							}
						}
						if (found == null) delay(20)
					}
					checkNotNull(found)
				}
				try {
					val initial = awaitBoundRow()
					val initialNanos = System.nanoTime() - initialStart
					waitForCalls(slowId, 1)
					assertEquals(1, calls(fastId))
					assertEquals(1, calls(slowId))
					// Exercise the real SearchActivity pause/resume callbacks without depending on
					// a remote Details page or network. The slow source is still unfinished.
					scenario.moveToState(Lifecycle.State.STARTED)
					assertFalse(vm.isRenderEpochCurrent(initial.epoch))
					// Release the retired JS Promise. The independently controlled owner barrier
					// models a child that has not drained, without overlapping two JS calls.
					jsHost.call(slowId, "searchNovels", listOf("p2-release", 1))
					val token = owner.begin {}
					val blocked = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
						owner.run(token) {
							withContext(NonCancellable) {
								entered.complete(Unit)
								release.await()
							}
						}
					}
					barrierJob = blocked
					owner.attach(token, blocked)
					blocked.start()
					withTimeout(20_000) { entered.await() }
					val resumeStart = System.nanoTime()
					scenario.moveToState(Lifecycle.State.RESUMED)
					val restored = awaitBoundRow(initial.epoch)
					val resumeNanos = System.nanoTime() - resumeStart
					assertFalse("Predecessor must still hold the execution barrier", blocked.isCompleted)
					assertEquals(initial.model.id, restored.model.id)
					assertNotSame("Resume must reproject metadata, not relabel the old row", initial.model, restored.model)
					assertTrue(vm.authorizeActionItems(listOf(initial.model)).isEmpty())
					assertSame(restored.model, vm.authorizeActionItems(listOf(restored.model)).single())
					var dispatched = false
					withContext(Dispatchers.Main) {
						vm.dispatchCurrentItems(listOf(restored.model)) { dispatched = true }
					}
					assertTrue("Current bound row must remain actionable", dispatched)
					assertEquals(1, calls(fastId))
					assertEquals("Unfinished parser must not start before drain", 1, calls(slowId))
					assertEquals(GlobalSearchProgress(1, 2), vm.searchProgress.value)
					Log.i("PrivateLocalSearch", "partial remote first/resume bound nanos: initial=$initialNanos resume=$resumeNanos; retained=1 pending=1")
					release.complete(Unit)
					withTimeout(20_000) { blocked.join() }
					waitForCalls(slowId, 2)
					jsHost.call(slowId, "searchNovels", listOf("p2-release", 1))
					withTimeout(20_000) {
						vm.renderSnapshots.first { snapshot ->
							vm.renderEpochFor(snapshot.items) == snapshot.epoch &&
								snapshot.items.filterIsInstance<SearchResultsListModel>()
									.filter { !it.isLoading && it.list.isNotEmpty() }.map { it.source.name }.containsAll(listOf(fast.name, slow.name))
						}
					}
					assertEquals("Completed source must not be searched again", 1, calls(fastId))
					assertEquals("Only interrupted source resumes", 2, calls(slowId))
				} finally {
					release.complete(Unit)
					barrierJob?.cancelAndJoin()
				}
			}
		} finally {
			release.complete(Unit)
			barrierJob?.cancelAndJoin()
			if (manager.isInstalled(slowId)) jsHost.call(slowId, "searchNovels", listOf("p2-release", 1))
			settings.isSearchLocalOnly = true
			settings.isSearchPinnedOnly = previousPinnedOnly
			searchPrefs.globalMode = previousMode
			searchPrefs.globalHasResultsOnly = previousHasResults
			searchPrefs.globalHideLibrary = previousHideLibrary
			restoreFixture?.reverse()
			restorePrevious?.reverse()
			if (manager.isInstalled(slowId)) manager.uninstall(slowId)
			if (manager.isInstalled(fastId)) manager.uninstall(fastId)
		}
	}

	@Test fun completedEmptyRemoteOutcomeSurvivesPauseWithoutAnotherProviderRequest(): Unit = runBlocking {
		val manager = lnManager.get()
		val pluginId = query + "empty"
		val siblingId = query + "sibling"
		val failedId = query + "failed"
		val previousMode = searchPrefs.globalMode
		val previousPinnedOnly = settings.isSearchPinnedOnly
		val previousHasResults = searchPrefs.globalHasResultsOnly
		val previousHideLibrary = searchPrefs.globalHideLibrary
		val previousLanguages = searchPrefs.preferredLanguages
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
						active.renderEpochFor(snapshot.items) == snapshot.epoch &&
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
			val siblingInstalled = completed(first.epoch)
			assertTrue(siblingInstalled.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(siblingInstalled)
			manager.uninstall(siblingId)
			assertTrue(manager.isSearchSourceCurrent(ticket))
			val siblingRemoved = completed(siblingInstalled.epoch)
			assertTrue(siblingRemoved.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(siblingRemoved)
			withContext(Dispatchers.Main) {
				active.setSearchActive(false)
				active.setSearchActive(true)
			}
			val resumed = completed(siblingRemoved.epoch)
			assertTrue(resumed.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(resumed)
			withContext(Dispatchers.Main) { active.setHideLibrary(!previousHideLibrary) }
			val filtered = completed(resumed.epoch)
			assertTrue(filtered.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(filtered)
			withContext(Dispatchers.Main) {
				active.setPreferredLanguages(if (previousLanguages == setOf("ja")) setOf("en") else setOf("ja"))
			}
			val reranked = completed(filtered.epoch)
			assertTrue(reranked.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == source.name }.list.isEmpty())
			assertRetainedFailure(reranked)
			withContext(Dispatchers.Main) { active.setLocalOnly(true) }
			val localSnapshot = withTimeout(20_000) {
				active.renderSnapshots.first { snapshot ->
					snapshot.epoch != reranked.epoch && active.renderEpochFor(snapshot.items) == snapshot.epoch &&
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
			searchPrefs.preferredLanguages = previousLanguages
			restoreFixture?.reverse()
			restorePrevious?.reverse()
			if (manager.isInstalled(siblingId)) manager.uninstall(siblingId)
			if (manager.isInstalled(failedId)) manager.uninstall(failedId)
			manager.uninstall(pluginId)
		}
	}

	@Test fun normalLocalProjectionPreservesQuerySortAndWarmIndexAcrossResume(): Unit = runBlocking {
		val fixtures = listOf(
			remote(820_121L, "Zulu"), remote(820_122L, "Alpha"), remote(820_123L, "Middle"),
		)
		val copies = fixtures.map { fixture ->
			favourite(fixture, FavouriteSpace.NORMAL)
			download(fixture, FavouriteSpace.NORMAL)
		}
		val expected = copies.mapTo(HashSet()) { it.manga.id }
		val filter = MangaListFilter(query = query)
		val snapshot = index.getAll()
		assertTrue(snapshot.map { it.manga.id }.containsAll(expected))
		for (order in listOf(SortOrder.ALPHABETICAL, SortOrder.RELEVANCE, SortOrder.NEWEST)) {
			val raw = local.getList(0, order, filter).map { it.id }
			assertEquals("Fixture query must have only the authorized controls", expected, raw.toSet())
			for (offset in listOf(-1, 0, 1, copies.size)) {
				assertEquals("Normal projection preserves ordering and offset $order/$offset",
					local.getList(offset, order, filter).map { it.id },
					local.getNormalSearchList(offset, order, filter).map { it.id })
			}
		}
		assertTrue(local.getNormalSearchList(0, SortOrder.RELEVANCE, MangaListFilter(query = query + " nonexistent")).isEmpty())
		// Alternate comparable warm owning-layer calls. Report timings, not an invented latency threshold.
		// This is a same-device raw owner vs authorized owner comparison, not a historical APK benchmark.
		val rawNanos = ArrayList<Long>()
		val authorizedNanos = ArrayList<Long>()
		repeat(5) {
			var start = System.nanoTime()
			assertEquals(expected, local.getList(0, SortOrder.RELEVANCE, filter).map { it.id }.toSet())
			rawNanos += System.nanoTime() - start
			start = System.nanoTime()
			assertEquals(expected, local.getNormalSearchList(0, SortOrder.RELEVANCE, filter).map { it.id }.toSet())
			authorizedNanos += System.nanoTime() - start
			assertSame("Warm owner query must retain the owning index snapshot", snapshot, index.getAll())
		}
		Log.i("PrivateLocalSearch", "warm Local owner nanos: raw=${rawNanos.joinToString()} authorized=${authorizedNanos.joinToString()}")
		val active = newSearchViewModel()
		try {
			suspend fun completed(after: Long? = null) = withTimeout(20_000) {
				active.renderSnapshots.first { state ->
					(after == null || state.epoch != after) &&
						active.renderEpochFor(state.items) == state.epoch &&
						state.items.filterIsInstance<SearchResultsListModel>().any {
							it.source == LocalMangaSource && it.list.map { item -> item.id }.toSet() == expected
						}
				}
			}
			val first = completed()
			assertSame(snapshot, index.getAll())
			val start = System.nanoTime()
			withContext(Dispatchers.Main) {
				active.setSearchActive(false)
				active.setSearchActive(true)
			}
			completed(first.epoch)
			Log.i("PrivateLocalSearch", "warm single-scope Local resume nanos: ${System.nanoTime() - start}")
			// A full index rebuild retires cachedList. A resumed unchanged query must not
			// rebuild or replace the already populated owning snapshot.
			assertSame("Warm resume must not replace the Local index snapshot", snapshot, index.getAll())
		} finally {
			withContext(Dispatchers.Main) { active.setSearchActive(false) }
			active.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
		}
	}

	@Test fun sharedConsumersPreserveTitleRefreshAndSimpleCandidateSemantics(): Unit = runBlocking {
		val manager = lnManager.get()
		val pluginId = query + "shared"
		val title = "$query exact"
		try {
			manager.install(pluginId, """
				let searches = 0, details = 0;
				exports.default = {
					id: "$pluginId", name: "$pluginId", site: "https://example.invalid", lang: "en", version: "1",
					searchNovels: async function(query, page) {
						if (query.endsWith("probe")) return [{name: searches + ":" + details, path: "/probe", cover: ""}];
						searches++;
						return [{name: "$title", path: "/exact", cover: ""}, {name: "An unrelated story", path: "/other", cover: ""}];
					},
					parseNovel: async function(path) {
						details++;
						if (path !== "/exact") throw Error("Unexpected detail candidate " + path);
						return {name: "$title", path: path, cover: "", chapters: [{name: "Chapter 1", path: "/chapter"}]};
					}
				};
			""".trimIndent())
			val source = requireNotNull(manager.getById(pluginId))
			val events = alternatives.searchInstalledSourcesDirect(listOf(title), listOf(source)).toList()
			assertNull(events.filterIsInstance<AlternativeSearchEvent.SourceFinished>().single().error)
			val candidate = events.filterIsInstance<AlternativeSearchEvent.Result>().single().manga
			assertEquals("/exact", candidate.url)
			val simple = migrationBridge.search(source, title).getOrThrow()
			assertEquals(setOf("/exact", "/other"), simple.map { it.url }.toSet())
			assertTrue(simple.all { it.source.name == source.name })
			val other = simple.single { it.url == "/other" }
			assertNull(alternatives.refreshExactCandidate(title, source, other.id).getOrThrow())
			val refreshed = requireNotNull(alternatives.refreshExactCandidate(title, source, candidate.id).getOrThrow())
			assertEquals(candidate.id, refreshed.id)
			assertEquals("/chapter", refreshed.chapters.orEmpty().single().url)
			assertEquals("TITLE and SIMPLE must remain distinct while each compatible cache hit is reused",
				"2:1", helper.create(source)(query + "probe", SearchKind.SIMPLE)?.manga?.single()?.title)
		} finally {
			manager.uninstall(pluginId)
		}
	}

	@Test fun localMoreDestinationDoesNotExposeProtectedRegisteredCopy(): Unit = runBlocking {
		val normal = remote(820_111L, "More normal")
		val private = remote(820_112L, "More private")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(private, FavouriteSpace.PRIVATE)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val restricted = download(private, FavouriteSpace.PRIVATE)
		val normalUri = Uri.fromFile(requireNotNull(allowed.file.parentFile).canonicalFile)
		val privateUri = Uri.fromFile(requireNotNull(restricted.file.parentFile).canonicalFile)
		val previousType = smartLocal.selectedContentType
		val previousReading = smartLocal.readingFilter
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		var destination: SearchActivity? = null
		var observer: ViewTreeObserver.OnPreDrawListener? = null
		val staleFrame = AtomicReference<String?>(null)
		try {
			// Preserve the original failure's positive controls: both copies are registered
			// in the standalone Smart Local owner. The fix must not remove either registration.
			smartLocal.addRoot(normalUri)
			smartLocal.addRoot(privateUri)
			smartLocal.setContentType(LocalContentType.MANGA)
			smartLocal.setDisplayOptions(smartLocal.showExtensions, LocalReadingFilter.ALL, smartLocal.sort)
			fun bookId(file: File): Long = smartLocal.state.value.books.single {
				val path = Uri.parse(it.node.uri).path
				path != null && File(path).canonicalFile == file.canonicalFile
			}.id
			val standaloneIds = setOf(bookId(allowed.file), bookId(restricted.file))
			assertEquals(2, standaloneIds.size)
			assertTrue(db.getPrivateFavouritesDao().isPrivateOnly(private.id))
			val protectedIds = setOf(restricted.manga.id, private.id)
			searchPrefs.globalFlatView = false
			val origin = Intent(context, SearchActivity::class.java)
				.putExtra(AppRouter.KEY_QUERY, query)
				.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
				.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
			ActivityScenario.launch<SearchActivity>(origin).use { scenario ->
				val monitor = instrumentation.addMonitor(SearchActivity::class.java.name, null, false)
				try {
					var clicked = false
					var sourceGroup: SearchResultsListModel? = null
					withTimeout(20_000) {
						while (!clicked) {
							scenario.onActivity { activity ->
								val vm = ViewModelProvider(activity)[SearchViewModel::class.java]
								val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
								val adapter = recycler.adapter as SearchAdapter
								val position = adapter.items.indexOfFirst { it is SearchResultsListModel && it.source == LocalMangaSource }
								if (position >= 0 && recycler.isShown && !recycler.hasPendingAdapterUpdates() && vm.renderEpochFor(adapter.items) != null) {
									val group = adapter.items[position] as SearchResultsListModel
									if (group.list.any { it.id == allowed.manga.id }) {
										assertFalse(group.list.any { it.id in protectedIds })
										val button = recycler.findViewHolderForAdapterPosition(position)?.itemView?.findViewById<View>(R.id.button_more)
										if (button?.isShown == true) {
											sourceGroup = group
											clicked = button.performClick()
										} else recycler.scrollToPosition(position)
									}
								}
							}
							if (!clicked) delay(50)
						}
					}
					val group = requireNotNull(sourceGroup)
					val target = requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 20_000) as? SearchActivity) {
						"Local More must launch the scoped Search host, not Smart Local"
					}
					destination = target
					assertTrue(target.intent.getBooleanExtra(AppRouter.KEY_NORMAL_LOCAL_SEARCH, false))
					assertEquals(query, target.intent.getStringExtra(AppRouter.KEY_QUERY))
					assertEquals(false, target.intent.getBooleanExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, true))
					@Suppress("DEPRECATION")
					val filter = target.intent.getParcelableExtra<ParcelableMangaListFilter>(AppRouter.KEY_FILTER)?.filter
					assertEquals(group.listFilter, filter)
					@Suppress("DEPRECATION")
					val order = target.intent.getSerializableExtra(AppRouter.KEY_SORT_ORDER)
					assertEquals(group.sortOrder, order)
					lateinit var vm: SearchViewModel
					suspend fun awaitRendered(expected: Set<Long>): List<MangaListModel> = withTimeout(20_000) {
						var result: List<MangaListModel>? = null
						while (result == null) {
							withContext(Dispatchers.Main) {
								if (target.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
									vm = ViewModelProvider(target)[SearchViewModel::class.java]
									val recycler = target.findViewById<RecyclerView>(R.id.recyclerView)
									val adapter = recycler.adapter as SearchAdapter
									val rows = adapter.items.filterIsInstance<MangaListModel>()
									val bound = rows.all { row ->
										val position = adapter.items.indexOfFirst { it === row }
										recycler.findViewHolderForAdapterPosition(position)?.itemView?.isShown == true
									}
									if (recycler.isShown && !recycler.hasPendingAdapterUpdates() && vm.renderEpochFor(adapter.items) != null &&
										rows.mapTo(HashSet()) { it.id } == expected && bound) result = rows
								}
							}
							if (result == null) delay(50)
						}
						requireNotNull(result)
					}
					val normalRows = awaitRendered(setOf(allowed.manga.id))
					assertTrue(vm.isLocalMore && vm.isLocalOnly)
					assertEquals(listOf(allowed.manga.id), normalRows.map { it.id })
					PrivateFavouritesIsolation.setDisabled(db, true)
					val exceptionRows = awaitRendered(setOf(allowed.manga.id, restricted.manga.id))
					val retained = exceptionRows.single { it.id == restricted.manga.id }
					assertEquals(listOf(retained), vm.authorizeActionItems(listOf(retained)))
					val before = PrivateFavouritesIsolation.searchRevision.value
					withContext(Dispatchers.Main) {
						val recycler = target.findViewById<RecyclerView>(R.id.recyclerView)
						observer = ViewTreeObserver.OnPreDrawListener {
							val rows = (recycler.adapter as SearchAdapter).items.filterIsInstance<MangaListModel>()
							if (PrivateFavouritesIsolation.searchRevision.value != before && recycler.isShown && rows.any { it.id in protectedIds }) {
								val snapshot = vm.renderSnapshots.value
								if (staleFrame.compareAndSet(null, "Protected destination row survived re-enabling isolation")) {
									Log.i("PrivateLocalSearch", "Local More stale frame: before=$before revision=${PrivateFavouritesIsolation.searchRevision.value} snapshotEpoch=${snapshot.epoch} current=${vm.isRenderEpochCurrent(snapshot.epoch)} adapterEpoch=${vm.renderEpochFor((recycler.adapter as SearchAdapter).items)} pending=${recycler.hasPendingAdapterUpdates()} rows=${rows.map { it.id }}")
								}
							}
							true
						}.also { recycler.viewTreeObserver.addOnPreDrawListener(it) }
					}
					PrivateFavouritesIsolation.setDisabled(db, false)
					awaitRendered(setOf(allowed.manga.id))
					assertTrue(vm.authorizeActionItems(listOf(retained)).isEmpty())
					assertNull(staleFrame.get())
					assertTrue(smartLocal.state.value.books.map { it.id }.containsAll(standaloneIds))
				} finally {
					instrumentation.removeMonitor(monitor)
					withContext(Dispatchers.Main) {
						destination?.let { activity ->
							val tree = activity.findViewById<RecyclerView>(R.id.recyclerView).viewTreeObserver
							observer?.let { if (tree.isAlive) tree.removeOnPreDrawListener(it) }
							activity.finish()
						}
					}
				}
			}
		} finally {
			PrivateFavouritesIsolation.setDisabled(db, false)
			smartLocal.removeRoot(privateUri.toString())
			smartLocal.removeRoot(normalUri.toString())
			smartLocal.setContentType(previousType)
			smartLocal.setDisplayOptions(smartLocal.showExtensions, previousReading, smartLocal.sort)
		}
	}

	@Test fun localMorePaginationRebuildsCurrentAuthorizedSortedPrefix(): Unit = runBlocking {
		val normal = remote(820_131L, "Page 000")
		val private = remote(820_132L, "Page protected")
		favourite(normal, FavouriteSpace.NORMAL)
		favourite(private, FavouriteSpace.PRIVATE)
		val allowed = download(normal, FavouriteSpace.NORMAL)
		val restricted = download(private, FavouriteSpace.PRIVATE)
		val expected = ArrayList<Long>()
		expected += allowed.manga.id
		// Real copies in the ordinary Normal root, outside the shared download layout.
		// Each parsed path has a distinct Local identity. Do not fake an index-only path.
		for (i in 1..100) {
			val file = File(normalRoot, "page-$i")
			assertTrue(allowed.file.copyRecursively(file))
			val parsed = LocalMangaParser(file).getManga(withDetails = false)
			val title = "$query Page " + i.toString().padStart(3, '0') + if (i == 50) " omitfixture" else ""
			val copy = parsed.copy(manga = parsed.manga.copy(title = title))
			ids += copy.manga.id
			index.put(copy)
			expected += copy.manga.id
		}
		assertEquals(101, expected.toSet().size)
		val filter = MangaListFilter(query = query)
		val first = local.getNormalSearchPrefix(SortOrder.ALPHABETICAL, filter, false, 1)
		assertEquals(expected.take(100), first.first.map { it.manga.id })
		assertTrue(first.second)
		val excluded = helper.create(LocalMangaSource).normalLocalPrefix(
			"$query -omitfixture", SearchKind.SIMPLE, filter, SortOrder.ALPHABETICAL, false, 1,
		)
		assertEquals(expected.filterIndexed { i, _ -> i != 50 }, excluded.first.map { it.manga.id })
		assertFalse("Query exclusions must apply before the page boundary", excluded.second)
		val vm = withContext(Dispatchers.Main) {
			SearchViewModel(
				SavedStateHandle(mapOf(
					AppRouter.KEY_QUERY to query,
					AppRouter.KEY_KIND to SearchKind.SIMPLE,
					AppRouter.KEY_CATALOG_NOVEL_SCOPE to false,
					AppRouter.KEY_NORMAL_LOCAL_SEARCH to true,
					AppRouter.KEY_FILTER to ParcelableMangaListFilter(filter),
					AppRouter.KEY_SORT_ORDER to SortOrder.ALPHABETICAL,
				)),
				mapper, helper, sources, history, favourites, settings, searchPrefs, searchCache,
			)
		}
		try {
			suspend fun completed(expectedIds: List<Long>, more: Boolean) = withTimeout(20_000) {
				vm.renderSnapshots.first { snapshot ->
					vm.renderEpochFor(snapshot.items) == snapshot.epoch &&
					snapshot.items.none { it is LoadingFooter } &&
					snapshot.items.filterIsInstance<MangaListModel>().map { it.id } == expectedIds &&
					snapshot.items.any { it is ButtonFooter } == more
				}
			}
			val initial = completed(expected.take(100), true)
			assertFalse(initial.items.filterIsInstance<MangaListModel>().any { it.id == restricted.manga.id })
			withContext(Dispatchers.Main) { vm.loadMoreLocal() }
			val expanded = completed(expected, false)
			assertNotEquals(initial.epoch, expanded.epoch)
			val retained = expanded.items.filterIsInstance<MangaListModel>().first()
			withContext(Dispatchers.Main) { vm.setSearchActive(false) }
			index.delete(allowed.manga.id)
			withContext(Dispatchers.Main) { vm.setSearchActive(true) }
			val resumed = completed(expected.drop(1), false)
			assertNotEquals(expanded.epoch, resumed.epoch)
			assertTrue(vm.authorizeActionItems(listOf(retained)).isEmpty())
			assertFalse(resumed.items.filterIsInstance<MangaListModel>().any { it.id == restricted.manga.id })
		} finally {
			withContext(Dispatchers.Main) { vm.setSearchActive(false) }
			vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
		}
	}

	@Test fun ordinaryDetailsRoundTripShowsSafeTransitionPresentation(): Unit = runBlocking {
		val manga = remote(820_141L, "Details transition control")
		favourite(manga, FavouriteSpace.NORMAL)
		val allowed = download(manga, FavouriteSpace.NORMAL)
		val intent = Intent(context, SearchActivity::class.java)
			.putExtra(AppRouter.KEY_QUERY, query)
			.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
			.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val monitor = instrumentation.addMonitor(
			org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity::class.java.name, null, false,
		)
		var details: org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity? = null
		try {
			ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
				lateinit var search: SearchActivity
				lateinit var vm: SearchViewModel
				lateinit var recycler: RecyclerView
				lateinit var adapter: SearchAdapter
				lateinit var loading: View
				lateinit var indicator: View
				scenario.onActivity {
					search = it
					vm = ViewModelProvider(it)[SearchViewModel::class.java]
					recycler = it.findViewById(R.id.recyclerView)
					adapter = recycler.adapter as SearchAdapter
					loading = it.findViewById(R.id.search_transition_loading)
					indicator = (loading as ViewGroup).getChildAt(0)
					assertTrue(indicator is com.google.android.material.loadingindicator.LoadingIndicator)
				}
				data class BoundRow(val epoch: Long, val model: MangaListModel, val view: View)
				fun currentBoundRow(after: Long? = null, scrollIfMissing: Boolean = false): BoundRow? {
					if (!search.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
						!recycler.isShown || recycler.hasPendingAdapterUpdates()) return null
					val epoch = vm.renderEpochFor(adapter.items) ?: return null
					if (epoch == after) return null
					val position = adapter.items.indexOfFirst {
						it is SearchResultsListModel && it.source == LocalMangaSource &&
							it.list.any { row -> row.id == allowed.manga.id }
					}
					val group = adapter.items.getOrNull(position) as? SearchResultsListModel ?: return null
					val holder = recycler.findViewHolderForAdapterPosition(position)
					if (holder == null) {
						if (scrollIfMissing) recycler.scrollToPosition(position)
						return null
					}
					val groupHolder = holder as? AdapterDelegateViewBindingViewHolder<*, *> ?: return null
					if (groupHolder.item !== group || !holder.itemView.isShown) return null
					val nested = holder.itemView.findViewById<RecyclerView>(R.id.recyclerView)
					if (nested.hasPendingAdapterUpdates()) return null
					val cardPosition = group.list.indexOfFirst { it.id == allowed.manga.id }
					val card = nested.findViewHolderForAdapterPosition(cardPosition) as? AdapterDelegateViewBindingViewHolder<*, *> ?: return null
					val model = group.list[cardPosition]
					return if (card.item === model && card.itemView.isShown) BoundRow(epoch, model, card.itemView) else null
				}
				suspend fun awaitBoundRow(after: Long? = null): BoundRow = withTimeout(20_000) {
					var row: BoundRow? = null
					while (row == null) {
						row = withContext(Dispatchers.Main) { currentBoundRow(after, scrollIfMissing = after == null) }
						if (row == null) delay(20)
					}
					checkNotNull(row)
				}
				val initial = awaitBoundRow()
				assertSame(initial.model, vm.authorizeActionItems(listOf(initial.model)).single())
				withContext(Dispatchers.Main) { assertFalse(loading.isShown) }
				val revision = PrivateFavouritesIsolation.searchRevision.value
				val policy = searchCache.capturePolicy()
				var phase = 0 // Main-thread only: 1 = outgoing Details, 2 = returning to Search.
				var outgoingFrames = 0
				var returnFrames = 0
				var outgoingConcealed = 0
				var returnConcealed = 0
				var outgoingCovered = 0
				var returnCovered = 0
				var uncoveredFrames = 0
				var unsafeFrames = 0
				var changedDependencyFrames = 0
				var firstFailure: String? = null
				val freshReturnDrawn = CompletableDeferred<Unit>()
				val indicatorBounds = android.graphics.Rect()
				val observer = ViewTreeObserver.OnDrawListener {
					if (phase != 0 && search.viewBinding.root.isShown && recycler.windowVisibility == View.VISIBLE &&
						(phase == 2 || !search.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))) {
						if (phase == 1) outgoingFrames++ else returnFrames++
						if (PrivateFavouritesIsolation.searchRevision.value != revision || !searchCache.isCurrent(policy)) {
							changedDependencyFrames++
						}
						val loadingVisible = loading.isShown && indicator.isShown && indicator.alpha > 0f &&
							indicator.isLaidOut && indicator.getGlobalVisibleRect(indicatorBounds) &&
							!indicatorBounds.isEmpty
						val metadataVisible = search.viewBinding.textViewSearchSummary.isShown ||
							search.viewBinding.textViewSearchProgress.isShown || search.viewBinding.progressSearch.isShown
						if (!recycler.isShown) {
							// Retain the original concealment metric. A loading indicator is a distinct
							// mitigated presentation, not evidence that the old result remained visible.
							if (phase == 1) outgoingConcealed++ else returnConcealed++
							if (loadingVisible) {
								if (phase == 1) outgoingCovered++ else returnCovered++
							} else uncoveredFrames++
							if (metadataVisible || recycler.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
								unsafeFrames++
							}
						} else {
							val oldRow = adapter.items.filterIsInstance<SearchResultsListModel>().any { group ->
								group.list.any { it === initial.model }
							}
							if (loading.isShown || (oldRow && !vm.isRenderEpochCurrent(initial.epoch))) unsafeFrames++
							if (phase == 2 && currentBoundRow(initial.epoch) != null) freshReturnDrawn.complete(Unit)
						}
						if (firstFailure == null && (unsafeFrames > 0 || uncoveredFrames > 0)) {
							firstFailure = "phase=$phase lifecycle=${search.lifecycle.currentState} recycler=${recycler.visibility} " +
								"loading=$loadingVisible metadata=$metadataVisible oldRenderCurrent=${vm.isRenderEpochCurrent(initial.epoch)}"
						}
					}
				}
				fun evidence() = "Details safe transition: outgoingFrames=$outgoingFrames outgoingConcealed=$outgoingConcealed " +
					"outgoingCovered=$outgoingCovered returnFrames=$returnFrames returnConcealed=$returnConcealed " +
					"returnCovered=$returnCovered uncoveredFrames=$uncoveredFrames unsafeFrames=$unsafeFrames " +
					"changedDependencyFrames=$changedDependencyFrames freshReturnDrawn=${freshReturnDrawn.isCompleted} firstFailure=$firstFailure"
				try {
					withContext(Dispatchers.Main) {
						search.viewBinding.root.viewTreeObserver.addOnDrawListener(observer)
						phase = 1
						val row = checkNotNull(currentBoundRow())
						assertEquals(initial.epoch, row.epoch)
						assertTrue("Bound control must be clickable", row.view.performClick())
					}
					val opened = instrumentation.waitForMonitorWithTimeout(monitor, 20_000) as?
						org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity ?: error("The bound Search card did not open Details")
					details = opened
					withTimeout(20_000) {
						while (!withContext(Dispatchers.Main) {
							opened.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && opened.hasWindowFocus()
						}) delay(20)
					}
					assertFalse("Old render authorization must retire during Details", vm.isRenderEpochCurrent(initial.epoch))
					assertTrue(vm.authorizeActionItems(listOf(initial.model)).isEmpty())
					withContext(Dispatchers.Main) {
						phase = 2
						opened.onBackPressedDispatcher.onBackPressed()
					}
					val restored = awaitBoundRow(initial.epoch)
					withTimeout(20_000) { freshReturnDrawn.await() }
					assertNotSame(initial.model, restored.model)
					assertEquals(allowed.manga.id, restored.model.id)
					assertTrue(vm.authorizeActionItems(listOf(initial.model)).isEmpty())
					assertSame(restored.model, vm.authorizeActionItems(listOf(restored.model)).single())
					withContext(Dispatchers.Main) {
						phase = 0
						val observed = evidence()
						assertTrue("No outgoing draw was observed: $observed", outgoingFrames > 0)
						assertTrue("No ordinary return draw was observed: $observed", returnFrames > 0)
						assertTrue("Quarantine was not exercised: $observed", outgoingConcealed + returnConcealed > 0)
						assertEquals(observed, outgoingConcealed, outgoingCovered)
						assertEquals(observed, returnConcealed, returnCovered)
						assertEquals("Fixture dependencies changed during observation: $observed", 0, changedDependencyFrames)
						assertEquals(observed, 0, uncoveredFrames + unsafeFrames)
						assertFalse(loading.isShown)
						assertSame(restored.model, checkNotNull(currentBoundRow(initial.epoch)).model)
					}
				} finally {
					withContext(NonCancellable + Dispatchers.Main) {
						Log.i("PrivateLocalSearch", evidence())
						phase = 0
						search.viewBinding.root.viewTreeObserver.takeIf { it.isAlive }?.removeOnDrawListener(observer)
						details?.takeUnless { it.isFinishing || it.isDestroyed }?.finish()
					}
				}
			}
		} finally {
			instrumentation.removeMonitor(monitor)
		}
	}

	@Test fun unifiedTabsExecuteOnlyVisitedScopeAndRetainTerminalNovelOutcomes(): Unit = runBlocking {
		val manager = lnManager.get()
		val hitId = query + "tabhit"
		val emptyId = query + "tabempty"
		val previousMode = searchPrefs.globalMode
		val previousPinned = settings.isSearchPinnedOnly
		val previousHasResults = searchPrefs.globalHasResultsOnly
		val previousHideLibrary = searchPrefs.globalHideLibrary
		val previousScope = settings.isGlobalSearchNovelScope
		var restorePrevious: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		var restoreFixture: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		fun plugin(id: String, empty: Boolean) = """
			let calls = 0;
			exports.default = {
				id: "$id", name: "$id", site: "https://example.invalid", lang: "en", version: "1",
				searchNovels: async function(q, page) {
					if (q === "ugs-probe") return calls;
					calls++;
					return ${if (empty) "[]" else "[{name: q + ' result', path: '/result', cover: ''}]"};
				}
			};
		""".trimIndent()
		suspend fun calls(id: String): Int =
			(jsHost.call(id, "searchNovels", listOf("ugs-probe", 1)) as Number).toInt()
		try {
			manager.install(hitId, plugin(hitId, false))
			manager.install(emptyId, plugin(emptyId, true))
			val hit = requireNotNull(manager.getById(hitId))
			val empty = requireNotNull(manager.getById(emptyId))
			val expected = setOf(hit.name, empty.name)
			sources.ensureExternalSourcesReady()
			restorePrevious = sources.setIsPinned(sources.getPinnedSources(), false)
			restoreFixture = sources.setIsPinned(listOf(hit, empty), true)
			settings.isSearchLocalOnly = false
			settings.isSearchPinnedOnly = true
			settings.isGlobalSearchNovelScope = true
			searchPrefs.globalMode = SearchSourceMode.PINNED_ONLY
			searchPrefs.globalHasResultsOnly = false
			searchPrefs.globalHideLibrary = false
			val intent = Intent(context, SearchActivity::class.java)
				.putExtra(AppRouter.KEY_QUERY, query)
				.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
				.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
			ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
				lateinit var vm: SearchViewModel
				scenario.onActivity { activity ->
					vm = ViewModelProvider(activity)[SearchViewModel::class.java]
					val tabs = activity.findViewById<com.google.android.material.tabs.TabLayout>(R.id.search_content_tabs)
					assertEquals(2, tabs.tabCount)
					assertEquals(0, tabs.selectedTabPosition)
				}
				suspend fun settled(novel: Boolean, after: Long? = null): SearchViewModel.RenderSnapshot =
					withTimeout(20_000) {
						vm.renderSnapshots.first { snapshot ->
							val groups = snapshot.items.filterIsInstance<SearchResultsListModel>()
							vm.isNovelScope == novel && (after == null || snapshot.epoch != after) &&
								vm.renderEpochFor(snapshot.items) == snapshot.epoch &&
								snapshot.items.none { it is org.koitharu.kotatsu.list.ui.model.LoadingState || it is LoadingFooter } &&
								groups.none { it.isLoading } &&
								(if (novel) groups.mapTo(HashSet()) { it.source.name }.containsAll(expected) else groups.none { it.source.name in expected })
						}
					}
				fun select(position: Int) {
					scenario.onActivity { activity ->
						requireNotNull(activity.findViewById<com.google.android.material.tabs.TabLayout>(R.id.search_content_tabs)
							.getTabAt(position)).select()
					}
				}
				val first = settled(false)
				assertTrue("Typed entry must not overwrite last manual choice", settings.isGlobalSearchNovelScope)
				assertEquals(0, calls(hitId))
				assertEquals(0, calls(emptyId))
				select(1)
				val novel = settled(true, first.epoch)
				val oldRow = novel.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == hit.name }.list.single()
				assertEquals(1, calls(hitId))
				assertEquals(1, calls(emptyId))
				assertTrue(novel.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == empty.name }.list.isEmpty())
				select(0)
				val manga = settled(false, novel.epoch)
				assertFalse(settings.isGlobalSearchNovelScope)
				assertFalse(vm.isRenderEpochCurrent(novel.epoch))
				assertTrue(vm.authorizeActionItems(listOf(oldRow)).isEmpty())
				select(1)
				val restored = settled(true, manga.epoch)
				val newRow = restored.items.filterIsInstance<SearchResultsListModel>().single { it.source.name == hit.name }.list.single()
				assertEquals(oldRow.id, newRow.id)
				assertNotSame(oldRow, newRow)
				assertTrue(vm.authorizeActionItems(listOf(oldRow)).isEmpty())
				assertSame(newRow, vm.authorizeActionItems(listOf(newRow)).single())
				assertEquals("Completed hit must not execute on revisit", 1, calls(hitId))
				assertEquals("Completed empty must not execute on revisit", 1, calls(emptyId))
				assertTrue(settings.isGlobalSearchNovelScope)
			}
		} finally {
			settings.isSearchLocalOnly = true
			settings.isSearchPinnedOnly = previousPinned
			settings.isGlobalSearchNovelScope = previousScope
			searchPrefs.globalMode = previousMode
			searchPrefs.globalHasResultsOnly = previousHasResults
			searchPrefs.globalHideLibrary = previousHideLibrary
			restoreFixture?.reverse()
			restorePrevious?.reverse()
			if (manager.isInstalled(hitId)) manager.uninstall(hitId)
			if (manager.isInstalled(emptyId)) manager.uninstall(emptyId)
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

	@Test fun globalSuggestionsRespectHistoryOwnershipAndNsfw(): Unit = runBlocking {
		val manga = remote(830_101L, "Manga control").copy(authors = setOf("$query Manga author"))
		val novel = remote(830_102L, "Novel control").copy(
			source = MissingMangaSource("LN_ugsfixture"), authors = setOf("$query Novel author"),
		)
		val restricted = remote(830_103L, "Restricted history").copy(
			authors = setOf("$query Restricted author"),
			tags = setOf(MangaTag(title = "$query Restricted tag", key = "$query-private", source = MissingMangaSource("P2_FIXTURE"))),
		)
		val adult = remote(830_104L, "Adult control").copy(
			contentRating = ContentRating.ADULT, authors = setOf("$query Adult author"),
		)
		for (item in listOf(manga, novel, restricted, adult)) {
			data.storeManga(item, replaceExisting = true)
			db.getHistoryDao().upsert(HistoryEntity(
				mangaId = item.id, createdAt = 1L, updatedAt = 1L,
				chapterId = item.chapters.orEmpty().single().id, page = 1, scroll = 0f,
				percent = 0.5f, deletedAt = 0L, chaptersCount = 1,
				space = if (item === restricted) FavouriteSpace.PRIVATE.dbValue else FavouriteSpace.NORMAL.dbValue,
			))
			db.getSuggestionDao().upsert(SuggestionEntity(item.id, 1f))
		}
		val unowned = remote(830_105L, "Unowned cache").copy(authors = setOf("$query Unowned author"))
		data.storeManga(unowned, replaceExisting = true)
		db.getSuggestionDao().upsert(SuggestionEntity(unowned.id, 2f))

		suspend fun titles(hide: Boolean) = suggestionRepository.getGlobalMangaSuggestion(query, 30, hide).map { it.id }.toSet()
		suspend fun top(hide: Boolean) = suggestionRepository.getGlobalMangaSuggestion("", 30, hide).map { it.id }.toSet()
		suspend fun hints(hide: Boolean) = suggestionRepository.getGlobalHintSuggestion(query, 30, hide).toSet()
		suspend fun authors(hide: Boolean) = suggestionRepository.getGlobalAuthorsSuggestion(query, 30, hide).toSet()
		suspend fun restrictedTag() = suggestionRepository.getGlobalTagsSuggestion(query, 30, false)
			.any { it.title.equals("$query Restricted tag", ignoreCase = true) }
		assertEquals(setOf(manga.id, novel.id, adult.id), titles(false))
		assertEquals(setOf(manga.id, novel.id, adult.id), top(false))
		assertEquals(setOf(manga.id, novel.id), titles(true))
		assertEquals(setOf(manga.id, novel.id), top(true))
		assertEquals(setOf(manga.title, novel.title), hints(true))
		assertFalse(restricted.title in hints(false))
		assertTrue(novel.authors.single() in authors(false))
		assertFalse(restricted.authors.single() in authors(false))
		assertFalse(adult.authors.single() in authors(true))
		assertFalse(restrictedTag())
		assertFalse(unowned.title in hints(false))
		assertFalse(unowned.authors.single() in authors(false))

		// Tombstones are not permission to expose cached private metadata.
		history.delete(listOf(restricted.id))
		assertFalse(restricted.id in top(false))
		assertFalse(restricted.title in hints(false))
		assertFalse(restricted.authors.single() in authors(false))
		assertFalse(restrictedTag())
		// Exercise direct DAO recovery here; repository undo also needs a lifecycle test.
		db.getHistoryDao().recover(restricted.id)
		assertFalse(restricted.id in top(false))
		assertFalse(restricted.title in hints(false))
		assertFalse(restricted.authors.single() in authors(false))

		PrivateFavouritesIsolation.setDisabled(db, true)
		assertTrue(restricted.id in titles(false))
		assertTrue(restricted.id in top(false))
		assertTrue(restricted.title in hints(false))
		assertTrue(restricted.authors.single() in authors(false))
		assertTrue(restrictedTag())
		assertFalse(unowned.id in top(false))
		assertFalse(unowned.title in hints(false))
		assertFalse(unowned.authors.single() in authors(false))
		PrivateFavouritesIsolation.setDisabled(db, false)
		assertFalse(restricted.id in titles(false))
		assertFalse(restricted.title in hints(false))

		// The test database is isolated by prepare()/cleanup(). GC must not turn retained
		// private metadata or a stale recommendation row into positive ownership.
		val beforeDelete = PrivateFavouritesIsolation.searchRevision.value
		history.delete(listOf(restricted.id))
		assertFalse(PrivateFavouritesIsolation.publishIfCurrent(beforeDelete) { error("Stale suggestion") })
		db.getHistoryDao().gc(Long.MAX_VALUE)
		assertNull(db.getHistoryDao().findIncludingDeleted(restricted.id))
		assertNotNull(db.getMangaDao().find(restricted.id))
		assertFalse(restricted.id in top(false))
		assertFalse(restricted.title in hints(false))
		assertFalse(restricted.authors.single() in authors(false))
		assertFalse(restrictedTag())
		favourite(restricted, FavouriteSpace.NORMAL)
		assertTrue("Independent Normal ownership keeps the title reachable", restricted.id in titles(false))
		assertTrue(restricted.id in top(false))
		assertTrue(restricted.title in hints(false))
		assertTrue(restricted.authors.single() in authors(false))
		val beforeNormalDelete = PrivateFavouritesIsolation.searchRevision.value
		history.delete(listOf(manga.id))
		assertFalse(PrivateFavouritesIsolation.publishIfCurrent(beforeNormalDelete) { error("Stale Normal grant") })
		assertFalse(manga.id in top(false))
		assertFalse(manga.title in hints(false))
		assertFalse(manga.authors.single() in authors(false))
	}

	@Test fun globalSuggestionExactMatchSurvivesCandidateLimit(): Unit = runBlocking {
		for (index in 1..49) {
			val item = remote(831_000L + index, "Extra $index")
			data.storeManga(item, replaceExisting = true)
			db.getHistoryDao().upsert(HistoryEntity(
				item.id, 1L, 1L, item.chapters.orEmpty().single().id, 1, 0f, 0.5f, 0L, 1,
			))
		}
		val exact = remote(831_050L, "Exact").copy(title = query)
		data.storeManga(exact, replaceExisting = true)
		db.getHistoryDao().upsert(HistoryEntity(
			exact.id, 1L, 1L, exact.chapters.orEmpty().single().id, 1, 0f, 0.5f, 0L, 1,
		))
		val rows = suggestionRepository.getGlobalMangaSuggestion(query, 48, false)
		assertEquals(exact.id, rows.first().id)
		assertTrue(rows.size <= 48)
	}

	@Test fun globalSuggestionsRejectPrivatePhysicalDownloads(): Unit = runBlocking {
		val normalRemote = remote(830_111L, "Normal physical suggestion")
		val restrictedRemote = remote(830_112L, "Private physical suggestion")
		// The download ownership index references the cached remote manga row.
		// Store parents without granting either copy an independent Favourite admission.
		for (item in listOf(normalRemote, restrictedRemote)) data.storeManga(item, replaceExisting = true)
		val normal = download(normalRemote, FavouriteSpace.NORMAL)
		val restricted = download(restrictedRemote, FavouriteSpace.PRIVATE)
		for (item in listOf(normal.manga, restricted.manga)) {
			db.getSuggestionDao().upsert(SuggestionEntity(item.id, 1f))
		}
		val ids = suggestionRepository.getGlobalMangaSuggestion("", 30, false).map { it.id }.toSet()
		assertTrue(normal.manga.id in ids)
		assertFalse(restricted.manga.id in ids)
	}

	@Test fun globalSuggestionsRejectMetadataWhenLocalIndexPathChanges(): Unit = runBlocking {
		val originalRemote = remote(830_113L, "Original physical suggestion")
		val replacementRemote = remote(830_114L, "Replacement physical suggestion")
		for (item in listOf(originalRemote, replacementRemote)) data.storeManga(item, replaceExisting = true)
		val original = download(originalRemote, FavouriteSpace.NORMAL)
		val replacement = download(replacementRemote, FavouriteSpace.NORMAL)
		val metadata = original.manga.copy(
			authors = setOf("$query Physical author"),
			tags = setOf(MangaTag(title = "$query Physical tag", key = "$query-physical", source = LocalMangaSource)),
		)
		favourite(metadata, FavouriteSpace.NORMAL)
		db.getSuggestionDao().upsert(SuggestionEntity(metadata.id, 1f))
		val dao = db.getLocalMangaIndexDao()
		val previousPath = requireNotNull(dao.findPath(metadata.id))
		assertEquals(original.file.canonicalPath, File(previousPath).canonicalPath)
		assertTrue(replacement.file.canRead())
		assertNotEquals(original.file.canonicalPath, replacement.file.canonicalPath)

		val expectedTag = metadata.tags.single()
		suspend fun assertAdmission(stage: String, expected: Boolean) {
			assertEquals("$stage: recommendation", expected, suggestionRepository.getGlobalMangaSuggestion("", 30, false).any { it.id == metadata.id })
			assertEquals("$stage: title", expected, suggestionRepository.getGlobalMangaSuggestion(query, 30, false).any { it.id == metadata.id })
			assertEquals("$stage: hint", expected, metadata.title in suggestionRepository.getGlobalHintSuggestion(query, 30, false))
			assertEquals("$stage: author", expected, metadata.authors.single() in suggestionRepository.getGlobalAuthorsSuggestion(query, 30, false))
			// Keep the raw tag owner present even when physical authorization rejects it.
			assertTrue("$stage: raw tag owner must remain a candidate",
				db.getMangaDao().findGlobalSuggestionTags("%$query%", false).any {
					it.ownerId == metadata.id && it.tag.key == expectedTag.key
				})
			// EntityMapping.toMangaTag normalizes display titles with toTitleCase.
			// A raw case-sensitive label is not the identity of a returned tag.
			val matchingTags = suggestionRepository.getGlobalTagsSuggestion(query, 30, false).filter {
				it.key == expectedTag.key || it.title.equals(expectedTag.title, ignoreCase = true)
			}
			assertEquals("$stage: tag admission", expected, matchingTags.isNotEmpty())
			if (expected) {
				val tag = matchingTags.single()
				assertEquals(expectedTag.key, tag.key)
				assertEquals(expectedTag.source, tag.source)
				assertEquals(expectedTag.title.toTitleCase(), tag.title)
			}
		}

		assertAdmission("original path", true)
		try {
			// Model an indexed replacement with the same logical ID but a different readable file.
			// The newly indexed path must not authorize metadata for the old physical copy.
			dao.upsert(LocalMangaIndexEntity(metadata.id, replacement.file.canonicalPath))
			assertAdmission("replacement path", false)
		} finally {
			dao.upsert(LocalMangaIndexEntity(metadata.id, previousPath))
		}
		assertAdmission("restored path", true)
	}

	@Test fun globalSearchResultReturnsOnlyExplicitSessionKeyword() {
		// Exercise the real Activity result payload. A cached hint/author/tag may
		// become restricted while results are open; never echo derived text.
		fun assertResult(session: String?, explicit: Boolean) {
			val intent = Intent(context, SearchActivity::class.java)
				.putExtra(AppRouter.KEY_QUERY, query)
				.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
				.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, false)
				.apply {
					if (session != null) {
						putExtra(AppRouter.KEY_GLOBAL_SEARCH_INPUT_SESSION, session)
						putExtra(AppRouter.KEY_GLOBAL_SEARCH_EXPLICIT_INPUT, explicit)
					}
				}
			ActivityScenario.launchActivityForResult<SearchActivity>(intent).use { scenario ->
				scenario.onActivity { it.finish() }
				val result = scenario.result
				if (session == null) {
					assertEquals(android.app.Activity.RESULT_CANCELED, result.resultCode)
					assertNull(result.resultData)
				} else {
					assertEquals(android.app.Activity.RESULT_OK, result.resultCode)
					assertEquals(session, result.resultData?.getStringExtra(AppRouter.KEY_GLOBAL_SEARCH_INPUT_SESSION))
					assertEquals(if (explicit) query else null, result.resultData?.getStringExtra(AppRouter.KEY_QUERY))
				}
			}
		}
		assertResult("explicit-$query", true)
		assertResult("derived-$query", false)
		assertResult(null, true)
	}

	@Test fun localOnlyEmptyStateReportsIntentionalLocalSearch(): Unit = runBlocking {
		assertTrue(settings.isSearchLocalOnly)
		val active = newSearchViewModel()
		try {
			val snapshot = withTimeout(20_000) {
				active.renderSnapshots.first { state ->
					active.renderEpochFor(state.items) == state.epoch && state.items.singleOrNull() is EmptyState
				}
			}
			assertEquals(R.string.global_search_empty_local_only, (snapshot.items.single() as EmptyState).textSecondary)
			assertFalse(snapshot.allRemoteFailed)
			assertEquals(GlobalSearchProgress(), active.searchProgress.value)
		} finally {
			withContext(Dispatchers.Main) { active.setSearchActive(false) }
			active.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
		}
	}

	// Reproduction probe: a late exact hit changes source rank above an already viewed
	// row. Measure the bound viewport, not just the list's logical order.
	@Test fun progressiveSourceRankingPreservesViewedLogicalRow(): Unit = runBlocking {
		val manager = lnManager.get()
		val fastIds = (1..4).map { query + "scrollfast" + it }
		val slowId = query + "scrollslow"
		val pluginIds = fastIds + slowId
		val previousMode = searchPrefs.globalMode
		val previousPinned = settings.isSearchPinnedOnly
		val previousHasResults = searchPrefs.globalHasResultsOnly
		val previousHideLibrary = searchPrefs.globalHideLibrary
		var restorePrevious: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		var restoreFixture: org.koitharu.kotatsu.core.ui.util.ReversibleHandle? = null
		fun plugin(id: String, slow: Boolean) = """
			let calls = 0;
			const gates = [];
			exports.default = {
				id: "$id", name: "$id", site: "https://example.invalid", lang: "en", version: "1",
				searchNovels: async function(q, page) {
					if (q === "ugs-scroll-probe") return calls;
					if (q === "ugs-scroll-release") {
						while (gates.length) gates.pop()();
						return calls;
					}
					calls++;
					${if (slow) "await new Promise(resolve => gates.push(resolve));" else ""}
					return [{name: ${if (slow) "q" else "q + ' other title'"}, path: "/result", cover: ""}];
				}
			};
		""".trimIndent()
		suspend fun calls(id: String): Int =
			(jsHost.call(id, "searchNovels", listOf("ugs-scroll-probe", 1)) as Number).toInt()
		try {
			for (id in pluginIds) manager.install(id, plugin(id, id == slowId))
			val fixture = pluginIds.map { requireNotNull(manager.getById(it)) }
			val fastNames = fixture.dropLast(1).mapTo(HashSet()) { it.name }
			val slowName = fixture.last().name
			sources.ensureExternalSourcesReady()
			restorePrevious = sources.setIsPinned(sources.getPinnedSources(), false)
			restoreFixture = sources.setIsPinned(fixture, true)
			settings.isSearchLocalOnly = false
			settings.isSearchPinnedOnly = true
			searchPrefs.globalMode = SearchSourceMode.PINNED_ONLY
			searchPrefs.globalHasResultsOnly = true
			searchPrefs.globalHideLibrary = false
			searchPrefs.globalFlatView = false
			val intent = Intent(context, SearchActivity::class.java)
				.putExtra(AppRouter.KEY_QUERY, query)
				.putExtra(AppRouter.KEY_KIND, SearchKind.SIMPLE)
				.putExtra(AppRouter.KEY_CATALOG_NOVEL_SCOPE, true)
			ActivityScenario.launch<SearchActivity>(intent).use { scenario ->
				lateinit var vm: SearchViewModel
				scenario.onActivity { vm = ViewModelProvider(it)[SearchViewModel::class.java] }
				withTimeout(20_000) {
					vm.renderSnapshots.first { snapshot ->
						val groups = snapshot.items.filterIsInstance<SearchResultsListModel>()
						vm.renderEpochFor(snapshot.items) == snapshot.epoch &&
							groups.count { it.source.name in fastNames && !it.isLoading && it.list.isNotEmpty() } == fastNames.size &&
							groups.any { it.source.name == slowName && it.isLoading }
					}
					while (calls(slowId) == 0) delay(20)
				}
				data class Anchor(val source: String, val position: Int, val offset: Int)
				var target: String? = null
				var positioned = false
				val before = withTimeout(20_000) {
					var anchor: Anchor? = null
					while (anchor == null) {
						scenario.onActivity { activity ->
							val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
							val adapter = recycler.adapter as SearchAdapter
							val lm = recycler.layoutManager as LinearLayoutManager
							if (!recycler.isShown || recycler.hasPendingAdapterUpdates() ||
								vm.renderEpochFor(adapter.items) == null) return@onActivity
							val fastRows = adapter.items.filterIsInstance<SearchResultsListModel>()
								.filter { it.source.name in fastNames && !it.isLoading && it.list.isNotEmpty() }
							if (fastRows.size != fastNames.size) return@onActivity
							val name = target ?: fastRows[1].source.name.also { target = it }
							val pos = adapter.items.indexOfFirst { it is SearchResultsListModel && it.source.name == name }
							if (!positioned) {
								assertTrue("The fixture needs an initially lower-ranked slow source",
									adapter.items.indexOfFirst { it is SearchResultsListModel && it.source.name == slowName } > pos)
								lm.scrollToPositionWithOffset(pos, 0)
								positioned = true
								return@onActivity
							}
							val row = lm.findViewByPosition(pos) ?: return@onActivity
							if (lm.findFirstVisibleItemPosition() == pos) {
								anchor = Anchor(name, pos, lm.getDecoratedTop(row) - recycler.paddingTop)
							}
						}
						if (anchor == null) delay(20)
					}
					checkNotNull(anchor)
				}
				jsHost.call(slowId, "searchNovels", listOf("ugs-scroll-release", 1))
				val after = withTimeout(20_000) {
					var observed: Anchor? = null
					while (observed == null) {
						scenario.onActivity { activity ->
							val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
							val adapter = recycler.adapter as SearchAdapter
							val lm = recycler.layoutManager as LinearLayoutManager
							if (!recycler.isShown || recycler.hasPendingAdapterUpdates() || recycler.isAnimating ||
								vm.renderEpochFor(adapter.items) == null ||
								vm.searchProgress.value != GlobalSearchProgress(5, 5)) return@onActivity
							val pos = adapter.items.indexOfFirst { it is SearchResultsListModel && it.source.name == before.source }
							val slowPos = adapter.items.indexOfFirst {
								it is SearchResultsListModel && it.source.name == slowName && !it.isLoading && it.list.isNotEmpty()
							}
							if (slowPos < 0 || adapter.items.any { it is LoadingFooter || (it is SearchResultsListModel && it.isLoading) }) return@onActivity
							assertTrue("Late result must move above the viewed group", slowPos < pos && pos > before.position)
							val first = lm.findFirstVisibleItemPosition()
							val row = lm.findViewByPosition(first) ?: return@onActivity
							val group = adapter.items.getOrNull(first) as? SearchResultsListModel ?: return@onActivity
							observed = Anchor(group.source.name, first, lm.getDecoratedTop(row) - recycler.paddingTop)
						}
						if (observed == null) delay(20)
					}
					checkNotNull(observed)
				}
				Log.i("PrivateLocalSearch", "progressive viewport: before=$before after=$after")
				assertEquals("Viewed logical source must remain anchored", before.source, after.source)
				assertTrue("Viewed row offset must remain stable", kotlin.math.abs(before.offset - after.offset) <= 2)
				for (id in pluginIds) assertEquals("One request per fixture source", 1, calls(id))
			}
		} finally {
			if (manager.isInstalled(slowId)) jsHost.call(slowId, "searchNovels", listOf("ugs-scroll-release", 1))
			settings.isSearchLocalOnly = true
			settings.isSearchPinnedOnly = previousPinned
			searchPrefs.globalMode = previousMode
			searchPrefs.globalHasResultsOnly = previousHasResults
			searchPrefs.globalHideLibrary = previousHideLibrary
			restoreFixture?.reverse()
			restorePrevious?.reverse()
			for (id in pluginIds) if (manager.isInstalled(id)) manager.uninstall(id)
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
		)
	}

	private suspend fun favourite(manga: Manga, space: FavouriteSpace) {
		data.storeManga(manga, replaceExisting = true)
		val category = favourites.createCategory("P2 fixture ${manga.id}", ListSortOrder.NEWEST, false, false, true, space)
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

	private suspend fun download(remote: Manga, space: FavouriteSpace): LocalManga {
		val destination = if (space == FavouriteSpace.NORMAL) normalRoot else privateRoot
		val image = File(root, "fixture.png")
		val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
		try { image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
		finally { bitmap.recycle() }
		val chapter = remote.chapters.orEmpty().single()
		val output = LocalMangaOutput.getOrCreate(destination, remote, DownloadFormat.MULTIPLE_CBZ)
		try {
			output.addPage(IndexedValue(0, chapter), image, 0, MimeType("image/png"))
			assertTrue(output.flushChapter(chapter))
			output.finish()
		} finally { output.close() }
		val copy = LocalMangaParser(output.rootFile).getManga(withDetails = true)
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
