package org.koitharu.kotatsu.favourites.domain

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.edit
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkManager
import com.google.android.material.button.MaterialButton
import com.hannesdorfmann.adapterdelegates4.ListDelegationAdapter
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.backup.local.domain.CustomCoverCodec
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MissingMangaSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.prefs.DownloadFormat
import org.koitharu.kotatsu.core.prefs.IsolatedPreferencesContext
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.MiyorareModernPaletteSource
import org.koitharu.kotatsu.core.prefs.MiyorareThemePreset
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.prefs.VisualEffectLevel
import org.koitharu.kotatsu.core.ui.favouritesControlFill
import org.koitharu.kotatsu.core.ui.favouritesControlForeground
import org.koitharu.kotatsu.core.ui.miyorareViewPalette
import org.koitharu.kotatsu.core.ui.miyorareViewPaletteFromPreferences
import org.koitharu.kotatsu.core.ui.resolveMiyorareThemeColors
import org.koitharu.kotatsu.core.ui.widgets.IconsView
import org.koitharu.kotatsu.core.util.ext.MimeType
import org.koitharu.kotatsu.details.data.ChapterProgressRepository
import org.koitharu.kotatsu.details.data.DetailsNavigationCache
import org.koitharu.kotatsu.details.domain.DetailsLoadUseCase
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.domain.maintenance.DownloadMaintenanceUseCase
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.categoryPresence
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupsRepository
import org.koitharu.kotatsu.favourites.groups.tracking.LibraryGroupTrackingRepository
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupDetailsViewModel
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupGridModel
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupTimelineEditorItem
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupUiModel
import org.koitharu.kotatsu.favourites.groups.ui.groupContinueColors
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.favourites.ui.list.FavouriteEmptyReason
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListViewModel
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.history.domain.MarkAsReadUseCase
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.ui.adapter.emptyStateListAD
import org.koitharu.kotatsu.list.ui.config.ListConfigSection
import org.koitharu.kotatsu.list.ui.config.ListConfigViewModel
import org.koitharu.kotatsu.list.ui.sort.ListSortViewModel
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.tracker.data.HeldFeedRow
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.domain.FeedAction
import org.koitharu.kotatsu.tracker.domain.TrackingRepository
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import org.koitharu.kotatsu.tracker.ui.feed.showClearFeedDialog
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.adapter.ListStateHolderListener
import org.koitharu.kotatsu.list.ui.adapter.buttonFooterAD
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.adapter.loadingFooterAD
import com.google.android.material.loadingindicator.LoadingIndicator
import org.koitharu.kotatsu.list.ui.model.DownloadVerification
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ExtensionFilter
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.QuickFilter
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.data.output.MaintenanceDirectoryIndex
import org.koitharu.kotatsu.local.domain.DeleteLocalMangaUseCase
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.scrobbling.mangaupdates.ui.MangaUpdatesAuthActivity
import java.io.File
import javax.inject.Inject

/** Uses the native list/filter and storage pipeline; no Details or source/network request. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DownloadedLocalStateTest {
	@get:Rule val hiltRule = HiltAndroidRule(this)
	@Inject lateinit var db: MangaDatabase
	@Inject lateinit var imageLoaderProvider: javax.inject.Provider<coil3.ImageLoader>
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var data: MangaDataRepository
	@Inject lateinit var index: LocalMangaIndex
	@Inject lateinit var local: LocalMangaRepository
	@Inject lateinit var deleteLocal: DeleteLocalMangaUseCase
	@Inject lateinit var ownership: FavouriteDownloadOwnershipIndex
	@Inject lateinit var destinations: DownloadDestinationStore
	@Inject lateinit var downloadMaintenance: DownloadMaintenanceUseCase
	@Inject lateinit var classifier: DownloadedContentClassifier
	@Inject lateinit var reconciler: LegacyFavouriteDownloadReconciler
	@Inject internal lateinit var refreshTitles: RefreshCategoryTitles
	@Inject lateinit var feedRepository: TrackingRepository
	@Inject lateinit var feedChecks: org.koitharu.kotatsu.tracker.domain.CheckNewChaptersUseCase
	@Inject lateinit var feedHistory: org.koitharu.kotatsu.history.data.HistoryRepository
	@Inject lateinit var autoDownload: org.koitharu.kotatsu.tracker.work.NewChapterDownload
	@Inject lateinit var notices: org.koitharu.kotatsu.tracker.work.TrackerNotificationHelper
	@Inject lateinit var feedDetails: org.koitharu.kotatsu.details.domain.DetailsInteractor
	@Inject lateinit var refreshSession: javax.inject.Provider<org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession>
	@Inject lateinit var refreshLock: org.koitharu.kotatsu.local.domain.MangaLock
	@Inject lateinit var repository: FavouritesRepository
	@Inject lateinit var mapper: MangaListMapper
	@Inject lateinit var markAsRead: MarkAsReadUseCase
	@Inject lateinit var filters: FavoritesListQuickFilter.Factory
	@Inject lateinit var quickFilters: FavouriteQuickFilterStore
	@Inject lateinit var search: FavouritesSearchMatcher
	@Inject lateinit var contentType: FavouriteContentTypeStore
	@Inject lateinit var display: FavouriteDisplayPreferences
	@Inject lateinit var unread: FavouriteUnreadCounter
	@Inject lateinit var sources: FavouriteSourceFilterStore
	@Inject lateinit var detailsCache: DetailsNavigationCache
	@Inject lateinit var shelfNavigation: FavouriteNavigationPreferences
	@Inject lateinit var groups: LibraryGroupsRepository
	@Inject lateinit var detailsLoad: DetailsLoadUseCase
	@Inject lateinit var covers: CustomCoverCodec
	@Inject lateinit var tracking: LibraryGroupTrackingRepository
	@Inject lateinit var progress: ChapterProgressRepository
	@Inject lateinit var setSelection: FavouriteSetSelectionStore
	@Inject lateinit var duplicates: LibraryDuplicateScanUseCase
	@Inject @LocalStorageChanges lateinit var events: MutableSharedFlow<LocalManga?>

	private val instrumentation = InstrumentationRegistry.getInstrumentation()
	private val context get() = instrumentation.targetContext
	private val viewModels = ViewModelStore()
	private lateinit var root: File
	private lateinit var privateRoot: File
	private lateinit var savedPrefs: Map<String, *>
	private lateinit var savedLibraryPrefs: Map<String, Map<String, *>>
	private lateinit var savedRepairPrefs: Map<String, *>
	private val layoutFile get() = File(context.noBackupFilesDir, FavouriteDisplayPreferences.PRIVATE_DISPLAY_FILE)
	private var previousLayout: ByteArray? = null
	private val navigationFile get() = File(context.noBackupFilesDir, FavouriteNavigationPreferences.PRIVATE_FILE)
	private var previousNavigation: ByteArray? = null
	private val filterFile get() = File(context.noBackupFilesDir, "favourites_private_shelf_filter")
	private var previousFilter: ByteArray? = null
	private val ids = HashSet<Long>()

	@Before fun setUp() = runBlocking {
		runCatching { WorkManager.getInstance(context) }.getOrElse {
			WorkManager.initialize(context, Configuration.Builder().build())
		}
		savedLibraryPrefs = listOf(
			"favourite_content_types", "normal_favourite_category_memory", "favourite_set_navigation",
		).associateWith { context.getSharedPreferences(it, Context.MODE_PRIVATE).all.toMap() }
		previousLayout = layoutFile.takeIf { it.exists() }?.readBytes()
		previousNavigation = navigationFile.takeIf { it.exists() }?.readBytes()
		previousFilter = filterFile.takeIf { it.exists() }?.readBytes()
		hiltRule.inject()
		db.clearAllTables()
		// The cache directory can use Android's /data/user/0 alias, while ownership persists canonical
		// physical paths. Use one physical root for the fixture and its configured destination.
		root = File(context.cacheDir, "batch11-${System.nanoTime()}").canonicalFile.apply { check(mkdirs()) }
		privateRoot = File(root, "private").apply { check(mkdirs()) }
		val prefs = PreferenceManager.getDefaultSharedPreferences(context)
		savedPrefs = prefs.all.toMap()
		val repairPrefs = context.getSharedPreferences("legacy_favourite_download_reconcile", Context.MODE_PRIVATE)
		savedRepairPrefs = repairPrefs.all.toMap()
		repairPrefs.edit(commit = true) { clear(); putBoolean("v1_complete", true) }
		prefs.edit(commit = true) {
			putString(AppSettings.KEY_LOCAL_STORAGE, root.path)
			putString(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT, privateRoot.path)
			remove("normal_download_legacy_roots")
			remove("private_download_legacy_roots")
			putStringSet(AppSettings.KEY_MANGA_LIST_BADGES, setOf("1"))
		}
		contentType.activateSpace(FavouriteSpace.NORMAL)
		contentType.setSelectedType(FavouriteContentType.MANGA, FavouriteSpace.NORMAL)
		display.setListMode(FavouriteContentType.MANGA, ListMode.GRID)
		display.setShowDownloaded(FavouriteContentType.MANGA, true)
		display.setListMode(FavouriteContentType.MANGA, ListMode.GRID, FavouriteSpace.PRIVATE)
		display.setShowDownloaded(FavouriteContentType.MANGA, true, FavouriteSpace.PRIVATE)
		display.setShowUnread(FavouriteContentType.MANGA, true, FavouriteSpace.PRIVATE)
		quickFilters.clear(FavouriteContentType.MANGA)
	}

	@After fun tearDown() = runBlocking {
		instrumentation.runOnMainSync { viewModels.clear() }
		display.awaitPrivateWrites()
		shelfNavigation.awaitPrivateWrites()
		previousNavigation?.let { navigationFile.writeBytes(it) } ?: check(!navigationFile.exists() || navigationFile.delete())
		previousLayout?.let { layoutFile.writeBytes(it) } ?: check(!layoutFile.exists() || layoutFile.delete())
		previousFilter?.let { filterFile.writeBytes(it) } ?: check(!filterFile.exists() || filterFile.delete())
		for (id in ids) index.delete(id)
		for ((name, snapshot) in savedLibraryPrefs) {
			val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
			prefs.restore(snapshot)
			check(prefs.all == snapshot)
		}
		PreferenceManager.getDefaultSharedPreferences(context).restore(savedPrefs)
		check(PreferenceManager.getDefaultSharedPreferences(context).all == savedPrefs)
		context.getSharedPreferences("legacy_favourite_download_reconcile", Context.MODE_PRIVATE).restore(savedRepairPrefs)
		check(context.getSharedPreferences("legacy_favourite_download_reconcile", Context.MODE_PRIVATE).all == savedRepairPrefs)
		root.deleteRecursively()
		Unit
	}

	/**
	 * Real filesystem + Room ownership regression for the destructive Downloads action.
	 * An identical remote manga in the other favourites space must retain its own file.
	 */
	@Test fun badgeRowsFollowSourcesSafetyAndSpace() = runBlocking {
		for (space in FavouriteSpace.entries) {
			val first = 840_000L + space.dbValue * 10
			val safe = remote(first)
			favourite(safe, space)
			favourite(remote(first + 1).copy(contentRating = org.koitharu.kotatsu.parsers.model.ContentRating.ADULT), space)
			favourite(remote(first + 2).copy(source = MissingMangaSource("OTHER_FIXTURE")), space)
			val filters = setOf(ListFilterOption.Source(safe.source), ListFilterOption.SFW)
			assertEquals(setOf(first), repository.visibleMemberships(space, filters).map { it.mangaId }.toSet())
		}
	}

	@Test fun privateLocalShortcutAndManagementRespectTheEffectiveShelf() = runBlocking {
		val space = FavouriteSpace.PRIVATE
		val prefs = context.getSharedPreferences("favourite_content_types", Context.MODE_PRIVATE)
		val before = prefs.all.toMap()
		contentType.awaitPrivateRestore()
		val filters = contentType.shelfFilter(space)
		val original = filters.value
		val normal = contentType.shelfFilter(FavouriteSpace.NORMAL).value
		val general = settings.listMode
		suspend fun select(value: FavouriteShelfFilter) {
			contentType.setShelfFilter(space, value)
			withTimeout(5_000) {
				filters.first { it == value }
				value.fixedType?.let { target -> contentType.selectedType(space).first { it == target } }
			}
		}
		try {
			for (filter in FavouriteShelfFilter.entries) {
				select(filter)
				val active = contentType.selectedType(space).value
				val other = FavouriteContentType.entries.single { it != active }
				assertEquals(other, contentType.managementType(space, other.name).value)
				contentType.setLastCategoryId(active, 15L, space)
				contentType.requestPrivateLocal()
				assertEquals(LOCAL_FAVOURITES_CATEGORY_ID, contentType.getLastCategoryId(active, space))
				assertEquals(active, contentType.selectedType(space).value)
				assertEquals(filter, filters.value)
				assertEquals(normal, contentType.shelfFilter(FavouriteSpace.NORMAL).value)
			}
			val config = ListConfigViewModel(
				SavedStateHandle(mapOf(AppRouter.KEY_LIST_SECTION to ListConfigSection.PrivateLocalFavourites)),
				settings, contentType, display, shelfNavigation,
			)
			assertTrue(config.isLocalFavouritesSection)
			val active = contentType.selectedType(space).value
			val legacy = settings.favoritesListMode
			val other = display.current(active)
			val newMode = if (config.listMode == ListMode.GRID) ListMode.LIST else ListMode.GRID
			config.listMode = newMode
			config.gridColumns = 5
			config.gridSize = 115
			val layout = display.current(active, space)
			assertEquals(newMode, layout.localListMode)
			assertEquals(5, layout.localGridColumns)
			assertEquals(115, layout.localGridSize)
			assertEquals(other, display.current(active))
			assertEquals(legacy, settings.favoritesListMode)
			assertEquals(general, settings.listMode)
		} finally {
			select(original)
			prefs.restore(before)
		}
	}

	@Test fun navigationUpgradeKeepsPrivateChoicesAndSeedsMissingValuesOnlyOnce() = runBlocking {
		IsolatedPreferencesContext(context).use { isolated ->
			val app = AppSettings(isolated)
			val normal = FavouriteSpace.NORMAL
			val vault = FavouriteSpace.PRIVATE
			val modeKey = "favourites_category_navigation_mode"
			val downloadedKey = "favourites_downloaded_sort_order"
			app.isAllFavouritesVisible = false
			app.allFavoritesSortOrder = ListSortOrder.OLDEST
			isolated.defaultPreferences.edit(commit = true) {
				putString(modeKey, "TAP")
				putString(downloadedKey, "ALPHABETIC")
			}
			val file = File(isolated.noBackupFilesDir, FavouriteNavigationPreferences.PRIVATE_FILE)
			file.writeText("""{"$modeKey":"SWIPE"}""")
			fun reopen() = FavouriteNavigationPreferences(isolated, app)
			val first = reopen()
			assertEquals(FavouriteCategoryNavigationMode.TAP, first.mode(normal).value)
			assertEquals(FavouriteCategoryNavigationMode.SWIPE, first.mode(vault).value)
			assertFalse(first.allVisible(vault).first())
			assertEquals(ListSortOrder.OLDEST, first.allOrder(vault))
			assertEquals(ListSortOrder.ALPHABETIC, first.downloadedOrder(vault).value)
			first.setMode(normal, FavouriteCategoryNavigationMode.TAP_AND_SWIPE)
			first.setAllVisible(normal, true)
			first.setAllOrder(normal, ListSortOrder.NEWEST)
			first.setDownloadedOrder(normal, ListSortOrder.LAST_READ)
			first.awaitPrivateWrites()
			val next = reopen()
			assertFalse(next.allVisible(vault).first())
			assertEquals(ListSortOrder.OLDEST, next.allOrder(vault))
			assertEquals(ListSortOrder.ALPHABETIC, next.downloadedOrder(vault).value)
			val original = app.getAllValues()
			next.setAllVisible(vault, true)
			next.setMode(vault, FavouriteCategoryNavigationMode.TAP)
			next.setAllOrder(vault, ListSortOrder.PROGRESS)
			next.setDownloadedOrder(vault, ListSortOrder.TOTAL_CHAPTERS)
			next.awaitPrivateWrites()
			assertEquals(original, app.getAllValues())
			app.upsertAll(mapOf(AppSettings.KEY_ALL_FAVOURITES_VISIBLE to false, modeKey to "SWIPE"))
			val restored = reopen()
			assertFalse(restored.allVisible(normal).first())
			assertTrue(restored.allVisible(vault).first())
			assertEquals(FavouriteCategoryNavigationMode.SWIPE, restored.mode(normal).value)
			assertEquals(FavouriteCategoryNavigationMode.TAP, restored.mode(vault).value)
			assertEquals(ListSortOrder.NEWEST, restored.allOrder(normal))
			assertEquals(ListSortOrder.PROGRESS, restored.allOrder(vault))
			assertEquals(ListSortOrder.LAST_READ, restored.downloadedOrder(normal).value)
			assertEquals(ListSortOrder.TOTAL_CHAPTERS, restored.downloadedOrder(vault).value)
		}
	}

	@Test fun virtualSortSheetsUpdateOnlyTheOwningSpaceWhileListsStayAlive() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val vault = FavouriteSpace.PRIVATE
		val history = settings.historySortOrder
		val downloaded = DOWNLOADED_FAVOURITES_CATEGORY_ID
		fun sheet(section: ListConfigSection) = ListSortViewModel(
			SavedStateHandle(mapOf(AppRouter.KEY_LIST_SECTION to section)), settings, repository, shelfNavigation,
		)
		for (space in FavouriteSpace.entries) {
			shelfNavigation.setAllOrder(space, ListSortOrder.NEWEST)
			shelfNavigation.setDownloadedOrder(space, ListSortOrder.ALPHABETIC)
		}
		val main = favouritesViewModel(space = normal, storeKey = "normal")
		val privateList = favouritesViewModel(space = vault, storeKey = "private")
		val normalDownloads = favouritesViewModel(downloaded, normal, storeKey = "normalDownloads")
		val privateDownloads = favouritesViewModel(downloaded, vault, storeKey = "privateDownloads")
		val progress = sheet(ListConfigSection.Favorites(PRIVATE_IN_PROGRESS_CATEGORY_ID, vault))
		progress.onTypeClick(ListSortOrder.Type.DATE_ADDED)
		assertEquals(ListSortOrder.OLDEST, privateList.sortOrder.value)
		assertEquals(ListSortOrder.OLDEST, sheet(ListConfigSection.Favorites(PRIVATE_COMPLETED_CATEGORY_ID, vault)).sortOrder.value)
		assertEquals(ListSortOrder.NEWEST, settings.allFavoritesSortOrder)
		sheet(ListConfigSection.Favorites(downloaded, vault)).onTypeClick(ListSortOrder.Type.ALPHABETICAL)
		assertEquals(ListSortOrder.ALPHABETIC_REVERSE, privateDownloads.sortOrder.value)
		assertEquals(ListSortOrder.ALPHABETIC, normalDownloads.sortOrder.value)
		assertEquals(ListSortOrder.ALPHABETIC_REVERSE, sheet(ListConfigSection.PrivateLocalFavourites).sortOrder.value)
		sheet(ListConfigSection.Favorites(0L, normal)).onTypeClick(ListSortOrder.Type.LAST_READ)
		sheet(ListConfigSection.LocalFavourites).onTypeClick(ListSortOrder.Type.DATE_ADDED)
		withTimeout(5_000) { main.sortOrder.first { it == ListSortOrder.LAST_READ } }
		assertEquals(ListSortOrder.OLDEST, normalDownloads.sortOrder.value)
		assertEquals(ListSortOrder.OLDEST, privateList.sortOrder.value)
		assertEquals(ListSortOrder.ALPHABETIC_REVERSE, privateDownloads.sortOrder.value)
		assertEquals(history, settings.historySortOrder)
	}

	@Test fun displayUpgradeCopiesBothTypesOnceAndKeepsPrivateOutOfSettings() = runBlocking {
		IsolatedPreferencesContext(context).use { isolated ->
			val prefs = isolated.defaultPreferences
			val app = AppSettings(isolated)
			val types = FavouriteContentTypeStore(isolated)
			types.awaitPrivateRestore()
			val space = FavouriteSpace.PRIVATE
			val manga = FavouriteContentType.MANGA
			val novel = FavouriteContentType.NOVEL
			app.favoritesListMode = ListMode.LIST
			app.gridSize = 115
			prefs.edit(commit = true) {
				putString("favourites_display_manga_list_mode", "COVER_ONLY")
				putInt("favourites_display_manga_grid_size", 120)
				putInt("favourites_display_novel_grid_columns", 5)
			}
			fun reopen() = FavouriteDisplayPreferences(isolated, app, types)
			val first = reopen()
			val seed = first.state(space).value
			assertEquals(first.state(FavouriteSpace.NORMAL).value, seed)
			assertEquals(ListMode.COVER_ONLY, seed.getValue(manga).listMode)
			assertEquals(120, seed.getValue(manga).gridSize)
			assertEquals(ListMode.LIST, seed.getValue(manga).localListMode)
			assertEquals(115, seed.getValue(manga).localGridSize)
			assertNull(seed.getValue(manga).localGridColumns)
			assertEquals(5, seed.getValue(novel).gridColumns)
			first.setGridColumns(novel, 2)
			first.setGridSize(manga, 90)
			val layouts = reopen()
			assertEquals(seed, layouts.state(space).value)
			val before = app.getAllValues()
			val navigation = FavouriteNavigationPreferences(isolated, app)
			navigation.awaitPrivateWrites()
			val sheet = ListConfigViewModel(
				SavedStateHandle(mapOf(AppRouter.KEY_LIST_SECTION to ListConfigSection.Favorites(0L, space, novel))),
				app, types, layouts, navigation,
			)
			with(sheet) {
				listMode = ListMode.DETAILED_LIST
				gridColumns = 4
				gridSize = 130
				isTitleOverCover = false
				isGridSpacingIncreased = true
				showDownloaded = false
				showUnread = false
				showLocalSource = false
				showLanguage = false
				showContinueReading = true
				showCategoryTabs = false
				showCategoryCounts = false
			}
			layouts.awaitPrivateWrites()
			val expected = seed.getValue(novel).copy(
				listMode = ListMode.DETAILED_LIST, gridColumns = 4, gridSize = 130,
				titleOverCover = false, gridSpacingIncreased = true, showDownloaded = false,
				showUnread = false, showLocalSource = false, showLanguage = false,
				showContinueReading = true, showCategoryTabs = false, showCategoryCounts = false,
			)
			assertEquals(expected, layouts.current(novel, space))
			assertEquals(seed.getValue(manga), layouts.current(manga, space))
			assertEquals(before, app.getAllValues())
			app.upsertAll(mapOf("favourites_display_novel_grid_columns" to 6))
			val restarted = reopen()
			assertEquals(6, restarted.current(novel).gridColumns)
			assertEquals(expected, restarted.current(novel, space))
			assertEquals(seed.getValue(manga), restarted.current(manga, space))
		}
	}

	@Test fun emptyShelvesObserveOnlyTheirOwnLayoutAcrossSpaceAndTypeSwitches() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val vault = FavouriteSpace.PRIVATE
		val manga = FavouriteContentType.MANGA
		val novel = FavouriteContentType.NOVEL
		contentType.awaitPrivateRestore()
		for (space in FavouriteSpace.entries) {
			contentType.setShelfFilter(space, FavouriteShelfFilter.BOTH)
			withTimeout(5_000) { contentType.shelfFilter(space).first { it == FavouriteShelfFilter.BOTH } }
			contentType.setSelectedType(manga, space)
			display.setGridColumns(manga, 3, space)
			display.setGridColumns(novel, 2, space)
		}
		val main = favouritesViewModel(space = normal, storeKey = "normal")
		val privateList = favouritesViewModel(space = vault, storeKey = "private")
		for (model in listOf(main, privateList)) {
			model.awaitContent("Empty shelf") { it.lastOrNull() is EmptyState }
		}
		withTimeout(10_000) {
			contentType.activateSpace(vault)
			display.setGridColumns(manga, 5, vault)
			privateList.gridColumns.first { it == 5 }
			assertEquals(3, main.gridColumns.value)
			contentType.activateSpace(normal)
			display.setGridColumns(manga, 4, normal)
			main.gridColumns.first { it == 4 }
			assertEquals(5, privateList.gridColumns.value)
			contentType.activateSpace(vault)
			contentType.setSelectedType(novel, vault)
			privateList.gridColumns.first { it == 2 }
			display.setGridSize(novel, 135, vault)
			privateList.gridScale.first { it == 1.35f }
			contentType.setSelectedType(manga, vault)
			privateList.gridColumns.first { it == 5 }
			assertEquals(4, main.gridColumns.value)
		}
	}

	@Test fun deletingNormalDownloadPreservesPrivateCopy() = runBlocking {
		val manga = remote(810_041L)
		favourite(manga, FavouriteSpace.NORMAL)
		favourite(manga, FavouriteSpace.PRIVATE)
		val normal = download(root, manga)
		val private = download(privateRoot, manga)
		assertNotEquals(normal.file.canonicalPath, private.file.canonicalPath)
		val presence = db.getExhentaiPresenceDao()
		for (space in FavouriteSpace.entries) {
			val category = repository.getCategoriesIds(manga.id, space).single()
			refreshTitles.run(setOf(manga.id), space, category, RefreshMode.DOWNLOADS,
				{ true }, scanMode = DownloadScanMode.FAST) {}
			assertEquals(1, presence.findForSpace(space.categoryPresence).size)
		}
		db.getFavouriteDownloadIndexDao().upsert(
			listOf(
				FavouriteDownloadIndexEntity(manga.id, FavouriteSpace.NORMAL.dbValue, normal.file.canonicalPath),
				FavouriteDownloadIndexEntity(manga.id, FavouriteSpace.PRIVATE.dbValue, private.file.canonicalPath),
			),
		)
		deleteLocal.deleteOwnedDownloadAtRoot(manga, root, FavouriteSpace.NORMAL)
		assertFalse("Selected Normal download should be deleted", normal.file.exists())
		assertTrue("Private copy must survive", private.file.exists())
		assertTrue(presence.findForSpace(FavouriteSpace.NORMAL.categoryPresence).isEmpty())
		assertEquals(1, presence.findForSpace(FavouriteSpace.PRIVATE.categoryPresence).size)
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, manga.id))
		assertEquals(
			private.file.canonicalPath,
			db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.PRIVATE.dbValue, manga.id)?.path,
		)
	}

	@Test fun mismatchedSelectedDestinationCannotDeleteAnOwnedFile() = runBlocking {
		val manga = remote(810_042L)
		data.storeManga(manga, replaceExisting = true)
		val normal = download(root, manga)
		db.getFavouriteDownloadIndexDao().upsert(
			FavouriteDownloadIndexEntity(manga.id, FavouriteSpace.NORMAL.dbValue, normal.file.canonicalPath),
		)
		val rejected = runCatching {
			deleteLocal.deleteOwnedDownloadAtRoot(manga, privateRoot, FavouriteSpace.NORMAL)
		}.exceptionOrNull()
		assertTrue("An unrelated task destination must be rejected: $rejected", rejected is java.io.IOException)
		assertTrue("A rejected deletion must not touch the real file", normal.file.exists())
		assertEquals(
			normal.file.canonicalPath,
			db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, manga.id)?.path,
		)
	}

	@Test fun sharedPhysicalNormalPrivateOwnershipPreventsDeletion() = runBlocking {
		val manga = remote(810_043L)
		data.storeManga(manga, replaceExisting = true)
		val normal = download(root, manga)
		val path = normal.file.canonicalPath
		db.getFavouriteDownloadIndexDao().upsert(
			listOf(
				FavouriteDownloadIndexEntity(manga.id, FavouriteSpace.NORMAL.dbValue, path),
				FavouriteDownloadIndexEntity(manga.id, FavouriteSpace.PRIVATE.dbValue, path),
			),
		)
		val rejected = runCatching {
			deleteLocal.deleteOwnedDownloadAtRoot(manga, root, FavouriteSpace.NORMAL)
		}.exceptionOrNull()
		assertTrue("Shared physical ownership must block deletion: $rejected", rejected is java.io.IOException)
		assertTrue("A shared file must remain available", normal.file.exists())
		assertEquals(2, db.getFavouriteDownloadIndexDao().findEntriesByPath(path).size)
	}

	@Test fun completionUpdatesBadgeAndBothNativeFiltersWithoutDetails() = runBlocking {
		val remote = remote(810_011L)
		val notDownloaded = remote(810_016L)
		favourite(remote)
		favourite(notDownloaded)
		assertEquals(setOf(remote.id, notDownloaded.id), repository.getAllManga().map { it.id }.toSet())
		val vm = favouritesViewModel()
		vm.awaitContent("initial non-downloaded favourites") { it.grid(remote.id)?.isSaved == false }
		val indexJob = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { events.collect(index) }
		val ownershipJob = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { events.collect(ownership) }
		try {
			val copy = download(root, remote)
			// Match the already-authoritative DownloadWorker: durable ownership and alias precede completion.
			db.getFavouriteDownloadIndexDao().upsert(listOf(FavouriteDownloadIndexEntity(remote.id, 0, copy.file.canonicalPath)))
			local.rememberDownloadedIdentity(remote, copy)
			assertEquals(setOf(remote.id), classifier.getDownloadedIds(FavouriteSpace.NORMAL, listOf(remote.id)))
			events.emit(copy)
			vm.awaitContent("completed download badge") { it.grid(remote.id)?.isSaved == true }
			vm.setFilterOption(ListFilterOption.Downloaded, true)
			vm.awaitContent("Downloaded filter") { it.grid(remote.id)?.isSaved == true && it.grid(notDownloaded.id) == null }
			vm.setFilterOption(ListFilterOption.NOT_DOWNLOADED, true)
			vm.awaitContent("Not Downloaded filter") { it.grid(remote.id) == null && it.grid(notDownloaded.id)?.isSaved == false }
			vm.setFilterOption(ListFilterOption.NOT_DOWNLOADED, false)
			vm.awaitContent("inactive download filter") { it.grid(remote.id)?.isSaved == true && it.grid(notDownloaded.id)?.isSaved == false }

			// Repeated concrete events need a fresh lookup without publishing a transient false badge.
			var missingBadge = false
			val observer = launch(start = CoroutineStart.UNDISPATCHED) {
				vm.content.collect { if (it.grid(remote.id)?.isSaved == false) missingBadge = true }
			}
			repeat(3) { events.emit(copy); delay(100) }
			observer.cancel()
			assertFalse("An unchanged download must not blink during card metadata refresh", missingBadge)
		} finally {
			indexJob.cancel(); ownershipJob.cancel()
		}
	}

	/**
	 * Reproduces entry into Favourites with durable ownership already committed.
	 * Unlike completionUpdatesBadgeAndBothNativeFiltersWithoutDetails, no completion event
	 * or Details navigation can repair the state after the ViewModel starts.
	 *
	 * A false card emission is a real UI regression even if the asynchronous lookup
	 * eventually corrects it. The test records emissions instead of inspecting source.
	 */
	@Test fun preexistingDownloadNeverPublishesFalseBadgeBeforeEnrichmentCompletes() = runBlocking {
		val remote = remote(810_019L)
		favourite(remote)
		val copy = download(root, remote)
		db.getFavouriteDownloadIndexDao().upsert(
			listOf(FavouriteDownloadIndexEntity(remote.id, FavouriteSpace.NORMAL.dbValue, copy.file.canonicalPath)),
		)
		local.rememberDownloadedIdentity(remote, copy)
		assertEquals(setOf(remote.id), classifier.getKnownDownloadedIds(FavouriteSpace.NORMAL, listOf(remote.id)))

		val vm = favouritesViewModel()
		val observed = mutableListOf<DownloadVerification?>()
		val observer = launch(start = CoroutineStart.UNDISPATCHED) {
			vm.content.collect { models ->
				models.grid(remote.id)?.let { observed += it.downloadVerification }
			}
		}
		try {
			vm.awaitContent("preexisting downloaded badge without Details or completion event") {
				it.grid(remote.id)?.downloadVerification == DownloadVerification.VERIFIED_DOWNLOADED
			}
			assertTrue("Expected a verified downloaded card emission: $observed", observed.contains(DownloadVerification.VERIFIED_DOWNLOADED))
			assertFalse(
				"An indexed preexisting download was rendered as false before enrichment: $observed",
				observed.contains(DownloadVerification.VERIFIED_NOT_DOWNLOADED),
			)
		} finally {
			observer.cancel()
		}
	}

	@Test fun ownershipCompletionCanPrecedeLocalIndexWithoutLosingMetadataOrMembership() = runBlocking {
		val remote = remote(810_017L)
		favourite(remote)
		val memberships = repository.getCategoriesIds(remote.id)
		val copy = download(root, remote)
		assertNotEquals(remote.id, copy.manga.id)
		assertFalse(copy.manga.id in db.getMangaDao())
		// Deterministically exercise the order that independent BaseApp collectors can take.
		ownership.emit(copy)
		assertNotNull(db.getMangaDao().find(copy.manga.id))
		assertEquals(copy.file.canonicalPath, db.getFavouriteDownloadIndexDao().findEntry(0, copy.manga.id)?.path)
		index.emit(copy)
		assertEquals(memberships, repository.getCategoriesIds(remote.id))
		assertEquals(remote.title, db.getMangaDao().find(remote.id)?.manga?.title)
		assertNotNull(db.getLocalMangaIndexDao().findPath(copy.manga.id))
	}

	@Test fun genericListRemapsConcreteCompletionAndNullInvalidation() = runBlocking {
		val remote = remote(810_012L)
		data.storeManga(remote, replaceExisting = true)
		val storage = MutableSharedFlow<LocalManga?>()
		lateinit var vm: GenericList
		instrumentation.runOnMainSync {
			vm = GenericList(settings, data, storage, mapper, remote)
			viewModels.put("generic", vm)
		}
		withTimeout(10_000) { vm.content.first { it.grid(remote.id)?.isSaved == false } }
		val copy = download(root, remote)
		local.rememberDownloadedIdentity(remote, copy)
		storage.emit(copy)
		withTimeout(10_000) { vm.content.first { it.grid(remote.id)?.isSaved == true } }
		index.delete(remote.id)
		storage.emit(null)
		withTimeout(10_000) { vm.content.first { it.grid(remote.id)?.isSaved == false } }
		Unit
	}

	@Test fun categoryRefreshRejectsDuplicatesAndDropsTransientProgressOnRecreation() = runBlocking {
		val selected = remote(810_090L)
		favourite(selected)
		val space = FavouriteSpace.NORMAL
		val category = repository.getCategoriesIds(selected.id).single()
		val denied = object : android.content.ContextWrapper(context) {
			override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
				if (permission == android.Manifest.permission.POST_NOTIFICATIONS) android.content.pm.PackageManager.PERMISSION_DENIED
				else super.checkPermission(permission, pid, uid)
		}
		fun create() = org.koitharu.kotatsu.favourites.ui.container.CategoryRefreshViewModel(
			denied, dagger.Lazy { refreshTitles }, refreshSession.get(),
		)
		lateinit var model: org.koitharu.kotatsu.favourites.ui.container.CategoryRefreshViewModel
		refreshLock.lock(selected.id)
		try {
			instrumentation.runOnMainSync {
				model = create()
				assertTrue(model.open(space))
				model.start(setOf(selected.id), space, category, RefreshMode.DOWNLOADS)
				assertFalse(model.open(space))
				assertEquals(0, model.status.value?.counts?.percent)
				assertNull(create().status.value)
				model.cancel()
			}
			val end = withTimeout(10_000) { model.status.first { it?.terminalMessage != null } }
			assertEquals(R.string.category_refresh_cancelled, end?.terminalMessage)
			assertEquals(1, end?.counts?.remaining)
		} finally {
			refreshLock.unlock(selected.id)
		}
		instrumentation.runOnMainSync {
			model.dismiss()
			assertTrue(model.open(space))
			model.start(setOf(selected.id), space, category, RefreshMode.DOWNLOADS)
		}
		val end = withTimeout(10_000) { model.status.first { it?.terminalMessage != null } }
		assertEquals(R.string.category_refresh_done, end?.terminalMessage)
		assertEquals(100, end?.counts?.percent)
		assertEquals(0, end?.counts?.failed)
	}

	@Test fun categoryRefreshTargetsRespectTypeSpaceAndEmptyCategories() = runBlocking {
		val selected = remote(810_091L)
		val hidden = remote(810_092L)
		val novel = remote(810_093L).copy(source = MissingMangaSource("LN_REFRESH"))
		favourite(selected)
		favourite(hidden, FavouriteSpace.PRIVATE)
		favourite(novel)
		favourite(remote(810_094L))
		val normal = repository.getCategoriesIds(selected.id).single()
		val privateId = repository.getCategoriesIds(hidden.id, FavouriteSpace.PRIVATE).single()
		val books = repository.getCategoriesIds(novel.id).single()
		val empty = repository.createCategory("Empty", ListSortOrder.NEWEST, false, false, true)
		val previous = contentType.novelCategoryIds.value
		try {
			contentType.setCategoryType(normal, FavouriteContentType.MANGA)
			contentType.setCategoryType(privateId, FavouriteContentType.MANGA)
			contentType.setCategoryType(books, FavouriteContentType.NOVEL)
			assertEquals(setOf(selected.id), favouritesViewModel(normal).categoryRefreshIds())
			assertEquals(emptySet<Long>(), favouritesViewModel(empty.id).categoryRefreshIds())
			contentType.setSelectedType(FavouriteContentType.MANGA, FavouriteSpace.PRIVATE)
			assertEquals(setOf(hidden.id), favouritesViewModel(privateId, FavouriteSpace.PRIVATE).categoryRefreshIds())
			contentType.setSelectedType(FavouriteContentType.NOVEL, FavouriteSpace.NORMAL)
			assertEquals(setOf(novel.id), favouritesViewModel(books).categoryRefreshIds())
		} finally {
			contentType.setSelectedType(FavouriteContentType.MANGA, FavouriteSpace.NORMAL)
			for (id in listOf(normal, privateId, books)) {
				contentType.setCategoryType(id, if (id in previous) FavouriteContentType.NOVEL else FavouriteContentType.MANGA)
			}
		}
	}

	@Test fun allRefreshFollowsTitlesAcrossRetainedCategoryTabsInBothSpaces() = runBlocking {
		val type = FavouriteContentType.MANGA
		val oldUnread = display.current(type).showUnread
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
			putBoolean(AppSettings.KEY_OFFLINE_DISABLED, true)
			putBoolean(AppSettings.KEY_TRACKER_WIFI_ONLY, false)
		}
		try {
			display.setShowUnread(type, true)
			for (space in FavouriteSpace.entries) {
				val other = if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
				val active = repository.createSet("Selected", space)
				val outside = repository.getSets(space).first { it.setId != active.setId }
				val a = repository.createCategory("A", ListSortOrder.NEWEST, false, false, true, space, active.setId)
				val b = repository.createCategory("B", ListSortOrder.NEWEST, false, false, true, space, active.setId)
				val c = repository.createCategory("C", ListSortOrder.NEWEST, false, false, true, space, outside.setId)
				val title = remote(811_100L + space.dbValue * 10)
				val excluded = remote(title.id + 1)
				val first = title.chapters!!.single()
				val second = first.copy(id = first.id + 1, number = 2f, title = "Chapter 2", url = "/all/2")
				val fresh = title.copy(chapters = listOf(first, second))
				data.storeManga(title, replaceExisting = true)
				repository.updateCategoryMemberships(listOf(title), mapOf(a.id to true, b.id to true), space)
				repository.updateCategoryMemberships(listOf(excluded), mapOf(c.id to true), space)
				favourite(remote(title.id + 2), other)
				val destination = if (space == FavouriteSpace.NORMAL) root else privateRoot
				download(destination, title)
				download(destination, excluded)
				val query = FavouritesContainerFragment.queryFor(space)
				val oldQuery = query.value
				val oldType = contentType.selectedType(space).value
				try {
					query.value = ""
					contentType.setSelectedType(type, space)
					quickFilters.clear(type, space)
					sources.clear(type, space)
					setSelection.select(active, space, type)
					val visible = listOf(title.id)
					suspend fun FavouritesListViewModel.show(label: String, count: Int, saved: Boolean) {
						updateVisibleCards(visible)
						setWorkActive(true)
						awaitContent("$space $label: $count chapters, saved=$saved", {
							val card = content.value.grid(title.id)
							"unread=${card?.unreadCount}, download=${card?.downloadVerification}"
						}) {
							val card = it.grid(title.id)
							card != null && card.unreadCount == count && card.counter == count && card.isSaved == saved &&
								card.downloadVerification != DownloadVerification.UNRESOLVED
						}
					}
					val regular = favouritesViewModel(b.id, space, storeKey = "regular")
					regular.show("B before", 1, false)
					regular.setWorkActive(false)
					val all = favouritesViewModel(space = space, storeKey = "all")
					all.show("All before", 1, false)
					val ids = checkNotNull(all.categoryRefreshIds())
					assertEquals(setOf(title.id), ids)
					val calls = mutableListOf<Long>()
					var counts = RefreshCounts(0)
					refreshTitles.run(ids, space, 0L, RefreshMode.BOTH, { true }, active.setId, DownloadScanMode.THOROUGH, fetch = {
						calls.add(it.id)
						fresh
					}) { counts = it }
					assertEquals(RefreshCounts(2, updated = 2), counts)
					all.onRefresh() // The container invalidates only the page that completed the refresh.
					for ((label, page) in listOf("All" to all, "B" to regular, "All again" to all)) {
						page.show(label, 2, true)
						assertEquals(second.id, data.findMangaById(title.id, withChapters = true)?.chapters?.last()?.id)
						assertEquals(1, feedRepository.getNewChaptersCount(title.id, space))
						val items = feedRepository.observeTrackingLog(10, emptySet(), space).first()
						assertEquals(second.id, items.single { it.manga.id == title.id }.chapters.single().id)
						assertEquals(0, feedRepository.getNewChaptersCount(title.id, other))
						assertTrue(feedRepository.observeTrackingLog(10, emptySet(), other).first().none { it.manga.id == title.id })
						page.setWorkActive(false)
					}
					assertEquals(visible, calls)
					assertEquals(setOf(title.id), classifier.getDownloadedIds(space, visible + excluded.id))
					assertTrue(classifier.getDownloadedIds(other, visible).isEmpty())
					// Moving both categories preserves membership in the space but removes it from this All.
					val third = second.copy(id = second.id + 1, number = 3f, title = "Chapter 3", url = "/all/3")
					assertEquals(RefreshResult.SKIPPED, refreshTitles.checkTitle(fresh, space, 0L, { true }, fetch = {
						assertEquals(2, repository.moveCategoriesToSet(listOf(a.id, b.id), outside.setId, space, active.setId))
						title.copy(chapters = listOf(first, second, third))
					}, setId = active.setId))
					assertEquals(1, feedRepository.getNewChaptersCount(title.id, space))
					assertEquals(second.id, data.findMangaById(title.id, withChapters = true)?.chapters?.last()?.id)
				} finally {
					query.value = oldQuery
					contentType.setSelectedType(oldType, space)
				}
			}
		} finally {
			display.setShowUnread(type, oldUnread)
		}
	}

	@Test fun feedOrderingAndNotificationSummariesFollowOwnedEvents() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val vault = FavouriteSpace.PRIVATE
		val tracks = db.getTracksDao()
		val a = remote(810_096L)
		val b = remote(810_097L)
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
			putBoolean(AppSettings.KEY_TRACKER_ENABLED, true)
			putStringSet(AppSettings.KEY_TRACK_SOURCES, setOf(AppSettings.TRACK_FAVOURITES))
		}
		val category = repository.createCategory("Shared checks", ListSortOrder.NEWEST, true, false, true, normal).id
		val entries = listOf(a, b).map { manga ->
			favourite(manga, vault)
			repository.updateCategoryMemberships(listOf(manga), mapOf(category to true), normal)
			val update = MangaUpdates.Success(manga, manga.chapters!!.single().branch, manga.chapters!!, true)
			val request = checkNotNull(feedRepository.request(manga.id, normal, { true }))
			assertTrue(feedRepository.saveUpdates(update, request))
			val selected = update.copy(selection = checkNotNull(feedRepository.manualSelection(manga.id)))
			selected to checkNotNull(notices.createNotification(selected))
		}
		val sql = db.openHelper.writableDatabase
		sql.execSQL("UPDATE track_logs SET created_at=CASE manga_id WHEN ${a.id} THEN 100 ELSE 200 END")
		sql.execSQL("INSERT INTO feed_counters(manga_id,space,count) VALUES (${a.id},-1,100)")
		db.getTrackLogsDao().insert(org.koitharu.kotatsu.tracker.data.TrackLogEntity(
			mangaId = a.id, chapters = "private", createdAt = 300L, isUnread = true, space = 1,
		))
		tracks.setCounter(a.id, 3, 0)
		tracks.setCounter(a.id, 1, 1)
		tracks.setCounter(b.id, 3, 1)
		assertEquals(3, feedDetails.observeNewChapters(a.id, normal).first())
		assertEquals(1, feedDetails.observeNewChapters(a.id, vault).first())
		val order = ListSortOrder.NEW_CHAPTERS
		val filters = setOf(ListFilterOption.Macro.NEW_CHAPTERS)
		assertEquals(listOf(a.id, b.id), db.getFavouritesDao().observeAll(order, filters, 10).first().map { it.favourite.mangaId })
		assertEquals(listOf(b.id, a.id), db.getPrivateFavouritesDao().observeAll(order, filters, 10).first().map { it.favourite.mangaId })
		val candidates = "manga.manga_id IN (${a.id},${b.id})"
		assertEquals(listOf(b.id, a.id), db.getFavouritesDao().observeDownloaded(vault, candidates, order, filters, 10)
			.first().map { it.manga.id })
		assertEquals(listOf(b.id, a.id), feedRepository.observeUpdatedManga(10, emptySet()).first().map { it.manga.id })
		assertNotNull(notices.createGroupNotification(feedRepository.publishable(entries)))
		val failure = MangaUpdates.Failure(a, IllegalStateException("offline"), entries.first().first.selection)
		val request = checkNotNull(feedRepository.request(a.id, normal, { true }, failure.selection))
		assertTrue(feedRepository.saveUpdates(failure, request))
		assertTrue(feedRepository.canPublish(failure))
		assertFalse(feedRepository.canPublish(failure.copy(selection = failure.selection!!.copy(space = vault))))
		repository.updateCategoryMemberships(listOf(a), mapOf(category to false), normal)
		assertFalse(feedRepository.canPublish(failure))
		assertNull(notices.createGroupNotification(feedRepository.publishable(entries)))
		assertEquals(listOf(b.id), feedRepository.publishable(entries).map { it.manga.id })
	}

	@Test fun clearFeedDialogUsesCustomRedAndEmerald() {
		settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
		settings.isMiyorareCustomBackgroundColorSync = false
		assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
		for (style in listOf(MiyorareDesignStyle.CLASSIC, MiyorareDesignStyle.MODERN)) {
			settings.setMiyorareDesignStyle(style)
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				settings.setMiyorareThemePreset(preset)
				ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
					val calls = mutableListOf<Boolean>()
					scenario.onActivity { activity ->
						val palette = activity.miyorareViewPalette(settings, VisualEffectLevel.BALANCED)
						assertEquals(preset, palette.preset)
						if (preset == MiyorareThemePreset.CUSTOM) assertEquals(android.graphics.Color.RED, palette.customAccentIdentity)
						for (confirm in listOf(false, true)) {
							val dialog = showClearFeedDialog(activity, palette) { calls.add(it) }
							try {
								val box = checkNotNull(dialog.findViewById<android.widget.CheckBox>(R.id.checkbox))
								assertTrue(box.isChecked)
								assertEquals(palette.onSurface, box.currentTextColor)
								assertEquals(palette.primary, box.buttonTintList?.getColorForState(box.drawableState, 0))
								box.performClick()
								assertEquals(palette.onSurfaceVariant, box.buttonTintList?.getColorForState(box.drawableState, 0))
								val button = dialog.getButton(if (confirm) android.content.DialogInterface.BUTTON_POSITIVE
									else android.content.DialogInterface.BUTTON_NEGATIVE)
								assertEquals(palette.primary, button.currentTextColor)
								button.performClick()
							} finally {
								dialog.dismiss()
							}
						}
					}
					instrumentation.waitForIdleSync()
					assertEquals(listOf(false), calls)
				}
			}
		}
	}

	@Test fun clearFeedAndUndoWriteOnlyTheChosenSpace() = runBlocking {
		val title = remote(810_097L)
		val id = title.id
		val sql = db.openHelper.writableDatabase
		val logs = db.getTrackLogsDao()
		val tracks = db.getTracksDao()
		favourite(title, FavouriteSpace.NORMAL)
		favourite(title, FavouriteSpace.PRIVATE)
		tracks.initialize(TrackEntity.create(id))
		tracks.setCounter(id, 3, 0)
		tracks.setCounter(id, 7, 1)
		sql.execSQL("INSERT INTO feed_counters VALUES ($id,-1,19)")
		logs.hold(HeldFeedRow("held", "untouched"))
		suspend fun add(space: Int) = logs.insert(TrackLogEntity(mangaId = id, chapters = "same",
			chapterIds = "41", createdAt = 1L, isUnread = true, space = space))
		val unknown = add(-1)
		val normal = add(0)
		val hidden = add(1)
		val normalKey = checkNotNull(logs.findById(normal)).eventId
		val hiddenKey = checkNotNull(logs.findById(hidden)).eventId
		val privateAction = FeedAction.privateFeed(db) { true }
		val both = setOf(unknown, normal, hidden)
		suspend fun guard(space: Int, block: suspend () -> Unit) {
			val guards = mutableListOf<String>()
			fun reject(table: String, op: String, condition: String) {
				val name = "feed_protect_${guards.size}"
				sql.execSQL("CREATE TEMP TRIGGER $name BEFORE $op ON $table WHEN $condition " +
					"BEGIN SELECT RAISE(ABORT, 'protected $table write'); END")
				guards += name
			}
			try {
				for (op in listOf("INSERT", "UPDATE", "DELETE")) {
					val row = if (op == "INSERT") "NEW" else "OLD"
					for (table in listOf("track_logs", "feed_counters")) reject(table, op, "$row.space != $space")
					reject("feed_quarantine", op, "1")
					if (space == 1) reject("feed_deletions", op, "1")
				}
				if (space == 1) reject("tracks", "UPDATE OF chapters_new", "1")
				block()
			} finally {
				for (name in guards) sql.execSQL("DROP TRIGGER temp.$name")
			}
		}
		guard(1) {
			val undo = checkNotNull(feedRepository.removeLogs(both, privateAction))
			assertNull(logs.findById(hidden))
			undo.reverse()
			assertEquals(hiddenKey, logs.findById(hidden)?.eventId)
			checkNotNull(feedRepository.markLogsRead(both, privateAction)).reverse()
			feedRepository.clearFeed(privateAction, clearCounters = false)
			assertEquals(7, tracks.findNewChapters(id, 1))
			assertNull(logs.findById(hidden))
			feedRepository.clearFeed(privateAction, clearCounters = true)
		}
		assertEquals(0, tracks.findNewChapters(id, 1))
		assertEquals(3, tracks.find(id)?.newChapters)
		assertTrue(logs.deletions().isEmpty())
		val other = add(1)
		tracks.setCounter(id, 7, 1)
		guard(0) {
			feedRepository.clearUpdates(listOf(id), FavouriteSpace.NORMAL)
			assertFalse(checkNotNull(logs.findById(normal)).isUnread)
			assertEquals(0, tracks.findNewChapters(id, 0))
			tracks.setCounter(id, 3, 0)
			assertEquals(1, feedRepository.getNormalLogsCount())
			feedRepository.clearFeed(FeedAction.Normal, clearCounters = false)
			assertEquals(3, tracks.find(id)?.newChapters)
			assertEquals(0, feedRepository.getNormalLogsCount())
			feedRepository.clearFeed(FeedAction.Normal, clearCounters = true)
		}
		assertEquals(0, tracks.find(id)?.newChapters)
		assertEquals(0, tracks.findNewChapters(id, 0))
		assertEquals(7, tracks.findNewChapters(id, 1))
		assertEquals(listOf(normalKey), logs.deletions())
		assertEquals(listOf(unknown, other), logs.findAllForManga(id).map { it.id })
		assertTrue(logs.findAllForManga(id).all { it.isUnread })
		assertFalse(logs.trim(1, 0))
		sql.query("SELECT count, payload FROM feed_counters, feed_quarantine WHERE space=-1").use {
			assertTrue(it.moveToFirst()); assertEquals(19, it.getInt(0)); assertEquals("untouched", it.getString(1))
		}
	}

	@Test fun expiredOrChangedPrivateFeedCannotClearOrUndo() = runBlocking {
		val title = remote(810_098L)
		favourite(title, FavouriteSpace.PRIVATE)
		val logs = db.getTrackLogsDao()
		val tracks = db.getTracksDao()
		val id = logs.insert(TrackLogEntity(mangaId = title.id, chapters = "Private", createdAt = 1, isUnread = true, space = 1))
		tracks.initialize(TrackEntity.create(title.id))
		tracks.setCounter(title.id, 2, 1)
		val session = withContext(Dispatchers.Main) { refreshSession.get() }
		val initial = session.isUnlocked.value
		suspend fun denied(block: suspend () -> Unit) {
			assertTrue(runCatching { block() }.exceptionOrNull() is CancellationException)
		}
		try {
			session.unlock()
			val stale = feedRepository.privateFeedAction(session.Access())
			session.lock()
			denied { feedRepository.clearFeed(stale, true) }
			session.unlock()
			denied { feedRepository.removeLogs(setOf(id), stale) }
			denied { feedRepository.markLogsRead(setOf(id), stale) }
			val sql = db.openHelper.writableDatabase
			val revoked = FeedAction.privateFeed(db) {
				sql.query("SELECT id FROM track_logs WHERE id=$id").use { it.moveToFirst() }
			}
			denied { feedRepository.clearFeed(revoked, true) }
			assertEquals(2, tracks.findNewChapters(title.id, 1))
			assertTrue(checkNotNull(logs.findById(id)).isUnread)
			val current = feedRepository.privateFeedAction(session.Access())
			val read = checkNotNull(feedRepository.markLogsRead(setOf(id), current))
			session.lock()
			session.unlock()
			denied { read.reverse() }
			assertFalse(checkNotNull(logs.findById(id)).isUnread)
			val changed = feedRepository.privateFeedAction(session.Access())
			val remove = checkNotNull(feedRepository.removeLogs(setOf(id), changed))
			db.getPrivateFavouritesDao().delete(title.id)
			denied { remove.reverse() }
			denied { feedRepository.clearFeed(changed, true) }
			assertNull(logs.findById(id))
			assertTrue(logs.deletions().isEmpty())
		} finally {
			if (!initial) session.lock()
		}
	}

	@Test fun missingLocalCleanupPreservesFeedParents() = runBlocking {
		val manga = db.getMangaDao()
		val sql = db.openHelper.writableDatabase
		for (id in 810101L..810105L) {
			val uri = android.net.Uri.fromFile(File(root, "missing-$id")).toString()
			manga.upsert(remote(id).toEntity().copy(source = LocalMangaSource.name, url = uri))
		}
		val logs = db.getTrackLogsDao()
		for (space in listOf(-1, 1)) logs.insert(TrackLogEntity(
			mangaId = 810101L, chapters = "protected", createdAt = 1, isUnread = true, space = space,
		))
		sql.execSQL("INSERT INTO feed_counters VALUES (810102,-1,29)")
		db.getTracksDao().setCounter(810103L, 5, 1)
		db.getTracksDao().initialize(TrackEntity.create(810105L))
		sql.execSQL("UPDATE tracks SET feed_space=1 WHERE manga_id=810105")
		feedRepository.gcNormal()
		data.cleanupLocalManga()
		data.cleanupDatabase()
		assertEquals(listOf(-1, 1), logs.findAllForManga(810101L).map { it.space })
		assertNotNull(manga.find(810102L))
		assertEquals(5, db.getTracksDao().findNewChapters(810103L, 1))
		assertNull(manga.find(810104L))
		assertEquals(1, db.getTracksDao().find(810105L)?.feedSpace)
		assertTrue(logs.deletions().isEmpty())
	}

	@Test fun categoryChapterUpdatesPublishOnlyToTheRequestedSpace() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val vault = FavouriteSpace.PRIVATE
		val title = remote(810_095L)
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
			putBoolean(AppSettings.KEY_TRACKER_ENABLED, true)
			putStringSet(AppSettings.KEY_TRACK_SOURCES, setOf(AppSettings.TRACK_FAVOURITES))
			putStringSet(AppSettings.KEY_TRACKER_SMART_UPDATE, emptySet())
		}
		favourite(title, vault)
		val privateId = repository.getCategoriesIds(title.id, vault).single()
		val normalId = repository.createCategory("Shared", ListSortOrder.NEWEST, true, true, true, normal).id
		val first = title.chapters!!.single()
		val second = first.copy(id = first.id + 1, number = 2f, title = "Chapter 2", url = "/refresh/2")
		val third = first.copy(id = first.id + 2, number = 3f, title = "Chapter 3", url = "/refresh/3")
		val fourth = first.copy(id = first.id + 3, number = 4f, title = "Chapter 4", url = "/refresh/4")
		val privateUpdate = title.copy(chapters = listOf(first, second))
		val normalUpdate = title.copy(chapters = listOf(first, second, third))
		val next = title.copy(chapters = listOf(first, second, third, fourth))
		val scheduled = mutableListOf<DownloadTask>()
		suspend fun check(space: FavouriteSpace, response: Manga, during: suspend () -> Unit = {}) =
			refreshTitles.checkTitle(title, space, if (space == normal) normalId else privateId, { true },
				fetch = { during(); response }, enqueue = { _, task -> scheduled.add(task) })
		suspend fun feed(space: FavouriteSpace) = feedRepository.observeTrackingLog(10, emptySet(), space).first()
			.map { mapper.toFeedItem(it) }
		suspend fun assertBadge(space: FavouriteSpace, expected: Int) {
			assertEquals(expected, feedRepository.getNewChaptersCount(title.id, space))
			if (space == normal) {
				// MainViewModel's navigation badge counts unread Normal events.
				assertEquals(expected, feedRepository.observeUnreadUpdatesCount().first())
			} else {
				assertEquals(expected, (mapper.toListModel(title, ListMode.GRID, space = space) as MangaGridModel).counter)
			}
		}
		// Reject actual writes, including an upsert of the other counter with its previous value.
		suspend fun protect(space: FavouriteSpace, block: suspend () -> Unit) {
			val sql = db.openHelper.writableDatabase
			val operations = listOf("INSERT", "UPDATE", "DELETE")
			val tables = listOf("feed_counters", "track_logs")
			try {
				if (space == normal) sql.execSQL("CREATE TEMP TRIGGER guard_projection BEFORE UPDATE OF chapters_new ON tracks " +
					"WHEN NEW.manga_id=${title.id} BEGIN SELECT RAISE(ABORT, 'Normal projection write'); END")
				for (table in tables) for (op in operations) {
					val row = if (op == "DELETE") "OLD" else "NEW"
					sql.execSQL("CREATE TEMP TRIGGER guard_${table}_$op BEFORE $op ON $table " +
						"WHEN $row.manga_id=${title.id} AND $row.space=${space.dbValue} " +
						"BEGIN SELECT RAISE(ABORT, 'cross-space $table write'); END")
				}
				block()
			} finally {
				sql.execSQL("DROP TRIGGER IF EXISTS temp.guard_projection")
				for (table in tables) for (op in operations) sql.execSQL("DROP TRIGGER IF EXISTS temp.guard_${table}_$op")
			}
		}
		protect(normal) {
			assertEquals(RefreshResult.UPDATED, check(vault, privateUpdate))
			assertEquals(RefreshResult.CHECKED, check(vault, privateUpdate))
		}
		assertBadge(vault, 1)
		assertTrue(feed(normal).isEmpty())
		repository.updateCategoryMemberships(listOf(privateUpdate), mapOf(normalId to true), normal)
		assertBadge(normal, 0)
		assertTrue(feed(normal).isEmpty())
		assertTrue(scheduled.isEmpty())
		var unlocked = true
		protect(normal) {
			assertEquals(RefreshResult.SKIPPED, refreshTitles.checkTitle(title, vault, privateId, { unlocked },
				fetch = { unlocked = false; normalUpdate }, enqueue = { _, _ -> fail("Revoked access") }))
		}
		assertFalse(unlocked)
		// Revoke only after the second Private event becomes visible to the transaction's writer.
		val sql = db.openHelper.writableDatabase
		protect(normal) {
			val publication = runCatching {
				refreshTitles.checkTitle(title, vault, privateId, authorized = {
					sql.query("SELECT COUNT(*) FROM track_logs WHERE manga_id=${title.id} AND space=${vault.dbValue}")
						.use { it.moveToFirst() && it.getInt(0) == 1 }
				}, fetch = { normalUpdate }, enqueue = { _, _ -> fail("Rolled back update") })
			}
			assertTrue(publication.exceptionOrNull() is CancellationException)
		}
		assertEquals(second.id, feed(vault).single().chapters.single().id)
		assertEquals(second.id, data.findMangaById(title.id, withChapters = true)?.chapters?.last()?.id)
		assertBadge(normal, 0)
		assertBadge(vault, 1)
		// A response after the title leaves the selected category cannot switch to the other space.
		for ((space, category) in listOf(normal to normalId, vault to privateId)) {
			assertEquals(RefreshResult.SKIPPED, check(space, normalUpdate) {
				repository.updateCategoryMemberships(listOf(privateUpdate), mapOf(category to false), space)
			})
			repository.updateCategoryMemberships(listOf(privateUpdate), mapOf(category to true), space)
			val job = launch { check(space, normalUpdate) { currentCoroutineContext().cancel() } }
			job.join()
			assertTrue(job.isCancelled)
			assertBadge(normal, 0)
			assertBadge(vault, 1)
			assertTrue(feed(normal).isEmpty())
			assertEquals(second.id, feed(vault).single().chapters.single().id)
			assertTrue(scheduled.isEmpty())
		}
		assertEquals(second.id, data.findMangaById(title.id, withChapters = true)?.chapters?.last()?.id)
		protect(vault) { assertEquals(RefreshResult.UPDATED, check(normal, normalUpdate)) }
		assertBadge(normal, 1)
		assertBadge(vault, 1)
		protect(normal) { assertEquals(RefreshResult.UPDATED, check(vault, next)) }
		assertBadge(normal, 1)
		assertBadge(vault, 2)
		val task = scheduled.single()
		assertEquals(normal, task.favouriteSpace)
		assertEquals(root, task.destination)
		assertEquals(listOf(third.id), task.chaptersIds?.toList())
		val normalEvent = feed(normal).single()
		assertEquals(third.id, normalEvent.chapters.single().id)
		val privateEvents = feed(vault)
		assertEquals(setOf(second.id, fourth.id), privateEvents.map { it.chapters.single().id }.toSet())
		val privateIds = privateEvents.map { it.id }.toSet()
		val privateAction = FeedAction.privateFeed(db) { true }
		assertNull(feedRepository.markLogsRead(privateIds, FeedAction.Normal))
		assertNull(feedRepository.markLogsRead(setOf(normalEvent.id), privateAction))
		protect(normal) {
			val undo = checkNotNull(feedRepository.markLogsRead(privateIds, privateAction))
			assertTrue(feed(vault).none { it.isUnread })
			assertTrue(feed(normal).single().isUnread)
			assertBadge(normal, 1)
			assertBadge(vault, 0)
			undo.reverse()
		}
		assertBadge(vault, 2)
		protect(vault) {
			val undo = checkNotNull(feedRepository.markLogsRead(setOf(normalEvent.id), FeedAction.Normal))
			assertFalse(feed(normal).single().isUnread)
			assertTrue(feed(vault).all { it.isUnread })
			assertBadge(normal, 0)
			assertBadge(vault, 2)
			undo.reverse()
		}
		assertTrue(feed(normal).single().isUnread)
		assertBadge(normal, 1)
		assertBadge(vault, 2)

		// One cursor, two successive owners. A cursor from the other space must not hide an icon.
		val history = db.getHistoryDao()
		history.insert(HistoryEntity(title.id, 1, 2, third.id, 0, 0f, .75f, 0, 4, normal.dbValue))
		suspend fun icon(space: FavouriteSpace, chapter: Long, expected: Boolean) {
			val item = feed(space).single { it.chapters.single().id == chapter }
			assertEquals(expected, item.isNew)
			assertEquals(expected, item.chapters.single().isNew)
			assertEquals(expected, item.showsNewIcon(item.chapters.single()))
			assertEquals(if (expected) R.drawable.ic_new else R.drawable.ic_eye_off, item.statusIcon)
		}
		icon(normal, third.id, false)
		icon(vault, second.id, true)
		history.updateSpace(title.id, vault.dbValue)
		history.update(checkNotNull(history.find(title.id)).copy(chapterId = fourth.id, percent = 1f))
		icon(normal, third.id, true)
		icon(vault, second.id, false)
		icon(vault, fourth.id, false)
		assertEquals(2, feedRepository.observeUnreadUpdatesCount(vault).first())
		val selection = checkNotNull(feedRepository.manualSelection(title.id))
		val notice = MangaUpdates.Success(normalUpdate, third.branch, listOf(third), true, selection)
		val foreign = notice.copy(newChapters = listOf(second))
		assertTrue(feedRepository.canPublish(notice))
		assertFalse(feedRepository.canPublish(foreign))
		val preview = checkNotNull(notices.createNotification(notice))
		assertEquals(title.title, preview.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
		assertNull(notices.createNotification(foreign))
		assertNull(notices.createGroupNotification(feedRepository.publishable(listOf(notice to preview, foreign to preview))))
		val rowId = normalEvent.id
		sql.execSQL("UPDATE track_logs SET space=-1 WHERE id=$rowId")
		assertNull(notices.createNotification(notice))
		autoDownload(notice, { _, _ -> fail("Unknown event scheduled") })
		assertEquals(0, feedRepository.observeUnreadUpdatesCount(normal).first())
		sql.execSQL("UPDATE track_logs SET space=0 WHERE id=$rowId")
		assertEquals(listOf("visible"), feedRepository.publishable(listOf(notice to "visible", foreign to "hidden")))
		autoDownload(foreign, { _, _ -> fail("Private event scheduled") })
		autoDownload(notice, { _, _ -> fail("Revoked before enqueue") }) {
			db.getFavouriteCategoriesDao().updateNewChaptersDownload(normalId, false)
			true
		}
		assertFalse(feedRepository.canPublish(notice))
		db.getFavouriteCategoriesDao().updateNewChaptersDownload(normalId, true)
		assertEquals(1, feedRepository.observeUpdatedManga(10, emptySet()).first().single().newChapters)
		val newOnly = setOf(ListFilterOption.Macro.NEW_CHAPTERS)
		assertTrue(history.observeAllPrivate(ListSortOrder.NEW_CHAPTERS, newOnly, 10).first().isNotEmpty())
		assertTrue(db.getPrivateFavouritesDao().findVisibleMemberships(newOnly).isNotEmpty())
		assertTrue(db.getFavouritesDao().findVisibleMemberships(newOnly).isNotEmpty())
		assertEquals(normalId, repository.getMostUpdatedCategories(4, normal).single().id)
		db.getFavouriteCategoriesDao().updateTracking(privateId, true)
		assertEquals(privateId, repository.getMostUpdatedCategories(4, vault).single().id)
		db.getFavouriteCategoriesDao().updateTracking(privateId, false)

		val session = withContext(Dispatchers.Main) { refreshSession.get() }
		val wasUnlocked = session.isUnlocked.value
		try {
			session.unlock()
			val privateRequest = checkNotNull(feedChecks.detailsRequest(title.id, vault))
			session.lock()
			session.unlock()
			val fifth = first.copy(id = first.id + 4, title = "Chapter 5", url = "/refresh/5", number = 5f)
			val more = next.copy(chapters = next.chapters.orEmpty() + fifth)
			protect(normal) { feedChecks(more, privateRequest) }
			assertBadge(vault, 2)
			protect(normal) { feedChecks(more, checkNotNull(feedChecks.detailsRequest(title.id, vault))) }
			assertBadge(vault, 3)
			val sixth = fifth.copy(id = first.id + 5, title = "Chapter 6", url = "/refresh/6", number = 6f)
			val all = more.copy(chapters = more.chapters.orEmpty() + sixth)
			val stale = checkNotNull(feedChecks.detailsRequest(title.id, normal))
			repository.updateCategoryMemberships(listOf(next), mapOf(normalId to false), normal)
			feedChecks(all, stale)
			assertEquals(fifth.id, db.getTracksDao().find(title.id)?.lastChapterId)
			repository.updateCategoryMemberships(listOf(next), mapOf(normalId to true), normal)
			protect(vault) { feedChecks(all, checkNotNull(feedChecks.detailsRequest(title.id, normal))) }
			assertBadge(normal, 2)

			data.storeManga(all, replaceExisting = true)
			val logs = db.getTrackLogsDao()
			for (bad in listOf("", "bad", "${sixth.id}\nbad", "0", "9999999")) {
				logs.insert(org.koitharu.kotatsu.tracker.data.TrackLogEntity(
					mangaId = title.id, chapters = "bad", chapterIds = bad, createdAt = 1, isUnread = true, space = 0,
				))
			}
			protect(vault) {
				feedHistory.addOrUpdate(all, sixth.id, 1, 0, 1f, force = true, space = normal)
			}
			assertEquals(5, logs.findUnreadIds(title.id, 0).size)
			assertTrue(feedRepository.getNewChaptersCount(title.id, normal) > 0)
			assertBadge(vault, 3)
			protect(normal) {
				feedHistory.addOrUpdate(all, sixth.id, 1, 0, 1f, force = true, space = vault)
			}
			assertEquals(0, logs.findUnreadIds(title.id, 1).size)
			assertBadge(vault, 0)
			assertEquals(5, logs.findUnreadIds(title.id, 0).size)
			assertTrue(history.observeAllPrivate(ListSortOrder.NEW_CHAPTERS, newOnly, 10).first().isEmpty())
			assertTrue(db.getPrivateFavouritesDao().findVisibleMemberships(newOnly).isEmpty())
			assertTrue(db.getFavouritesDao().findVisibleMemberships(newOnly).isNotEmpty())
			// A queued Private-only check must keep its original session through a lock and re-unlock.
			org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation.setDisabled(db, true)
			try {
				val categories = db.getFavouriteCategoriesDao()
				categories.updateTracking(normalId, false)
				categories.updateNewChaptersDownload(normalId, false)
				categories.updateTracking(privateId, true)
				val queued = feedRepository.getTracks(0, 10, manual = false).single()
				assertEquals(vault, queued.selection?.space)
				val seventh = sixth.copy(id = first.id + 6, title = "Chapter 7", url = "/refresh/7", number = 7f)
				val response = queued.copy(manga = all.copy(chapters = all.chapters.orEmpty() + seventh))
				val expired = feedChecks.access(vault)
				session.lock()
				session.unlock()
				assertTrue(feedChecks(response, expired) is MangaUpdates.Failure)
				assertBadge(vault, 0)
				protect(normal) {
					val result = feedChecks(response, feedChecks.access(vault))
					assertFalse(feedRepository.canPublish(result))
					feedChecks(response, feedChecks.access(vault))
				}
				assertBadge(vault, 1)
				assertEquals(1, logs.findUnreadIds(title.id, 1).size)
			} finally {
				org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation.setDisabled(db, false)
			}
		} finally {
			if (!wasUnlocked) session.lock()
		}
	}

	@Test fun categoryPresenceIsScopedAndBalancedRechecksChangedFiles() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val vault = FavouriteSpace.PRIVATE
		val title = remote(810_181L)
		val hidden = remote(810_182L)
		favourite(title)
		favourite(title, vault)
		favourite(hidden, vault)
		val copy = download(root, title)
		val folder = copy.file
		val chapter = folder.listFiles()!!.single { it.extension == "cbz" }
		val bytes = chapter.readBytes()
		val category = repository.getCategoriesIds(title.id).single()
		val dao = db.getExhentaiPresenceDao()
		suspend fun scan(mode: DownloadScanMode, space: FavouriteSpace = normal): RefreshCounts {
			var result = RefreshCounts(0)
			val selection = if (space == normal) category else repository.getCategoriesIds(title.id, space).single()
			refreshTitles.run(setOf(title.id), space, selection, RefreshMode.DOWNLOADS, { true }, scanMode = mode) { result = it }
			assertEquals(0, result.failed)
			assertEquals(100, result.percent)
			return result
		}
		assertEquals(setOf(title.id), refreshTitles.normalLibraryIds())
		assertEquals(1, scan(DownloadScanMode.FAST).updated)
		assertEquals(setOf(title.id), classifier.getKnownDownloadedIds(normal, listOf(title.id)))
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(normal.dbValue, title.id))
		assertTrue(dao.findForSpace(vault.categoryPresence).isEmpty())
		assertEquals(0, scan(DownloadScanMode.BALANCED).unverifiedFiles)
		val stamp = chapter.lastModified()
		chapter.writeBytes(byteArrayOf(1))
		check(chapter.setLastModified(stamp))
		assertEquals(0, scan(DownloadScanMode.BALANCED).unverifiedFiles)
		check(chapter.setLastModified(stamp + 10_000))
		assertEquals(1, scan(DownloadScanMode.BALANCED).unverifiedFiles)
		val numbered = File(folder.parentFile, "${folder.name}_1").apply { check(mkdir()) }
		val extra = File(numbered, "extra.cbz").apply { writeBytes(byteArrayOf(2)) }
		assertEquals(2, scan(DownloadScanMode.BALANCED).unverifiedFiles)
		assertEquals(2, dao.findForSpace(normal.categoryPresence).size)
		assertEquals(setOf(title.id), classifier.getKnownDownloadedIds(normal, listOf(title.id)))
		assertEquals(0, scan(DownloadScanMode.FAST, vault).updated)
		assertTrue(dao.findForSpace(vault.categoryPresence).isEmpty())
		destinations.setRoot(vault, root)
		assertEquals(1, scan(DownloadScanMode.FAST, vault).updated)
		assertEquals(setOf(title.id), classifier.getKnownDownloadedIds(vault, listOf(title.id)))
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(vault.dbValue, title.id))
		assertArrayEquals(byteArrayOf(2), extra.readBytes())
		check(extra.delete())
		chapter.writeBytes(bytes)
		check(chapter.setLastModified(stamp + 20_000))
		assertEquals(0, scan(DownloadScanMode.BALANCED).unverifiedFiles)
		assertEquals(1, dao.findForSpace(normal.categoryPresence).size)
		assertEquals(2, dao.findForSpace(vault.categoryPresence).size)
		assertArrayEquals(bytes, chapter.readBytes())
	}

	@Test fun reindexNormalCancelsBetweenTitlesAndNeverVisitsPrivate() = runBlocking {
		val one = remote(810_183L)
		val two = remote(810_184L)
		val hidden = remote(810_185L)
		favourite(one)
		favourite(two)
		favourite(hidden, FavouriteSpace.PRIVATE)
		download(root, one)
		download(root, two)
		download(privateRoot, hidden)
		val normal = FavouriteSpace.NORMAL
		val dao = db.getExhentaiPresenceDao()
		val job = launch {
			refreshTitles.run(linkedSetOf(one.id, two.id), normal, null, RefreshMode.DOWNLOADS,
				{ true }, scanMode = DownloadScanMode.FAST) { if (it.done == 1) cancel() }
		}
		job.join()
		assertTrue(job.isCancelled)
		assertEquals(one.id, dao.findForSpace(normal.categoryPresence).single().mangaId)
		val model = withContext(Dispatchers.Main) {
			org.koitharu.kotatsu.favourites.ui.container.CategoryRefreshViewModel(
				context, dagger.Lazy { refreshTitles }, refreshSession.get(),
			).also { it.reindexNormal() }
		}
		val end = withTimeout(10_000) { model.status.first { it?.terminalMessage != null } }
		assertEquals(RefreshCounts(2, checked = 1, updated = 1), end?.counts)
		assertEquals(setOf(one.id, two.id), dao.findForSpace(normal.categoryPresence).map { it.mangaId }.toSet())
		assertTrue(dao.findForSpace(FavouriteSpace.PRIVATE.categoryPresence).isEmpty())
	}

	@Test fun categoryScanReconnectsLegacyFolderWithoutTouchingOtherTitlesOrSpaces() = runBlocking {
		val selected = remote(810_081L)
		val other = remote(810_082L)
		val hidden = remote(810_083L)
		favourite(selected)
		favourite(other)
		favourite(hidden, FavouriteSpace.PRIVATE)
		val current = download(root, selected)
		val legacy = File(File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME), current.file.name)
		assertEquals(legacy, current.file)
		download(root, other)
		download(privateRoot, hidden)
		fun snapshot() = listOf(root, privateRoot).flatMap { it.walkTopDown().filter(File::isFile).toList() }
			.associate { it.path to (it.lastModified() to it.readBytes().toList()) }
		val before = snapshot()
		val ids = listOf(selected.id, other.id, hidden.id)
		var summary = RefreshCounts(0)
		val category = repository.getCategoriesIds(selected.id).single()
		refreshTitles.run(ids.toSet(), FavouriteSpace.NORMAL, category, RefreshMode.DOWNLOADS, { true }, scanMode = DownloadScanMode.THOROUGH) { summary = it }
		assertEquals(RefreshCounts(3, updated = 1, skipped = 2), summary)
		assertEquals(setOf(selected.id), classifier.getDownloadedIds(FavouriteSpace.NORMAL, ids))
		assertTrue(classifier.getDownloadedIds(FavouriteSpace.PRIVATE, ids).isEmpty())
		val privateCategory = repository.getCategoriesIds(hidden.id, FavouriteSpace.PRIVATE).single()
		// The folder matches, but the session expires between parsing and the ownership write.
		val directory = MaintenanceDirectoryIndex(File(privateRoot, LocalMangaOutput.DOWNLOADS_DIR_NAME))
		var checkedAtWrite = false
		assertEquals(RefreshResult.SKIPPED, reconciler.scanTitle(hidden.id, FavouriteSpace.PRIVATE, directory) {
			checkedAtWrite = true
			false
		})
		assertTrue(checkedAtWrite)
		assertNull(db.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.PRIVATE.dbValue, hidden.id))
		refreshTitles.run(ids.toSet(), FavouriteSpace.PRIVATE, privateCategory, RefreshMode.DOWNLOADS, { false }) { summary = it }
		assertEquals(RefreshCounts(3, skipped = 3), summary)
		assertTrue(classifier.getDownloadedIds(FavouriteSpace.PRIVATE, ids).isEmpty())
		refreshTitles.run(ids.toSet(), FavouriteSpace.PRIVATE, privateCategory, RefreshMode.DOWNLOADS, { true }, scanMode = DownloadScanMode.THOROUGH) { summary = it }
		assertEquals(RefreshCounts(3, updated = 1, skipped = 2), summary)
		assertEquals(setOf(hidden.id), classifier.getDownloadedIds(FavouriteSpace.PRIVATE, ids))
		assertEquals(setOf(selected.id), favouritesViewModel(DOWNLOADED_FAVOURITES_CATEGORY_ID).categoryRefreshIds())
		assertEquals(setOf(hidden.id), favouritesViewModel(DOWNLOADED_FAVOURITES_CATEGORY_ID, FavouriteSpace.PRIVATE).categoryRefreshIds())
		assertEquals(before, snapshot())
	}

	@Test fun legacyRepairRequiresChapterEvidenceAndPreservesSpaceOwnership() = runBlocking {
		val normal = remote(810_013L)
		val privateManga = remote(810_014L)
		favourite(normal)
		favourite(privateManga, FavouriteSpace.PRIVATE)
		val normalCopy = download(root, normal)
		val privateCopy = download(privateRoot, privateManga)
		// A persisted path can be lexically different from its canonical reconnect alias.
		val parent = checkNotNull(normalCopy.file.parentFile)
		index.put(normalCopy.copy(file = File(parent, "../${parent.name}/${normalCopy.file.name}")))
		index.put(privateCopy)
		assertEquals(setOf(normal.title, privateManga.title), index.getPersistedSnapshot().map { it.manga.title }.toSet())
		assertEquals(normal.chapters, data.findMangaById(normal.id, withChapters = true)?.chapters)
		assertEquals(privateManga.chapters, data.findMangaById(privateManga.id, withChapters = true)?.chapters)
		val titleOnly = normal.copy(id = 810_015L, chapters = emptyList())
		favourite(titleOnly)
		assertTrue(classifier.getDownloadedIds(FavouriteSpace.NORMAL, listOf(normal.id)).isEmpty())
		val indexJob = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { events.collect(index) }
		val ownershipJob = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) { events.collect(ownership) }
		try {
			reconciler.reconcileOnce()
			assertEquals(setOf(normal.id), classifier.getDownloadedIds(FavouriteSpace.NORMAL, listOf(normal.id, privateManga.id, titleOnly.id)))
			assertEquals(setOf(privateManga.id), classifier.getDownloadedIds(FavouriteSpace.PRIVATE, listOf(normal.id, privateManga.id)))
			assertFalse(titleOnly.id in index)
			assertEquals(normal.source.name, data.findMangaById(normal.id, withChapters = false)?.source?.name)
			assertTrue(normalCopy.file.exists() && privateCopy.file.exists())
		} finally {
			indexJob.cancel(); ownershipJob.cancel()
		}
	}

	@Test fun unchangedIconsNeverHideOrReloadDuringRebind() {
		instrumentation.runOnMainSync {
			val icons = IconsView(context)
			val download = CountingImageView(context)
			val check = CountingImageView(context)
			icons.addView(download); icons.addView(check)
			icons.clearIcons(); icons.addIcon(R.drawable.ic_storage); icons.addIcon(R.drawable.ic_check)
			assertEquals(2, icons.iconsCount)
			val drawable = download.drawable
			download.visibilityWrites = 0; download.resourceWrites = 0
			check.visibilityWrites = 0; check.resourceWrites = 0
			repeat(4) {
				icons.clearIcons()
				assertEquals(View.VISIBLE, download.visibility)
				icons.addIcon(R.drawable.ic_storage); icons.addIcon(R.drawable.ic_check)
				assertEquals(2, icons.iconsCount)
			}
			assertSame(drawable, download.drawable)
			assertEquals(0, download.visibilityWrites + check.visibilityWrites)
			assertEquals(0, download.resourceWrites + check.resourceWrites)
			icons.clearIcons(); icons.addIcon(R.drawable.ic_storage)
			assertEquals(1, icons.iconsCount)
			assertEquals(View.VISIBLE, download.visibility)
			assertEquals(View.GONE, check.visibility)
			assertEquals(0, download.visibilityWrites)
			icons.clearIcons(); assertEquals(0, icons.iconsCount)
			assertEquals(View.GONE, download.visibility)
			val custom = ColorDrawable(0xff123456.toInt())
			icons.clearIcons(); icons.addIcon(custom); assertEquals(1, icons.iconsCount)
			icons.clearIcons(); icons.addIcon(R.drawable.ic_storage); assertEquals(1, icons.iconsCount)
			assertNotSame(custom, download.drawable)
		}
	}

	@Test fun downloadedShelfUsesOwnedTitlesBeforePagingAndSelection() = runBlocking {
		val neverFavourited = remote(810_024L)
		val keptFile = remote(810_025L)
		val hidden = remote(810_026L)
		val active = remote(810_027L)
		val privateTitle = remote(810_028L)
		favourite(keptFile)
		favourite(active)
		favourite(privateTitle, FavouriteSpace.PRIVATE)
		favourite(remote(810_029L))
		val hiddenCategory = repository.createCategory("Hidden", ListSortOrder.NEWEST, false, false, false)
		repository.updateCategoryMemberships(listOf(hidden), mapOf(hiddenCategory.id to true), FavouriteSpace.NORMAL)
		data.storeManga(neverFavourited, replaceExisting = true)

		val owned = listOf(neverFavourited, keptFile, hidden, active)
		val copies = owned.associate { it.id to download(root, it) }
		db.getFavouriteDownloadIndexDao().upsert(copies.map { (id, copy) ->
			FavouriteDownloadIndexEntity(id, FavouriteSpace.NORMAL.dbValue, copy.file.canonicalPath)
		} + FavouriteDownloadIndexEntity(
			privateTitle.id, FavouriteSpace.PRIVATE.dbValue, download(privateRoot, privateTitle).file.canonicalPath,
		))
		repository.removeFromFavourites(setOf(keptFile.id))
		assertTrue(copies.getValue(keptFile.id).file.exists())
		assertTrue(repository.getCategoriesIds(keptFile.id).isEmpty())

		val expected = owned.map { it.id }.toSet()
		assertEquals(expected, repository.getDownloadedEntries().map { it.mangaId }.toSet())
		assertEquals(
			listOf(neverFavourited.id, keptFile.id),
			repository.observeDownloaded(ListSortOrder.ALPHABETIC, emptySet(), limit = 2).first().map { it.id },
		)
		assertEquals(listOf(privateTitle.id), repository.getDownloadedEntries(FavouriteSpace.PRIVATE).map { it.mangaId })
		val vm = favouritesViewModel(DOWNLOADED_FAVOURITES_CATEGORY_ID)
		vm.awaitContent("all indexed Normal downloads") { cards ->
			cards.filterIsInstance<MangaGridModel>().map { it.id }.toSet() == expected
		}
		assertEquals(expected, vm.getAllSelectableIds())
		assertEquals(expected, vm.categoryRefreshIds())
		val outside = repository.createSet("Empty set", FavouriteSpace.NORMAL)
		setSelection.select(outside, FavouriteSpace.NORMAL, FavouriteContentType.MANGA)
		shelfNavigation.setDownloadedOrder(FavouriteSpace.NORMAL, ListSortOrder.ALPHABETIC_REVERSE)
		vm.awaitContent("Downloads still span sets after sorting") { cards ->
			cards.filterIsInstance<MangaGridModel>().map { it.id } == owned.map { it.id }.reversed()
		}
		assertEquals(expected, vm.getAllSelectableIds())
		try {
			FavouritesContainerFragment.searchQuery.value = keptFile.title
			vm.awaitContent("Downloaded search") { cards ->
				cards.filterIsInstance<MangaGridModel>().map { it.id } == listOf(keptFile.id)
			}
			assertEquals(setOf(keptFile.id), vm.getAllSelectableIds())
		} finally {
			FavouritesContainerFragment.searchQuery.value = ""
		}
	}

	@Test fun downloadedDateAddedSortIgnoresMetadataRefresh() = runBlocking {
		val older = remote(810_035L).copy(title = "Older favourite")
		val newer = remote(810_036L).copy(title = "Newer favourite")
		val withoutMembership = remote(810_037L).copy(title = "Alpha download")
		val removed = remote(810_038L).copy(title = "Beta download")
		val category = repository.createCategory("First", ListSortOrder.NEWEST, false, false, true)
		val anotherCategory = repository.createCategory("Second", ListSortOrder.NEWEST, false, false, true)
		val titles = listOf(older, newer, withoutMembership, removed)
		for (title in titles) data.storeManga(title, replaceExisting = true)
		db.getFavouritesDao().apply {
			upsert(FavouriteEntity(older.id, category.id, 0, false, 100L, 0L))
			upsert(FavouriteEntity(older.id, anotherCategory.id, 0, false, 300L, 0L))
			upsert(FavouriteEntity(newer.id, category.id, 0, false, 200L, 0L))
			upsert(FavouriteEntity(removed.id, category.id, 0, false, 400L, 500L))
		}
		db.getFavouriteDownloadIndexDao().upsert(titles.map { title ->
			FavouriteDownloadIndexEntity(title.id, FavouriteSpace.NORMAL.dbValue, download(root, title).file.canonicalPath)
		})

		suspend fun ordered(order: ListSortOrder, limit: Int = titles.size) =
			repository.observeDownloaded(order, emptySet(), limit).first().map { it.id }

		val newestFirst = listOf(newer.id, older.id, withoutMembership.id, removed.id)
		assertEquals(newestFirst, ordered(ListSortOrder.NEWEST))
		assertEquals(listOf(older.id, newer.id, withoutMembership.id, removed.id), ordered(ListSortOrder.OLDEST))

		data.storeManga(older, replaceExisting = true, detailsFetched = true)
		assertTrue(data.getDetailsUpdatedAt(older.id) > data.getDetailsUpdatedAt(newer.id))
		assertEquals(newestFirst, ordered(ListSortOrder.NEWEST))
		assertEquals(newestFirst.take(2), ordered(ListSortOrder.NEWEST, limit = 2))
	}

	@Test fun sharedDestinationShelfHonorsVaultMembershipWithoutTransferringOwnership() = runBlocking {
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) {
			remove(DownloadDestinationStore.KEY_PRIVATE_DOWNLOAD_ROOT)
		}
		val normalTitle = remote(810_031L)
		val privateTitle = remote(810_032L)
		val unownedTitle = remote(810_034L)
		favourite(privateTitle, FavouriteSpace.PRIVATE)
		data.storeManga(normalTitle, replaceExisting = true)
		data.storeManga(unownedTitle, replaceExisting = true)
		val normalCopy = download(root, normalTitle)
		val privateCopy = download(root, privateTitle)
		local.rememberDownloadedIdentity(unownedTitle, download(root, unownedTitle))
		db.getFavouriteDownloadIndexDao().upsert(listOf(
			FavouriteDownloadIndexEntity(normalTitle.id, FavouriteSpace.NORMAL.dbValue, normalCopy.file.canonicalPath),
			FavouriteDownloadIndexEntity(privateTitle.id, FavouriteSpace.PRIVATE.dbValue, privateCopy.file.canonicalPath),
		))

		assertEquals(listOf(normalTitle.id), repository.getDownloadedEntries().map { it.mangaId })
		assertEquals(listOf(privateTitle.id), repository.getDownloadedEntries(FavouriteSpace.PRIVATE).map { it.mangaId })
		val owners = db.getFavouriteDownloadIndexDao()
		owners.upsert(FavouriteDownloadIndexEntity(privateTitle.id, FavouriteSpace.NORMAL.dbValue, privateCopy.file.canonicalPath))
		assertEquals(listOf(normalTitle.id), repository.getDownloadedEntries().map { it.mangaId })
		assertEquals(listOf(privateTitle.id), repository.getDownloadedEntries(FavouriteSpace.PRIVATE).map { it.mangaId })
		assertEquals(2, owners.findEntriesByPath(privateCopy.file.canonicalPath).size)
		assertTrue(privateCopy.file.exists())
	}

	@Test fun detailsSearchUsesRequestedFiltersInBothDirectionsAndSpaces() = runBlocking {
		PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) { putBoolean(AppSettings.KEY_QUICK_FILTER, true) }
		IsolatedPreferencesContext(context).use { isolated ->
			val types = FavouriteContentTypeStore(isolated)
			types.awaitPrivateRestore()
			for (space in FavouriteSpace.entries) for (tab in FavouriteContentType.entries) {
				val requested = FavouriteContentType.entries.single { it != tab }
				val otherSpace = FavouriteSpace.entries.single { it != space }
				val otherSnapshot = quickFilters.state(otherSpace).value
				types.setSelectedType(tab, space)
				val state = quickFilters.state(space)
				quickFilters.clear(tab, space) // Remove the offline-only default, including in Private.
				val progress = ListFilterOption.ReadingProgress.COMPLETED
				val publication = ListFilterOption.State(MangaState.PAUSED)
				quickFilters.set(tab, ListFilterOption.Group.ONLY, true, space)
				quickFilters.set(requested, progress, true, space)
				val vm = favouritesViewModel(space = space, requested = requested, types = types)
				vm.awaitContent("Details $requested with $tab active in $space") { rows ->
					val filter = rows.filterIsInstance<QuickFilter>().singleOrNull()?.items
						?.mapNotNull { it.data as? ExtensionFilter }?.singleOrNull()
					filter?.readingProgress == progress && filter.group == null &&
						(rows.lastOrNull() as? EmptyState)?.reason == FavouriteEmptyReason.SEARCH
				}
				vm.setFilterOption(publication, true)
				vm.toggleFilterOption(ListFilterOption.Group.UNGROUPED)
				assertEquals(setOf(progress, publication, ListFilterOption.Group.UNGROUPED), state.value.filtersFor(requested))
				vm.clearFilter()
				assertTrue(state.value.filtersFor(requested).isEmpty())
				assertEquals(setOf(ListFilterOption.Group.ONLY), state.value.filtersFor(tab))
				assertEquals(tab, types.selectedType(space).value)
				assertEquals(otherSnapshot, quickFilters.state(otherSpace).value)
				instrumentation.runOnMainSync { viewModels.clear() }
				quickFilters.clear(tab, space)
			}
		}
	}

	@Test fun downloadsResetSourceProgressAndPublicationFromTheBoundButton() = runBlocking {
		val space = FavouriteSpace.NORMAL
		val type = FavouriteContentType.MANGA
		val query = FavouritesContainerFragment.queryFor(space)
		val before = query.value
		try {
			query.value = ""
			contentType.setShelfFilter(space, FavouriteShelfFilter.MANGA)
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
			settings.isMiyorareCustomBackgroundColorSync = false
			assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
			val vm = favouritesViewModel(DOWNLOADED_FAVOURITES_CATEGORY_ID)
			vm.awaitContent("Empty downloads") { (it.lastOrNull() as? EmptyState)?.reason == FavouriteEmptyReason.DOWNLOADS }
			val rescan = vm.content.value.last() as EmptyState
			assertEquals(R.string.favourites_downloaded_empty_message, rescan.textSecondary)
			assertEquals(R.string.favourites_rescan_downloads, rescan.actionStringRes)
			val book = remote(810_040L).copy(state = MangaState.ONGOING)
			data.storeManga(book, replaceExisting = true)
			val copy = download(root, book)
			db.getFavouriteDownloadIndexDao().upsert(FavouriteDownloadIndexEntity(book.id, space.dbValue, copy.file.canonicalPath))
			vm.awaitContent("Indexed download") { it.grid(book.id) != null }
			val listener = object : ListStateHolderListener {
				override fun onRetryClick(error: Throwable) = fail()
				override fun onEmptyActionClick() = fail("Expected the bound empty row")
				override fun onEmptyActionClick(item: EmptyState) = vm.onEmptyActionClick(item)
			}
			val fills = mutableSetOf<Int>()
			// The empty row contains a Hilt-injected CoilImageView. Use the same host as the cover tests.
			imageLoaderProvider.get()
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				settings.setMiyorareThemePreset(preset)
				ActivityScenario.launch(MangaUpdatesAuthActivity::class.java).use { scenario ->
					for (option in listOf(
						ListFilterOption.Source(MissingMangaSource("ABSENT_FIXTURE")),
						ListFilterOption.ReadingProgress.COMPLETED,
						ListFilterOption.State(MangaState.PAUSED),
					)) {
						vm.setFilterOption(option, true)
						vm.awaitContent("Filtered downloads: $option") { (it.lastOrNull() as? EmptyState)?.reason == FavouriteEmptyReason.FILTERED }
						val empty = vm.content.value.last() as EmptyState
						assertEquals(R.string.favorites_no_filter_matches, empty.textSecondary)
						scenario.onActivity { activity ->
							val adapter = ListDelegationAdapter(emptyStateListAD(listener, favouritesSpace = space))
							adapter.items = listOf(rescan)
							val holder = adapter.createViewHolder(FrameLayout(activity), adapter.getItemViewType(0))
							val button = holder.itemView.findViewById<MaterialButton>(R.id.button_retry)
							adapter.bindViewHolder(holder, 0)
							assertEquals(activity.getString(R.string.favourites_rescan_downloads), button.text.toString())
							adapter.items = listOf(empty)
							adapter.bindViewHolder(holder, 0)
							assertEquals(activity.getString(R.string.reset_filter), button.text.toString())
							val palette = checkNotNull(activity.miyorareViewPaletteFromPreferences())
							assertEquals(preset, palette.preset)
							if (preset == MiyorareThemePreset.CUSTOM) assertEquals(android.graphics.Color.RED, palette.customAccentIdentity)
							val fill = palette.favouritesControlFill(false)
							assertEquals(fill, button.backgroundTintList?.defaultColor)
							assertEquals(favouritesControlForeground(fill), button.currentTextColor)
							fills += fill
							assertTrue(button.performClick())
						}
						assertTrue(quickFilters.state(space).value.filtersFor(type).isEmpty())
						assertTrue(sources.state(space).value[type].isNullOrEmpty())
						vm.awaitContent("Reset $option") { it.grid(book.id) != null }
					}
				}
			}
			assertEquals(2, fills.size)
		} finally {
			query.value = before
			assertEquals(before, query.value)
		}
	}

	@Test fun groupChoiceIsIndependentForEachSpaceAndContentType() {
		val manga = FavouriteContentType.MANGA
		val novel = FavouriteContentType.NOVEL
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		val only = ListFilterOption.Group.ONLY
		val ungrouped = ListFilterOption.Group.UNGROUPED
		assertNotSame(FavouritesContainerFragment.queryFor(normal), FavouritesContainerFragment.queryFor(privateSpace))
		fun choice(space: FavouriteSpace, type: FavouriteContentType) =
			quickFilters.state(space).value.filtersFor(type).filterIsInstance<ListFilterOption.Group>()
		quickFilters.set(manga, only, true, normal)
		assertTrue(choice(privateSpace, manga).isEmpty())
		assertTrue(choice(normal, novel).isEmpty())
		quickFilters.set(novel, ungrouped, true, normal)
		quickFilters.set(manga, ungrouped, true, privateSpace)
		quickFilters.set(novel, only, true, privateSpace)
		assertEquals(listOf(only), choice(normal, manga))
		quickFilters.set(manga, ungrouped, true, normal)
		assertEquals(listOf(ungrouped), choice(normal, manga))
		quickFilters.clear(manga, normal)
		assertTrue(choice(normal, manga).isEmpty())
		assertEquals(listOf(ungrouped), choice(normal, novel))
		assertEquals(listOf(ungrouped), choice(privateSpace, manga))
		assertEquals(listOf(only), choice(privateSpace, novel))
	}

	@Test fun groupFilterScopesCardsSearchAndSelectAllToTheVisibleLibrary() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val type = FavouriteContentType.MANGA
		val first = repository.getSets(normal).first()
		val second = repository.createSet("Other set", normal)
		val a = repository.createCategory("A", ListSortOrder.NEWEST, false, false, true, normal, first.setId)
		val b = repository.createCategory("B", ListSortOrder.NEWEST, false, false, true, normal, second.setId)
		val p = repository.createCategory("Private", ListSortOrder.NEWEST, false, false, true, FavouriteSpace.PRIVATE)
		val books = (812_001L..812_006L).map { remote(it).copy(state = MangaState.ONGOING) }
		val categories = setOf(a.id, b.id)
		val oldNovels = contentType.novelCategoryIds.value.intersect(categories)
		val oldQuery = FavouritesContainerFragment.searchQuery.value
		val oldShelf = contentType.shelfFilter(normal).value
		val shelfPrefs = context.getSharedPreferences("favourite_content_types", Context.MODE_PRIVATE)
		val oldShelfKey = shelfPrefs.getString("shelf_filter_normal", null)
		val navigation = context.getSharedPreferences("favourite_set_navigation", Context.MODE_PRIVATE)
		val oldNavigation = navigation.all.toMap()
		try {
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			PreferenceManager.getDefaultSharedPreferences(context).edit(commit = true) { putBoolean(AppSettings.KEY_QUICK_FILTER, true) }
			contentType.removeCategories(categories)
			contentType.setShelfFilter(normal, FavouriteShelfFilter.MANGA)
			display.setGridSize(type, 125)
			display.setGridSpacingIncreased(type, true)
			setSelection.select(first, normal, type)
			FavouritesContainerFragment.searchQuery.value = ""
			repository.updateCategoryMemberships(books.take(3), mapOf(a.id to true))
			repository.updateCategoryMemberships(books.slice(3..4), mapOf(b.id to true))
			repository.updateCategoryMemberships(listOf(books[2], books[5]), mapOf(p.id to true), FavouriteSpace.PRIVATE)
			val here = groups.createGroup("Visible pair", books.take(2).map { it.id })
			val there = groups.createGroup("Remote pair", books.slice(3..4).map { it.id }, categoryIds = listOf(b.id))
			groups.createGroup("Secret pair", listOf(books[2].id, books[5].id), space = FavouriteSpace.PRIVATE)
			val vm = favouritesViewModel()
			vm.setLibraryGroupPinned(there, true)
			fun List<ListModel>.groupIds() = filterIsInstance<LibraryGroupUiModel>().map { it.id }
			fun List<ListModel>.titles() = filterIsInstance<MangaListModel>().map { it.id }
			fun List<ListModel>.badge() = filterIsInstance<QuickFilter>().singleOrNull()?.items
				?.firstOrNull { it.titleResId == R.string.favorites_filter }?.counter
			vm.awaitContent("All") { it.groupIds() == listOf(here) && it.titles() == listOf(books[2].id) && it.badge() == 0 }
			vm.setFilterOption(ListFilterOption.Group.ONLY, true)
			vm.awaitContent("Groups only") { it.groupIds() == listOf(here) && it.titles().isEmpty() && it.badge() == 1 }
			val card = vm.content.value.filterIsInstance<LibraryGroupGridModel>().single()
			assertEquals(125, card.gridSize)
			assertTrue(card.increasedSpacing)
			assertEquals(emptySet<Long>(), vm.getAllSelectableIds())
			for (option in listOf(
				ListFilterOption.Source(MissingMangaSource("ABSENT_FIXTURE")),
				ListFilterOption.ReadingProgress.COMPLETED,
				ListFilterOption.Downloaded,
				ListFilterOption.State(MangaState.PAUSED),
			)) {
				vm.setFilterOption(option, true)
				vm.awaitContent("No matching members: $option") { it.badge() == 2 && it.any { row -> row is EmptyState } }
				vm.setFilterOption(option, false)
				vm.awaitContent("Remove $option") { it.badge() == 1 && it.groupIds() == listOf(here) }
			}
			FavouritesContainerFragment.searchQuery.value = "Secret pair"
			vm.awaitContent("No Private group") { it.filterIsInstance<EmptyState>().singleOrNull()?.textSecondary == R.string.favorites_no_groups }
			FavouritesContainerFragment.searchQuery.value = "Visible pair"
			vm.awaitContent("Group title") { it.groupIds() == listOf(here) }
			FavouritesContainerFragment.searchQuery.value = ""
			vm.setFilterOption(ListFilterOption.Group.UNGROUPED, true)
			vm.awaitContent("Private membership does not hide a Normal title") {
				it.groupIds().isEmpty() && it.titles() == listOf(books[2].id) && it.badge() == 1
			}
			assertEquals(setOf(books[2].id), vm.getAllSelectableIds())
			setSelection.select(second, normal, type)
			vm.awaitContent("All titles grouped") { it.filterIsInstance<EmptyState>().singleOrNull()?.textSecondary == R.string.favorites_no_ungrouped }
			vm.setFilterOption(ListFilterOption.Group.ONLY, true)
			vm.awaitContent("Second set") { it.groupIds() == listOf(there) && it.titles().isEmpty() }
			contentType.setShelfFilter(normal, FavouriteShelfFilter.NOVEL)
			vm.awaitContent("Novel has its own default") {
				it.filterIsInstance<EmptyState>().singleOrNull()?.textSecondary == R.string.favourites_shelf_empty_novel
			}
			vm.setFilterOption(ListFilterOption.Group.ONLY, true)
			vm.awaitContent("Group message takes priority on the Novel shelf") {
				it.badge() == 1 && it.groupIds().isEmpty() &&
					it.filterIsInstance<EmptyState>().singleOrNull()?.textSecondary == R.string.favorites_no_novel_groups
			}
			vm.clearFilter()
			contentType.setShelfFilter(normal, FavouriteShelfFilter.MANGA)
			vm.awaitContent("Manga remembers Groups only") { it.badge() == 1 && it.groupIds() == listOf(there) }
			vm.clearFilter()
			vm.awaitContent("Reset") { it.badge() == 0 && it.groupIds() == listOf(there) }
		} finally {
			instrumentation.runOnMainSync { viewModels.clear() }
			FavouritesContainerFragment.searchQuery.value = oldQuery
			contentType.setShelfFilter(normal, oldShelf)
			shelfPrefs.edit(commit = true) { putString("shelf_filter_normal", oldShelfKey) }
			oldNovels.forEach { contentType.setCategoryType(it, FavouriteContentType.NOVEL) }
			navigation.restore(oldNavigation)
		}
	}

	@Test fun groupDetailsKeepsHiddenPlacementSelectedFromTheList() = runBlocking {
		val a = repository.createCategory("A", ListSortOrder.NEWEST, false, false, true)
		val b = repository.createCategory("B", ListSortOrder.NEWEST, false, false, false)
		val members = listOf(remote(810_031L), remote(810_032L))
		repository.updateCategoryMemberships(members, mapOf(a.id to true))
		for (member in members) data.storeManga(member, replaceExisting = true)
		val list = favouritesViewModel()
		val groupId = list.createLibraryGroup("Pair", members.map { it.id })
		val both = setOf(a.id, b.id)
		val choices = list.getLibraryGroupPlacementCategories().map { it.id }
		list.setLibraryGroupCategories(groupId, choices.filter { it in both })
		assertEquals(both, groups.getGroup(groupId)?.categoryIds)

		lateinit var details: LibraryGroupDetailsViewModel
		instrumentation.runOnMainSync {
			details = LibraryGroupDetailsViewModel(
				SavedStateHandle(mapOf(FavouritesActivity.EXTRA_LIBRARY_GROUP_ID to groupId)),
				groups, repository, data, detailsLoad, covers, db, tracking, progress,
			)
			viewModels.put("group", details)
		}
		val loaded = withTimeout(10_000) { details.state.first { !it.isLoading } }
		val checked = checkNotNull(loaded.group) { loaded.error.orEmpty() }.categoryIds
		// Confirm the initial checkboxes without editing them.
		details.setCategoryPlacement(details.getPlacementCategories().map { it.id }.filter { it in checked })
		assertEquals(both, groups.getGroup(groupId)?.categoryIds)
		details.setCategoryPlacement(emptyList())
		assertEquals(emptySet<Long>(), groups.getGroup(groupId)?.categoryIds)
		for (member in members) assertEquals(setOf(a.id), repository.getCategoriesIds(member.id))
	}

	@Test fun selectAllInSimilarTitleScanMatchesTheCurrentSearch() = runBlocking {
		val first = remote(810_021L).copy(title = "Same Story", description = "Translated edition")
		val second = remote(810_022L).copy(
			title = first.title, source = MissingMangaSource("BATCH11_SCAN_SECOND"), description = "Original edition",
		)
		favourite(first)
		favourite(second)
		val before = FavouritesContainerFragment.searchQuery.value
		contentType.setShelfFilter(FavouriteSpace.NORMAL, FavouriteShelfFilter.MANGA)
		val vm = favouritesViewModel()
		try {
			assertEquals(2, vm.enterSimilarTitleScanMode())
			FavouritesContainerFragment.searchQuery.value = "Translated edition"
			vm.awaitContent("filtered scan") { it.grid(first.id) != null && it.grid(second.id) == null }
			assertEquals(setOf(first.id), vm.getAllSelectableIds())
			FavouritesContainerFragment.searchQuery.value = "missing"
			assertEquals(emptySet<Long>(), vm.getAllSelectableIds())
			vm.awaitContent("No similar titles") { (it.lastOrNull() as? EmptyState)?.reason == FavouriteEmptyReason.SIMILAR_TITLES }
			val empty = vm.content.value.last() as EmptyState
			assertEquals(R.string.library_scan_none_message, empty.textSecondary)
			assertEquals(R.string.library_scan_back_to_favourites, empty.actionStringRes)
			vm.onEmptyActionClick(empty)
			assertFalse(vm.isSimilarTitleScanActive)
			vm.awaitContent("Back to search") { (it.lastOrNull() as? EmptyState)?.textSecondary == R.string.smart_local_search_empty }
		} finally {
			FavouritesContainerFragment.searchQuery.value = before
			assertEquals(before, FavouritesContainerFragment.searchQuery.value)
		}
	}

	@Test fun returningToAllRechecksVisibleHistoryAndDownloadThenCatchesUpOnScroll() = runBlocking {
		val space = FavouriteSpace.NORMAL
		val type = FavouriteContentType.MANGA
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.progressIndicatorMode = ProgressIndicatorMode.PERCENT_READ
		val a = remote(821_301L)
		val b = remote(821_302L)
		val category = repository.createCategory("Resume", ListSortOrder.ALPHABETIC, false, false, true)
		val wasNovel = category.id in contentType.novelCategoryIds.value
		val oldQuery = FavouritesContainerFragment.searchQuery.value
		val oldUnread = display.current(type).showUnread
		try {
			FavouritesContainerFragment.searchQuery.value = ""
			sources.clear(type, space)
			display.setShowUnread(type, true)
			contentType.setCategoryType(category.id, type)
			setSelection.select(repository.getSets(space).first(), space, type)
			repository.updateCategoryMemberships(listOf(a, b), mapOf(category.id to true))
			val history = db.getHistoryDao()
			val downloads = db.getFavouriteDownloadIndexDao()
			fun position(book: Manga) = HistoryEntity(book.id, 1, 2, book.chapters.orEmpty().single().id, 0, 0f, 0.6f, 0, 10)
			fun entry(book: Manga) = FavouriteDownloadIndexEntity(book.id, space.dbValue,
				File(File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME), "${book.id}.cbz").absolutePath)
			history.insert(position(a))
			downloads.upsert(entry(a))
			val vm = favouritesViewModel()
			vm.awaitContent("initial All badges") {
				it.grid(a.id)?.progress?.percent == 0.6f && it.grid(a.id)?.isSaved == true &&
					it.grid(b.id)?.downloadVerification == DownloadVerification.VERIFIED_NOT_DOWNLOADED
			}
			val original = vm.content.value
			vm.setWorkActive(false)
			withTimeout(10_000) { while (!vm.hasDeferredMetadata) delay(10) }
			history.delete(a.id)
			downloads.delete(space.dbValue, a.id)
			history.insert(position(b))
			downloads.upsert(entry(b))
			assertEquals(original, vm.content.value)
			vm.updateVisibleCards(listOf(a.id))
			vm.setWorkActive(true)
			vm.awaitContent("removed visible badges") {
				it.grid(a.id)?.downloadVerification == DownloadVerification.VERIFIED_NOT_DOWNLOADED && it.grid(a.id)?.progress == null
			}
			assertTrue(vm.hasDeferredMetadata)
			assertFalse(checkNotNull(vm.content.value.grid(b.id)).isSaved)
			vm.updateVisibleCards(listOf(b.id))
			vm.awaitContent("next viewport badges") { it.grid(b.id)?.isSaved == true && it.grid(b.id)?.progress?.percent == 0.6f }
			val ids = listOf(a.id, b.id)
			val fresh = unread.getSnapshot(ids, includeUnread = display.current(type).showUnread, space = space)
			val saved = classifier.getKnownDownloadedIds(space, ids)
			for (id in ids) {
				val card = checkNotNull(vm.content.value.grid(id))
				assertEquals(fresh.getProgress(id, settings.progressIndicatorMode), card.progress)
				assertEquals(id in saved, card.isSaved)
				assertEquals(fresh.getUnreadCountOrNull(id), card.unreadCount)
			}
			assertFalse(vm.hasDeferredMetadata)
			downloads.delete(space.dbValue, b.id)
			vm.awaitContent("active download removal") {
				it.grid(b.id)?.downloadVerification == DownloadVerification.VERIFIED_NOT_DOWNLOADED
			}
			assertTrue("The other card stays deferred", vm.hasDeferredMetadata)
		} finally {
			display.setShowUnread(type, oldUnread)
			FavouritesContainerFragment.searchQuery.value = oldQuery
			if (wasNovel) contentType.setCategoryType(category.id, FavouriteContentType.NOVEL)
		}
	}

	@Test fun groupPinWritesDuringInitialDeliveryStayInTheirSpace() = runBlocking {
		val normal = 1L shl 61
		val privatePins = normal xor (1L shl 62)
		for ((key, other) in listOf(normal to privatePins, privatePins to normal)) {
			settings.setPinnedFavourites(key, listOf(1L))
			settings.setPinnedFavourites(other, listOf(9L))
			val seen = mutableListOf<List<Long>>()
			withTimeout(5_000) {
				settings.observeAsFlow(AppSettings.KEY_FAVORITES_PINNED + key) {
					getPinnedFavourites(key)
				}.first { pins ->
					seen += pins
					when (seen.size) {
						1 -> {
							// A listener installed after the first emit would miss this write.
							settings.setPinnedFavourites(key, listOf(2L))
							assertEquals(listOf(9L), settings.getPinnedFavourites(other))
						}
						2 -> {
							settings.setPinnedFavourites(other, listOf(8L))
							settings.setPinnedFavourites(key, listOf(3L))
						}
					}
					seen.size == 3
				}
			}
			assertEquals(listOf(listOf(1L), listOf(2L), listOf(3L)), seen)
			assertEquals(listOf(8L), settings.getPinnedFavourites(other))
		}
	}

	@Test fun groupsOnlyBottomIncludesPlacementsOutsideTheMemberWindow() = runBlocking {
		val type = FavouriteContentType.MANGA
		for (space in FavouriteSpace.entries) {
			val shelf = repository.createCategory("Pairs", ListSortOrder.ALPHABETIC, false, false, true, space)
			val other = repository.createCategory("Other", ListSortOrder.ALPHABETIC, false, false, true, space)
			val books = (1L..130L).map { remote(860_000L + space.dbValue * 1000L + it) }
			repository.updateCategoryMemberships(books.take(128), mapOf(shelf.id to true), space)
			repository.updateCategoryMemberships(books.takeLast(2), mapOf(other.id to true), space)
			val pairs = books.chunked(2).mapIndexed { index, pair ->
				groups.createGroup(
					"Pair $index", pair.map { it.id },
					categoryIds = if (index == 64) listOf(shelf.id) else emptyList(), space = space,
				)
			}
			val query = FavouritesContainerFragment.queryFor(space)
			val previous = query.value
			val oldType = contentType.selectedType(space).value
			try {
				query.value = ""
				contentType.setSelectedType(type, space)
				quickFilters.clear(type, space)
				quickFilters.set(type, ListFilterOption.Group.ONLY, true, space)
				for (style in listOf(MiyorareDesignStyle.CLASSIC, MiyorareDesignStyle.MODERN)) {
					settings.setMiyorareDesignStyle(style)
					val vm = favouritesViewModel(shelf.id, space)
					val pin = pairs[49]
					vm.setLibraryGroupPinned(pin, false)
					assertTrue(vm.requestBottomPage())
					suspend fun expect(stage: String, expected: List<Long>) {
						vm.awaitContent("$space $style $stage") { rows ->
							rows.lastOrNull() !is LoadingFooter &&
								rows.filterIsInstance<LibraryGroupUiModel>().map { it.id } == expected
						}
					}
					expect("bottom", pairs.takeLast(64))
					vm.setLibraryGroupPinned(pin, true)
					expect("pinned bottom", listOf(pin) + (pairs.takeLast(64) - pin))
					vm.requestMoreItems()
					expect("expanded", listOf(pin) + (pairs - pin))
					vm.setWorkActive(false)
				}
			} finally {
				query.value = previous
				quickFilters.clear(type, space)
				contentType.setSelectedType(oldType, space)
			}
		}
	}

	@Test fun bottomKeepsDistantMembersWithPlacementPinsAndSearch() = runBlocking {
		settings.allFavoritesSortOrder = ListSortOrder.ALPHABETIC
		shelfNavigation.setAllOrder(FavouriteSpace.PRIVATE, ListSortOrder.ALPHABETIC)
		for (space in FavouriteSpace.entries) {
			val category = repository.createCategory("Bottom", ListSortOrder.ALPHABETIC, false, false, true, space)
			val titles = (1L..160L).map { remote(850_000L + space.dbValue * 1000L + it) }
			val query = FavouritesContainerFragment.queryFor(space)
			val previous = query.value
			val oldType = contentType.selectedType(space).value
			try {
				contentType.setSelectedType(FavouriteContentType.MANGA, space)
				quickFilters.clear(FavouriteContentType.MANGA, space)
				setSelection.select(repository.getSets(space).first(), space, FavouriteContentType.MANGA)
				repository.updateCategoryMemberships(titles, mapOf(category.id to true), space)
				val last = groups.createGroup(
					"Distant pair", (titles.take(1) + titles.takeLast(32)).map { it.id },
					categoryIds = listOf(category.id), space = space,
				)
				val pin = groups.createGroup("Pinned", titles.slice(120..121).map { it.id }, space = space)
				for (style in listOf(MiyorareDesignStyle.CLASSIC, MiyorareDesignStyle.MODERN)) {
					settings.setMiyorareDesignStyle(style)
					query.value = ""
					val vm = favouritesViewModel(space = space)
					vm.setLibraryGroupPinned(pin, true)
					assertTrue(vm.requestBottomPage())
					var diagnostic = "no emission"
					vm.awaitContent("$space $style bottom after automatic expansion", { diagnostic }) { rows ->
						val cards = rows.filter { it is MangaListModel || it is LibraryGroupUiModel }
						val first = cards.firstOrNull() as? LibraryGroupUiModel
						diagnostic = "cards=${cards.size}, groups=${cards.count { it is LibraryGroupUiModel }}, " +
							"pinObserved=${pin in vm.pinnedGroupIds.value}, firstMatches=${first?.id == pin}, " +
							"pinned=${first?.isPinned}, lastMatches=${(cards.lastOrNull() as? LibraryGroupUiModel)?.id == last}, " +
							"loading=${rows.lastOrNull() is LoadingFooter}"
						cards.size == 64 && first?.id == pin && first.isPinned &&
							(cards.last() as? LibraryGroupUiModel)?.id == last &&
							cards.filterIsInstance<LibraryGroupUiModel>().size == 2 && rows.last() !is LoadingFooter
					}
					query.value = "distANT"
					vm.awaitContent("$space $style search from bottom") { rows ->
						rows.filterIsInstance<LibraryGroupUiModel>().singleOrNull()?.id == last &&
							rows.none { it is MangaListModel || it is LoadingFooter || it is ButtonFooter }
					}
					vm.setWorkActive(false)
				}
			} finally {
				query.value = previous
				contentType.setSelectedType(oldType, space)
			}
		}
	}

	@Test fun categoryReachesTheTitleAfterThreePagesOfOneGroup() = runBlocking {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		val category = repository.createCategory("Group pages", ListSortOrder.ALPHABETIC, false, false, true)
		val titles = (830_000L..830_192L).map(::remote)
		val previousQuery = FavouritesContainerFragment.searchQuery.value
		try {
			FavouritesContainerFragment.searchQuery.value = ""
			repository.updateCategoryMemberships(titles, mapOf(category.id to true))
			val id = groups.createGroup("First 192", titles.dropLast(1).map { it.id })
			val vm = favouritesViewModel(category.id)
			// No second scroll event is possible while the only card is unchanged.
			vm.awaitContent("title 193 after one group") { rows ->
				rows.filterIsInstance<LibraryGroupGridModel>().singleOrNull()?.id == id &&
					rows.filterIsInstance<MangaGridModel>().singleOrNull()?.manga?.id == titles.last().id
			}
			assertEquals(192, vm.content.value.filterIsInstance<LibraryGroupGridModel>().single().memberCount)
		} finally {
			FavouritesContainerFragment.searchQuery.value = previousQuery
		}
	}

	@Test fun continueReadingFollowsReaderAndTimelineEditsBeyondFirstPage() = runBlocking {
		for (space in FavouriteSpace.entries) {
			val category = repository.createCategory("Resume", ListSortOrder.ALPHABETIC, false, false, true, space)
			val titles = (1L..402L).map { remote(840_000L + space.dbValue * 1000L + it) }
			repository.updateCategoryMemberships(titles, mapOf(category.id to true), space)
			val order = listOf(399, 400, 401, 0).map { index ->
				val book = titles[index]
				data.storeManga(book, replaceExisting = true)
				LibraryGroupTimelineEditorItem(book.id, book.title, index, book.chapters.orEmpty().single(), 0)
			}
			val id = groups.createGroup("Resume", titles.map { it.id }, space = space)
			lateinit var vm: LibraryGroupDetailsViewModel
			instrumentation.runOnMainSync {
				vm = LibraryGroupDetailsViewModel(
					SavedStateHandle(mapOf(FavouritesActivity.EXTRA_LIBRARY_GROUP_ID to id, EXTRA_FAVOURITE_SPACE to space.dbValue)),
					groups, repository, data, detailsLoad, covers, db, tracking, progress,
				)
				viewModels.put("group", vm)
			}
			val initial = withTimeout(30_000) { vm.state.first { !it.isLoading } }
			assertEquals(320, initial.members.size)
			fun checkTarget(entry: LibraryGroupTimelineEditorItem) {
				val state = vm.state.value
				assertEquals(320, state.members.size)
				assertEquals(entry.mangaId, state.timeline[state.continuePosition].mangaId)
				assertEquals(entry.mangaId, state.resumeMember?.member?.mangaId)
				assertEquals(entry.chapter.id, state.resumeMember?.chapters?.single()?.id)
			}
			vm.saveTimeline(order)
			checkTarget(order[0])
			suspend fun visit(index: Int, time: Long) {
				val entry = order[index]
				db.getHistoryDao().insert(HistoryEntity(entry.mangaId, 1, time, entry.chapter.id, 0, 0f, 0f, 0, 1, space.dbValue))
			}
			visit(1, 20)
			vm.refreshReadingProgress()
			withTimeout(10_000) { vm.state.first { it.continuePosition == 1 } }
			checkTarget(order[1])
			visit(2, 30)
			vm.refreshReadingProgress()
			vm.saveTimeline(order.reversed())
			checkTarget(order[2])
			visit(3, 40)
			vm.refreshReadingProgress()
			val visible = withTimeout(10_000) { vm.state.first { it.continuePosition == 0 } }
			assertEquals(order[3].mangaId, visible.timeline.first().mangaId)
			assertNull(visible.resumeMember)
			assertEquals(320, visible.members.size)
		}
	}

	@Test fun continueButtonUsesCustomRedAndEmerald() {
		for (dark in listOf(false, true)) {
			val fills = listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD).map { preset ->
				val scheme = resolveMiyorareThemeColors(
					paletteSource = MiyorareModernPaletteSource.MATCH_THEME, preset = preset,
					customAccent = "#FF0000", darkTheme = dark, amoled = false, effectLevel = VisualEffectLevel.BALANCED,
				).colorScheme
				val colors = scheme.groupContinueColors()
				assertEquals(scheme.onPrimary, colors.contentColor)
				assertEquals(scheme.primary, colors.containerColor)
				colors.containerColor
			}
			assertNotEquals(fills.first(), fills.last())
		}
	}

	@Test fun oversizedGroupContinuesAutomaticallyAndDetailsPageInBothSpaces() = runBlocking {
		for (space in FavouriteSpace.entries) {
			settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
			val category = repository.createCategory("Long group", ListSortOrder.ALPHABETIC, false, false, true, space)
			val start = 831_000L + space.dbValue * 1000L
			val titles = (start..start + 321L).map(::remote)
			val query = FavouritesContainerFragment.queryFor(space)
			val previous = query.value
			val oldType = contentType.selectedType(space).value
			try {
				query.value = ""
				contentType.setSelectedType(FavouriteContentType.MANGA, space)
				repository.updateCategoryMemberships(titles, mapOf(category.id to true), space)
				val id = groups.createGroup("Long", titles.dropLast(1).map { it.id }, space = space)
				if (space == FavouriteSpace.PRIVATE) settings.setMiyorareDesignStyle(MiyorareDesignStyle.CLASSIC)
				val vm = favouritesViewModel(category.id, space)
				vm.awaitContent("automatic continuation") { rows ->
					rows.grid(titles.last().id) != null && rows.none { it is ButtonFooter || it is LoadingFooter }
				}
				assertEquals(321, vm.content.value.filterIsInstance<LibraryGroupUiModel>().single().memberCount)
				settings.setMiyorareDesignStyle(MiyorareDesignStyle.CLASSIC)
				lateinit var details: LibraryGroupDetailsViewModel
				instrumentation.runOnMainSync {
					details = LibraryGroupDetailsViewModel(
						SavedStateHandle(mapOf(FavouritesActivity.EXTRA_LIBRARY_GROUP_ID to id, EXTRA_FAVOURITE_SPACE to space.dbValue)),
						groups, repository, data, detailsLoad, covers, db, tracking, progress,
					)
					viewModels.put("group", details)
				}
				val first = withTimeout(30_000) { details.state.first { !it.isLoading } }
				assertEquals(320, first.members.size)
				assertEquals(321, first.group?.members?.size)
				details.loadNextMembers()
				details.loadNextMembers()
				val complete = withTimeout(10_000) { details.state.first { !it.loadingNext } }
				assertEquals(titles.dropLast(1).map { it.id }, complete.members.map { it.member.mangaId })
				assertFalse(complete.failedNext)
			} finally {
				query.value = previous
				contentType.setSelectedType(oldType, space)
				check(query.value == previous && contentType.selectedType(space).value == oldType)
			}
		}
	}

	@Test fun continuationRetryAndProgressFollowCustomRedAndEmerald() {
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		val footer = ButtonFooter(R.string.try_again, Any())
		var retried = false
		instrumentation.runOnMainSync {
			val listener = object : ListStateHolderListener {
				override fun onRetryClick(error: Throwable) = fail()
				override fun onEmptyActionClick() = fail()
				override fun onFooterButtonClick(item: ButtonFooter) {
					assertSame(footer.retryToken, item.retryToken)
					retried = true
				}
			}
			val adapter = ListDelegationAdapter(buttonFooterAD(listener, FavouriteSpace.NORMAL))
			adapter.items = listOf(footer)
			val themed = ContextThemeWrapper(context, R.style.Theme_Kotatsu)
			val holder = adapter.createViewHolder(FrameLayout(themed), adapter.getItemViewType(0))
			val button = holder.itemView.findViewById<MaterialButton>(R.id.button)
			settings.setMiyorareModernPaletteSource(MiyorareModernPaletteSource.MATCH_THEME)
			settings.isMiyorareCustomBackgroundColorSync = false
			assertTrue(settings.setMiyorareCustomAccent("#FF0000"))
			val progressAdapter = ListDelegationAdapter(loadingFooterAD(FavouriteSpace.NORMAL))
			progressAdapter.items = listOf(LoadingFooter())
			val progressHolder = progressAdapter.createViewHolder(FrameLayout(themed), progressAdapter.getItemViewType(0))
			val fills = mutableSetOf<Int>()
			for (preset in listOf(MiyorareThemePreset.CUSTOM, MiyorareThemePreset.EMERALD)) {
				settings.setMiyorareThemePreset(preset)
				adapter.bindViewHolder(holder, 0)
				val palette = checkNotNull(themed.miyorareViewPaletteFromPreferences())
				val fill = palette.favouritesControlFill(false)
				assertEquals(preset, palette.preset)
				assertEquals(fill, button.backgroundTintList?.defaultColor)
				assertEquals(favouritesControlForeground(fill), button.currentTextColor)
				assertEquals(palette.outlineVariant, button.strokeColor?.defaultColor)
				progressAdapter.bindViewHolder(progressHolder, 0)
				assertEquals(palette.primary, progressHolder.itemView.findViewById<LoadingIndicator>(R.id.progressBar).indicatorColor.single())
				fills += fill
			}
			assertEquals(2, fills.size)
			assertTrue(button.performClick())
		}
		assertTrue(retried)
	}

	@Test fun modernGridMembershipMatchesFullProjectionAcrossWindowsAndSpaces() = runBlocking {
		val normal = FavouriteSpace.NORMAL
		val privateSpace = FavouriteSpace.PRIVATE
		settings.setMiyorareDesignStyle(MiyorareDesignStyle.MODERN)
		settings.allFavoritesSortOrder = ListSortOrder.ALPHABETIC
		quickFilters.clear(FavouriteContentType.MANGA, privateSpace)
		val previousType = contentType.selectedType(privateSpace).value
		val previousQuery = FavouritesContainerFragment.searchQuery.value
		val titles = (820_000L until 820_070L).map(::remote)
		val privateOnly = remote(820_100L)
		val a = repository.createCategory("First", ListSortOrder.ALPHABETIC, false, false, true)
		val b = repository.createCategory("Second", ListSortOrder.NEWEST, false, false, true)
		val p = repository.createCategory("Private", ListSortOrder.NEWEST, false, false, true, privateSpace)
		val categories = setOf(a.id, b.id, p.id)
		val previousNovels = contentType.novelCategoryIds.value.intersect(categories)
		try {
			FavouritesContainerFragment.searchQuery.value = ""
			contentType.removeCategories(categories)
			contentType.setSelectedType(FavouriteContentType.MANGA, privateSpace)
			settings.setPinnedFavourites(a.id, listOf(titles.first().id))
			settings.setPinnedFavourites(0L, listOf(titles.first().id))
			repository.updateCategoryMemberships(titles, mapOf(a.id to true))
			repository.updateCategoryMemberships(listOf(titles.first(), privateOnly), mapOf(b.id to true))
			repository.updateCategoryMemberships(listOf(privateOnly), mapOf(b.id to false))
			repository.updateCategoryMemberships(listOf(titles.first(), privateOnly), mapOf(p.id to true), privateSpace)

			suspend fun checkWindow(vm: FavouritesListViewModel, size: Int): List<Long> {
				vm.awaitContent("Modern grid $size") { it.filterIsInstance<MangaGridModel>().size == size }
				val cards = vm.content.value.filterIsInstance<MangaGridModel>()
				val ids = cards.map { it.manga.id }
				val full = repository.getMemberships(vm.favouriteSpace).map { it.mangaId }.toSet()
				assertEquals(full.intersect(ids.toSet()), repository.getMembershipIds(vm.favouriteSpace, ids))
				assertEquals(ids.map { it in full }, cards.map { it.isFavorite })
				assertFalse(cards.any { it.isSaved })
				if (vm.favouriteSpace == normal) {
					assertEquals(listOf(titles.first().id), cards.filter { it.isPinned }.map { it.manga.id })
				}
				assertEquals(size, ids.distinct().size)
				return ids
			}
			val category = favouritesViewModel(a.id)
			val first = checkWindow(category, 64)
			category.requestMoreItems()
			val paged = checkWindow(category, titles.size)
			assertEquals(first, paged.take(64))
			assertEquals(titles.map { it.id }, paged)
			val all = favouritesViewModel()
			assertEquals(first, checkWindow(all, 64))
			all.requestMoreItems()
			assertEquals(paged, checkWindow(all, titles.size))
			assertEquals(setOf(titles.first().id, privateOnly.id), checkWindow(favouritesViewModel(p.id, privateSpace), 2).toSet())

			// Include a soft-deleted Normal row, a shared ID and a Normal-only ID across bind batches.
			val mixed = listOf(titles.last().id) + (1L..1_000L) + listOf(privateOnly.id, titles.first().id, titles.last().id)
			assertEquals(setOf(titles.last().id, titles.first().id), repository.getMembershipIds(normal, mixed))
			assertEquals(setOf(privateOnly.id, titles.first().id), repository.getMembershipIds(privateSpace, mixed))
			assertTrue(repository.getMembershipIds(normal, emptyList()).isEmpty())
		} finally {
			FavouritesContainerFragment.searchQuery.value = previousQuery
			contentType.setSelectedType(previousType, privateSpace)
			for (id in previousNovels) contentType.setCategoryType(id, FavouriteContentType.NOVEL)
		}
	}

	@Test fun bulkActionsResolveEverySelectedTitleAcrossPages() = runBlocking {
		val titles = (810_100L until 810_170L).map(::remote)
		val category = repository.createCategory("Paged selection", ListSortOrder.NEWEST, false, false, true)
		repository.updateCategoryMemberships(titles, mapOf(category.id to true), FavouriteSpace.NORMAL)
		val vm = favouritesViewModel()
		vm.awaitContent("first page") { it.filterIsInstance<MangaGridModel>().size == 64 }
		val loaded = vm.content.value.filterIsInstance<MangaGridModel>().map { it.manga }.toSet()
		val selectedIds = checkNotNull(vm.getAllSelectableIds())
		assertEquals(titles.map { it.id }.toSet(), selectedIds)
		assertEquals(selectedIds, vm.resolveSelectedManga(selectedIds, loaded)?.map { it.id }?.toSet())
		assertNull(vm.resolveSelectedManga(selectedIds + Long.MAX_VALUE, loaded))
	}

	private suspend fun favourite(manga: Manga, space: FavouriteSpace = FavouriteSpace.NORMAL) {
		data.storeManga(manga, replaceExisting = true)
		val category = repository.createCategory("Batch 11 ${manga.id}", ListSortOrder.NEWEST, false, false, true, space)
		repository.updateCategoryMemberships(listOf(manga), mapOf(category.id to true), space)
	}

	private fun remote(id: Long): Manga {
		ids += id
		val source = MissingMangaSource("BATCH11_FIXTURE")
		return SampleData.manga.copy(
			id = id, title = "Batch 11 $id", altTitles = emptySet(), source = source, url = "/batch11/$id",
			contentRating = null, tags = emptySet(), coverUrl = null, largeCoverUrl = null,
			chapters = listOf(SampleData.chapter.copy(id = id * 10, title = "Chapter 1", number = 1f, scanlator = null, source = source)),
		)
	}

	private suspend fun download(destination: File, remote: Manga): LocalManga {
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
		return LocalMangaParser(output.rootFile).getManga(withDetails = true).also { ids += it.manga.id }
	}

	private fun favouritesViewModel(
		categoryId: Long = 0L,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
		requested: FavouriteContentType? = null,
		types: FavouriteContentTypeStore = contentType,
		storeKey: String = "favourites",
	): FavouritesListViewModel {
		lateinit var vm: FavouritesListViewModel
		instrumentation.runOnMainSync {
			val handle = SavedStateHandle(mapOf(AppRouter.KEY_ID to categoryId, EXTRA_FAVOURITE_SPACE to space.dbValue))
			if (requested != null) {
				handle[FavouriteContextSearch.EXTRA] = FavouriteContextSearch.requests.offer(space, "Missing title")
				handle[FavouritesActivity.EXTRA_CONTEXT_SEARCH_NOVEL] = requested == FavouriteContentType.NOVEL
			}
			vm = FavouritesListViewModel(
				handle,
				repository, mapper, markAsRead, filters,
				settings, data, events, search, types, display, index, classifier, unread, sources,
				detailsCache, shelfNavigation, groups, duplicates, setSelection, downloadMaintenance,
			)
			viewModels.put(storeKey, vm)
			// Mirror the visible Fragment: list production is suspended until its UI is active.
			vm.setWorkActive(true)
		}
		return vm
	}

	private fun List<ListModel>.grid(id: Long) = filterIsInstance<MangaGridModel>().find { it.id == id }

	private suspend fun FavouritesListViewModel.awaitContent(
		stage: String, diagnostic: () -> String = { "" }, predicate: (List<ListModel>) -> Boolean,
	) {
		val result = withTimeoutOrNull(10_000) { content.first(predicate) }
		assertNotNull("$stage (row count = ${content.value.size}) ${diagnostic()}", result)
	}

	private class GenericList(
		settings: AppSettings, data: MangaDataRepository, events: MutableSharedFlow<LocalManga?>,
		mapper: MangaListMapper, manga: Manga,
	) : MangaListViewModel(settings, data, events) {
		override val content: StateFlow<List<ListModel>> = observeListModeWithTriggers()
			.map { mapper.toListModelList(listOf(manga), ListMode.GRID) }
			.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
		override fun onRefresh() = Unit
		override fun onRetry() = Unit
	}

	private class CountingImageView(context: Context) : ImageView(context) {
		var visibilityWrites = 0
		var resourceWrites = 0
		override fun setVisibility(visibility: Int) { visibilityWrites++; super.setVisibility(visibility) }
		override fun setImageResource(resId: Int) { resourceWrites++; super.setImageResource(resId) }
	}

	private fun SharedPreferences.restore(values: Map<String, *>) = edit(commit = true) {
		clear()
		for ((key, value) in values) when (value) {
			is String -> putString(key, value)
			is Int -> putInt(key, value)
			is Long -> putLong(key, value)
			is Float -> putFloat(key, value)
			is Boolean -> putBoolean(key, value)
			is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
		}
	}
}
