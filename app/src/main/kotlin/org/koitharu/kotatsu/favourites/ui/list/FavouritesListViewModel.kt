package org.koitharu.kotatsu.favourites.ui.list

import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.getLanguageCode
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.flattenLatest
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.details.data.DetailsNavigationCache
import org.koitharu.kotatsu.download.domain.maintenance.DownloadMaintenanceUseCase
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.DOWNLOADED_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.DownloadedContentClassifier
import org.koitharu.kotatsu.favourites.domain.FavouriteNavigationPreferences
import org.koitharu.kotatsu.favourites.domain.FavoritesListQuickFilter
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouriteContextSearch
import org.koitharu.kotatsu.favourites.domain.FavouriteDisplayPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter
import org.koitharu.kotatsu.favourites.domain.FavouriteListLoadingMode
import org.koitharu.kotatsu.favourites.domain.FavouriteSourceFilterStore
import org.koitharu.kotatsu.favourites.domain.FavouriteUnreadCounter
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.domain.FavouritesSearchMatcher
import org.koitharu.kotatsu.favourites.domain.LOCAL_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.LibraryDuplicateScanUseCase
import org.koitharu.kotatsu.favourites.domain.PRIVATE_COMPLETED_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.PRIVATE_IN_PROGRESS_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.debounceFavouritesSearch
import org.koitharu.kotatsu.favourites.domain.groupedIds
import org.koitharu.kotatsu.favourites.domain.groupsInScope
import org.koitharu.kotatsu.favourites.domain.matchingGroupCards
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupAddResult
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupsRepository
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupGridModel
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupListModel
import org.koitharu.kotatsu.favourites.groups.ui.ScrollScope
import org.koitharu.kotatsu.favourites.groups.ui.LibraryGroupManageItem
import org.koitharu.kotatsu.favourites.ui.FavouritesActivity
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListFragment.Companion.NO_ID
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.history.domain.MarkAsReadUseCase
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.domain.QuickFilterListener
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.list.ui.model.MangaDetailedListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.TIP_UI_SCALING
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.list.ui.model.uiScalingTip
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable

// Keep the first render light, then grow in larger chunks as the user moves through a large library.
// RecyclerView still virtualizes rows; these values only control how many list models/query rows are
// exposed per pagination step. Avoid a hard database ceiling so 6k+ libraries remain fully reachable.
private const val PAGE_SIZE = 64
private const val DOWNLOADED_REINDEX_THROTTLE_MS = 5 * 60_000L

@Volatile
private var lastDownloadedReindexAtElapsedRealtime = -DOWNLOADED_REINDEX_THROTTLE_MS
private const val PAGINATION_MEDIUM_THRESHOLD = 512
private const val PAGINATION_LARGE_THRESHOLD = 2048
private const val DATABASE_WINDOW_INITIAL = PAGE_SIZE
private const val GROUP_PIN_NAMESPACE = 1L shl 61
private const val PRIVATE_PIN_NAMESPACE = 1L shl 62

internal object SimilarTitleScanHeaderPayload

private fun mergeSourceFilters(
	localFilters: Set<ListFilterOption>,
	type: FavouriteContentType,
	sourceSelections: Map<FavouriteContentType, Set<String>>,
): Set<ListFilterOption> = buildSet {
	addAll(localFilters.filterNot { it is ListFilterOption.Source })
	sourceSelections[type].orEmpty().mapTo(this) { sourceName ->
		ListFilterOption.Source(MangaSource(sourceName))
	}
}

@HiltViewModel
class FavouritesListViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val repository: FavouritesRepository,
	private val mangaListMapper: MangaListMapper,
	private val markAsReadUseCase: MarkAsReadUseCase,
	quickFilterFactory: FavoritesListQuickFilter.Factory,
	private val settings: AppSettings,
	private val mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
	private val searchMatcher: FavouritesSearchMatcher,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val displayPreferences: FavouriteDisplayPreferences,
	private val localMangaIndex: LocalMangaIndex,
	private val downloadedContentClassifier: DownloadedContentClassifier,
	private val unreadCounter: FavouriteUnreadCounter,
	private val sourceFilterStore: FavouriteSourceFilterStore,
	private val detailsNavigationCache: DetailsNavigationCache,
	private val navigation: FavouriteNavigationPreferences,
	private val libraryGroupsRepository: LibraryGroupsRepository,
	private val libraryDuplicateScanUseCase: LibraryDuplicateScanUseCase,
	private val setSelection: org.koitharu.kotatsu.favourites.domain.FavouriteSetSelectionStore,
	private val downloadMaintenance: DownloadMaintenanceUseCase,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges), QuickFilterListener {

	val categoryId: Long = savedStateHandle[AppRouter.KEY_ID] ?: NO_ID
	val favouriteSpace: FavouriteSpace = FavouriteSpace.fromArgument(
		savedStateHandle[EXTRA_FAVOURITE_SPACE] ?: FavouriteSpace.NORMAL.dbValue,
	)
	private val noteAccess = searchMatcher.access(favouriteSpace)
	private val isContextSearch = savedStateHandle.contains(FavouriteContextSearch.EXTRA) ||
		savedStateHandle.get<Boolean>(FavouriteContextSearch.REQUESTED) == true
	internal val transferType get() = shelfType.value
	private val shelfType = if (!isContextSearch) contentTypeStore.selectedType(favouriteSpace) else {
		val requested = if (savedStateHandle.get<Boolean>(FavouritesActivity.EXTRA_CONTEXT_SEARCH_NOVEL) == true) {
			FavouriteContentType.NOVEL
		} else FavouriteContentType.MANGA
		val filter = contentTypeStore.shelfFilter(favouriteSpace)
		filter.map { it.fixedType ?: requested }
			.stateIn(viewModelScope, SharingStarted.Eagerly, filter.value.fixedType ?: requested)
	}
	private val activeSetCategoryIds: StateFlow<List<Long>?> = if (categoryId <= NO_ID) setSelection.observe(favouriteSpace, shelfType)
		.flatMapLatest { set ->
			combine(repository.observeCategoriesForLibrary(set.setId, favouriteSpace), shelfType, contentTypeStore.novelCategoryIds) { categories, type, _ ->
				categories.filter { contentTypeStore.isCategoryForType(it.id, type) }.map { it.id }
			}
		}.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null) else MutableStateFlow(listOf(categoryId))

	private val isDownloadedShelf = categoryId == DOWNLOADED_FAVOURITES_CATEGORY_ID
	private val usesIndexedDownloadedShelf = isDownloadedShelf && favouriteSpace == FavouriteSpace.NORMAL
	private val isLocalShelf = categoryId == LOCAL_FAVOURITES_CATEGORY_ID
	private val usesSpaceScopedDownloadStatus = !isLocalShelf
	private val pinnedPreferenceId = if (favouriteSpace == FavouriteSpace.PRIVATE) {
		// Category ids are database Ints (plus two Long virtual ids), so bit 62 is a safe namespace
		// that cannot collide with Normal pin keys. Long.MIN_VALUE was unsuitable because Private Local
		// would map to key 0 and collide with Normal "All".
		categoryId xor PRIVATE_PIN_NAMESPACE
	} else {
		categoryId
	}
	private val groupPinnedPreferenceId = GROUP_PIN_NAMESPACE xor if (favouriteSpace == FavouriteSpace.PRIVATE) {
		PRIVATE_PIN_NAMESPACE
	} else {
		0L
	}
	private val quickFilter = quickFilterFactory.create(categoryId, favouriteSpace, shelfType)
	private val sourceFilterState = sourceFilterStore.state(favouriteSpace)
	private val refreshTrigger = MutableStateFlow(Any())
	private val similarTitleScanState = MutableStateFlow<SimilarTitleScanState?>(null)
	private val limit = MutableStateFlow(PAGE_SIZE)
	private val databaseWindow = MutableStateFlow(DATABASE_WINDOW_INITIAL)
	private val loadingMode = settings.observeAsFlow(AppSettings.KEY_FAVOURITES_LIST_LOADING_MODE) { favouritesListLoadingMode }.stateIn(
		viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, settings.favouritesListLoadingMode,
	)
	// Both modes stay memory-bounded. FULL means continuous/all-items scrolling, not
	// materializing the entire database in one allocation. The difference is a larger adaptive
	// growth step below, so large libraries still feel direct without risking OOM/jank.
	private val effectiveListLimit = limit
	private val effectiveDatabaseWindow = databaseWindow
	private val fromBottom = MutableStateFlow(false)
	internal val pagingFromBottom get() = fromBottom.value
	private val append = PageAppend()
	private val isPaginationReady = AtomicBoolean(false)
	private var lastSortOrder: ListSortOrder? = null
	private var lastFilters: Set<ListFilterOption>? = null
	private var lastContentType: FavouriteContentType? = null
	private val rawSearchQuery: StateFlow<String?> = if (isContextSearch) {
		val handle = savedStateHandle.get<String>(FavouriteContextSearch.EXTRA)
		MutableStateFlow(handle?.let { FavouriteContextSearch.requests.take(favouriteSpace, it) }?.takeIf(String::isNotBlank))
	} else FavouritesContainerFragment.queryFor(favouriteSpace)
	val isContextSearchExpired = isContextSearch && rawSearchQuery.value == null
	private var lastSearchQuery = rawSearchQuery.value?.trim()
	private val emptyCardSnapshot = FavouriteUnreadCounter.Snapshot(emptyMap(), emptyMap())
	private val cardEnrichment = MutableStateFlow<CardEnrichment?>(null)
	private val cardEnrichmentRevision = AtomicLong()
	private val cardEnrichmentEpoch = MutableStateFlow(0L)
	private val cardEnrichmentGate = Any()
	private var pendingCardEnrichmentRequest: CardEnrichmentRequest<CardEnrichmentKey>? = null
	private var cardEnrichmentJob: Job? = null
	private val viewportChanges = Channel<Unit>(Channel.CONFLATED)
	@Volatile private var visibleCards: List<Long>? = null
	@Volatile internal var hasDeferredMetadata = false
		private set
	private var deferredIds = hashSetOf<Long>()
	private var requestedKey: CardEnrichmentKey? = null
	private val listWorkScope = FavouritesListWorkScope {
		synchronized(cardEnrichmentGate) {
			cardEnrichmentJob = null
			pendingCardEnrichmentRequest = null
			requestedKey = null
			// Keep the published list intact. Recheck retained IDs as they enter the viewport.
			deferRetainedCards()
		}
	}

	private val libraryGroups = MutableStateFlow<List<LibraryGroup>>(emptyList())

	private var opened = false

	private fun onFirstExposure() {
		if (isDownloadedShelf) onDownloadedShelfOpened()
		viewModelScope.launch(Dispatchers.Default) {
			libraryGroupsRepository.repairInvalidGroups(favouriteSpace)
		}
	}

	private fun deferRetainedCards() {
		deferredIds = cardEnrichment.value?.key?.ids.orEmpty().toHashSet()
		hasDeferredMetadata = deferredIds.isNotEmpty()
	}

	// Subscribe before the first query so an index write cannot fall between the read and registration.
	// Room emits once on registration. Subsequent events can also change a file without changing its row.
	private val downloadChanges = merge(
		repository.observeDownloadedChanges(), localStorageChanges, LocalMangaIndex.rebuildEvents,
	).withIndex().onEach { if (it.index > 0) invalidateCardEnrichment() }

	private fun observeViewport() {
		listWorkScope.launch(Dispatchers.Default) {
			for (change in viewportChanges) {
				synchronized(cardEnrichmentGate) {
					if (hasDeferredMetadata) requestedKey?.let(::scheduleCardEnrichment)
				}
			}
		}
	}

	private val searchQuery = rawSearchQuery
		.filterNotNull()
		.debounceFavouritesSearch()
		.onEach { query ->
			if (query != lastSearchQuery) {
				lastSearchQuery = query
				limit.value = PAGE_SIZE
				databaseWindow.value = DATABASE_WINDOW_INITIAL
			}
		}
		.stateIn(
			viewModelScope + Dispatchers.Default,
			SharingStarted.Eagerly,
			lastSearchQuery,
		)

	private val activeDisplayOptions = combine(
		shelfType,
		displayPreferences.state(favouriteSpace),
	) { type, state -> state.getValue(type) }.distinctUntilChanged()

	private val displayState = combine(
		searchQuery.filterNotNull(),
		shelfType,
		effectiveListLimit,
		displayPreferences.state(favouriteSpace),
		fromBottom,
	) { query, type, pageLimit, preferences, bottom ->
		DisplayState(query, type, pageLimit, preferences.getValue(type), bottom)
	}

	private val displayAndEnrichment = combine(displayState, cardEnrichment, cardEnrichmentEpoch) { display, enrichment, _ ->
		display to enrichment
	}

	private val effectiveFilters = combine(
		quickFilter.appliedOptions,
		shelfType,
		sourceFilterState,
	) { localFilters, type, sourceSelections ->
		mergeSourceFilters(
			localFilters = localFilters,
			type = type,
			sourceSelections = if (isLocalShelf) emptyMap() else sourceSelections,
		)
	}.combineWithSettings().stateIn(
		viewModelScope + Dispatchers.Default,
		SharingStarted.Eagerly,
		mergeSourceFilters(
			localFilters = if (settings.isNsfwContentDisabled) {
				quickFilter.appliedOptions.value + ListFilterOption.SFW
			} else quickFilter.appliedOptions.value,
			type = shelfType.value,
			sourceSelections = if (isLocalShelf) emptyMap() else sourceFilterState.value,
		),
	)

	internal fun scrollScope(): ScrollScope? {
		if (isContextSearch || !rawSearchQuery.value.isNullOrBlank() || fromBottom.value || isSimilarTitleScanActive) return null
		val group = effectiveFilters.value.filterIsInstance<ListFilterOption.Group>().firstOrNull()
		return ScrollScope(favouriteSpace, categoryId, shelfType.value.name + "/" + (group?.name ?: "ALL"))
	}

	internal fun recentPageKey(setId: Long): RecentFavouritePages.Key? {
		if (favouriteSpace != FavouriteSpace.NORMAL || categoryId < NO_ID || scrollScope() == null) return null
		val type = shelfType.value
		return RecentFavouritePages.Key(favouriteSpace, categoryId, setId, type,
			displayPreferences.current(type, favouriteSpace), effectiveFilters.value)
	}

	private val selectionContext = combine(
		rawSearchQuery.filterNotNull(),
		shelfType,
		effectiveFilters,
		activeSetCategoryIds.filterNotNull(),
		similarTitleScanState,
	) { query, type, filters, categoryIds, scan ->
		SelectionContext(query.trim(), type, filters, categoryIds, scan.takeIf { type == FavouriteContentType.MANGA })
	}.distinctUntilChanged()

	internal val selectionContextChanges = listWorkScope.observeWhileActive(selectionContext).distinctUntilChanged().map { Unit }

	override val listMode: StateFlow<ListMode> = activeDisplayOptions
		.map { it.listMode }
		.stateIn(
			viewModelScope + Dispatchers.Default,
			SharingStarted.Eagerly,
			displayPreferences.current(shelfType.value, favouriteSpace).listMode,
		)

	override val gridScale: StateFlow<Float> = activeDisplayOptions
		.map { it.gridSize / 100f }
		.stateIn(
			viewModelScope + Dispatchers.Default,
			SharingStarted.Eagerly,
			displayPreferences.current(shelfType.value, favouriteSpace).gridSize / 100f,
		)

	override val gridColumns: StateFlow<Int?> = activeDisplayOptions
		.map { it.gridColumns as Int? }
		.stateIn(
			viewModelScope + Dispatchers.Default,
			SharingStarted.Eagerly,
			displayPreferences.current(shelfType.value, favouriteSpace).gridColumns,
		)

	val sortOrder: StateFlow<ListSortOrder?> = when (categoryId) {
		DOWNLOADED_FAVOURITES_CATEGORY_ID,
		LOCAL_FAVOURITES_CATEGORY_ID,
		-> navigation.downloadedOrder(favouriteSpace)
		NO_ID, PRIVATE_IN_PROGRESS_CATEGORY_ID, PRIVATE_COMPLETED_CATEGORY_ID ->
			if (favouriteSpace == FavouriteSpace.PRIVATE) {
				navigation.privateAllOrder
			} else {
				settings.observeAsFlow(AppSettings.KEY_FAVORITES_ORDER) { allFavoritesSortOrder }
					.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, settings.allFavoritesSortOrder)
			}
		else -> repository.observeCategory(categoryId, favouriteSpace)
			.withErrorHandling()
			.map { it?.order }
			.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)
	}

	val pinnedIds: StateFlow<List<Long>> = settings.observeAsFlow(
		AppSettings.KEY_FAVORITES_PINNED + pinnedPreferenceId,
	) { getPinnedFavourites(pinnedPreferenceId) }.stateIn(
		viewModelScope + Dispatchers.Default,
		SharingStarted.Eagerly,
		settings.getPinnedFavourites(pinnedPreferenceId),
	)

	val pinnedGroupIds: StateFlow<List<Long>> = settings.observeAsFlow(
		AppSettings.KEY_FAVORITES_PINNED + groupPinnedPreferenceId,
	) { getPinnedFavourites(groupPinnedPreferenceId) }.stateIn(
		viewModelScope + Dispatchers.Default,
		SharingStarted.Eagerly,
		settings.getPinnedFavourites(groupPinnedPreferenceId),
	)

	private val pageContext = combine(selectionContext, sortOrder.filterNotNull(), fromBottom) { selection, order, bottom ->
		Triple(selection, order, bottom)
	}.distinctUntilChanged().onEach { (selection, _, _) ->
		isPaginationReady.set(false)
		if (selection.scan != null) {
			limit.value = PAGE_SIZE
			databaseWindow.value = DATABASE_WINDOW_INITIAL
		}
	}

	val isLibraryGroupingAvailable: Boolean
		get() = shelfType.value.supportsGroups &&
			categoryId != DOWNLOADED_FAVOURITES_CATEGORY_ID &&
			categoryId != LOCAL_FAVOURITES_CATEGORY_ID

	val hasLibraryGroups: Boolean
		get() = libraryGroups.value.isNotEmpty()

	override val content: StateFlow<List<ListModel>> = if (isContextSearchExpired) {
		MutableStateFlow(listOf(EmptyState(0, R.string.favourite_search_expired, 0, R.string.back)))
	} else combine(
		combine(observeFavorites(), libraryGroupsRepository.observeGroups(favouriteSpace), pinnedGroupIds) { items, groups, groupPins ->
			libraryGroups.value = groups
			Triple(items, groups, groupPins)
		},
		combine(
			observeListModeWithTriggers(),
			quickFilter.sourceMetadataReady,
		) { mode, _ -> mode },
		combine(
			refreshTrigger,
			settings.observeAsFlow(AppSettings.KEY_TIPS_CLOSED) { isTipEnabled(TIP_UI_SCALING) },
		) { _, visible -> visible },
		pinnedIds,
		combine(displayAndEnrichment, similarTitleScanState) { displayAndCard, scan ->
			displayAndCard to scan
		},
	) contentTransform@{ listGroupsAndPins, _, scalingTip, pinned, displayAndCardAndScan ->
		val (page, allGroups, groupPins) = listGroupsAndPins
		val (list, filters, categoryIds, queryWindow, bottom) = page
		val (displayAndCardEnrichment, scanState) = displayAndCardAndScan
		val (display, currentCardEnrichment) = displayAndCardEnrichment
		if (scanState != null && display.type == FavouriteContentType.MANGA) {
			append.finish()
			val scanned = searchMatcher.filter(scanState.mangas, display.query, noteAccess)
			val enrichmentKey = cardEnrichmentKey(
				display = display,
				manga = scanned,
				includeDownloaded = usesSpaceScopedDownloadStatus && display.options.showDownloaded,
				similarTitleScan = true,
			)
			scheduleCardEnrichment(enrichmentKey)
			val knownCardIds = reusableCardMetadataIds(
                currentCardEnrichment?.key?.context, enrichmentKey.context,
                currentCardEnrichment?.key?.ids.orEmpty(), enrichmentKey.ids,
                currentCardEnrichment?.key?.legacyNovelIds.orEmpty(), enrichmentKey.legacyNovelIds,
            )
			val header = ListHeader(
				textRes = R.string.library_scan_results_title,
				buttonTextRes = R.string.library_scan_back_to_favourites,
				payload = SimilarTitleScanHeaderPayload,
				badge = "${scanState.mangas.size}",
				buttonStyle = ListHeader.ButtonStyle.OUTLINED,
			)
			if (scanned.isEmpty()) {
				return@contentTransform listOf(header, FavouriteEmptyReason.SIMILAR_TITLES.row())
			}
			val mapped = scanned.mapList(
				display.options.listMode,
				emptySet(),
				emptyList(),
				false,
				display.query.isNotBlank(),
				display.options,
				emptyList(),
				emptyList(),
				currentCardEnrichment?.snapshot ?: emptyCardSnapshot,
				if (display.options.showDownloaded) currentCardEnrichment?.downloadedIds else null,
				knownCardIds,
				if (currentCardEnrichment?.downloadedIds != null) knownCardIds else emptySet(),
			)
			return@contentTransform listOf(header) + mapped
		}
		val groupsOnly = ListFilterOption.Group.ONLY in filters
		val ungrouped = ListFilterOption.Group.UNGROUPED in filters
		val activeGroups = if (!ungrouped && display.type.supportsGroups && (groupsOnly || isLibraryGroupingAvailable)) {
			allGroups.groupsInScope(favouriteSpace, categoryIds, ListFilterOption.SFW in filters)
		} else {
			emptyList()
		}
		val currentWindow = effectiveDatabaseWindow.value
		// A new display limit can arrive before Room has emitted the corresponding window.
		if (queryWindow != currentWindow || display.limit != limit.value ||
			bottom != display.fromBottom || bottom != fromBottom.value
		) return@contentTransform null
		val candidates = if (list.size <= currentWindow) list else list.take(currentWindow)
		val canonicalCandidates = separateLocalFromFavourites(candidates)
		val hasDownloadedFilter = isDownloadedShelf || ListFilterOption.Downloaded in filters
		val hasNotDownloadedFilter = filters.any {
			it is ListFilterOption.Inverted && it.option == ListFilterOption.Downloaded
		}
		val filterDownloadedIds = when {
			usesIndexedDownloadedShelf && !groupsOnly -> canonicalCandidates.mapTo(HashSet()) { it.id }
			usesSpaceScopedDownloadStatus && (hasDownloadedFilter || hasNotDownloadedFilter) ->
				downloadedContentClassifier.getKnownDownloadedIds(favouriteSpace, canonicalCandidates.map { it.id })
			else -> null
		}
		val statusFiltered = when {
			filterDownloadedIds == null -> canonicalCandidates
			hasDownloadedFilter -> canonicalCandidates.filter { it.id in filterDownloadedIds }
			hasNotDownloadedFilter -> canonicalCandidates.filterNot { it.id in filterDownloadedIds }
			else -> canonicalCandidates
		}
		val excluded = if (ungrouped) allGroups.groupedIds(favouriteSpace) else emptySet()
		val typed = statusFiltered.filter { manga -> display.type.includes(manga.isNovelContent) && manga.id !in excluded }
		val searched = searchWithLibraryGroups(typed, display.query, activeGroups, bottom)
		if (groupsOnly) {
			val cards = activeGroups.matchingGroupCards(
				matchingIds = searched.asSequence().map { it.id },
				includePlacements = categoryId >= NO_ID && filters.all { it == ListFilterOption.SFW || it == ListFilterOption.Group.ONLY },
				query = display.query.trim(),
				pins = groupPins,
				fromBottom = bottom,
				limit = display.limit,
			)
			maybeExpandDatabaseWindow(candidates.size, cards.size, minOf(display.limit, activeGroups.size))
			if (queryWindow == databaseWindow.value && display.limit == limit.value) {
				append.finish()
				isPaginationReady.set(cards.size >= display.limit && display.limit < activeGroups.size)
			}
			if (cards.isEmpty()) {
				val message = if (display.type.supportsGroups) R.string.favorites_no_groups else R.string.favorites_no_novel_groups
				return@contentTransform listOfNotNull(quickFilter.filterItem(filters), FavouriteEmptyReason.FILTERED.row(message))
			}
			val pinnedSet = groupPins.toSet()
			return@contentTransform buildList<ListModel> {
				quickFilter.filterItem(filters)?.let(::add)
				cards.mapTo(this) { it.toUiModel(display.options, it.id in pinnedSet) }
			}
		}
		val byMember = activeGroups.groupsByMember()
		val visible = searched.takeGroupPage(display.limit, byMember, bottom) { it.id }
		maybeExpandDatabaseWindow(candidates.size, visible.size, display.limit)
		val enrichmentKey = cardEnrichmentKey(
			display = display,
			manga = visible,
			includeDownloaded = usesSpaceScopedDownloadStatus &&
				display.options.showDownloaded && filterDownloadedIds == null,
			similarTitleScan = false,
		)
		scheduleCardEnrichment(enrichmentKey)
		val knownCardIds = reusableCardMetadataIds(
            currentCardEnrichment?.key?.context, enrichmentKey.context,
            currentCardEnrichment?.key?.ids.orEmpty(), enrichmentKey.ids,
            currentCardEnrichment?.key?.legacyNovelIds.orEmpty(), enrichmentKey.legacyNovelIds,
        )
        val cardSnapshot = currentCardEnrichment?.snapshot ?: emptyCardSnapshot
        val downloadedIds = when {
            !usesSpaceScopedDownloadStatus || !display.options.showDownloaded -> null
            filterDownloadedIds != null -> filterDownloadedIds
            else -> currentCardEnrichment?.downloadedIds
        }
        val knownDownloadedIds = when {
            filterDownloadedIds != null -> enrichmentKey.ids.toSet()
            downloadedIds != null -> knownCardIds
            else -> emptySet()
        }
		val rows = visible.mapList(
			display.options.listMode,
			filters,
			pinned.takeIfDefaultState(filters),
			scalingTip,
			display.query.isNotBlank(),
			display.options,
			activeGroups,
			groupPins,
			cardSnapshot,
			downloadedIds,
			knownCardIds,
			knownDownloadedIds,
			byMember,
		)
		// Completing a request is independent of whether DiffUtil has new cards to show.
		if (display.limit == limit.value && queryWindow == databaseWindow.value) {
			append.finish()
			isPaginationReady.set(visible.size == display.limit)
		}
		rows
	}.filterNotNull().combine(contentTypeStore.shelfFilter(favouriteSpace)) { rows, filter ->
		if (filter == FavouriteShelfFilter.BOTH || rows.lastOrNull() !is EmptyState) rows else rows.map {
			if (it !is EmptyState) return@map it
			it.forShelf(filter)
		}
	}.let { rows ->
		if (favouriteSpace != FavouriteSpace.NORMAL || isContextSearch || categoryId < NO_ID) {
			append.observe(rows, pageContext)
		} else PrivateFavouritesIsolation.searchRevision.flatMapLatest { revision ->
			// A Normal page can outlive a transfer to Private. Restart the query with the new
			// visibility proof, including when a previously hidden neighbour becomes active.
			if (revision.mutations != 0) return@flatMapLatest kotlinx.coroutines.flow.emptyFlow()
			if (similarTitleScanState.value?.visibility != revision) similarTitleScanState.value = null
			append.observe(rows, pageContext.map { it to revision }).distinctUntilChanged()
				.map { DiscoveryVisibilityList(revision, it) }
		}
	}.distinctUntilChanged().catch {
		emit(listOf(it.toErrorState(canRetry = true)))
	}.onStart { observeViewport() }.let(listWorkScope::whileActive)
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState))

	fun setWorkActive(active: Boolean) {
		if (isContextSearchExpired) return
		if (active && !opened) {
			opened = true
			onFirstExposure()
		}
		listWorkScope.setActive(active)
	}

	internal fun updateVisibleCards(ids: List<Long>) {
		if (visibleCards == ids) return
		visibleCards = ids
		if (hasDeferredMetadata) viewportChanges.trySend(Unit)
	}

	fun retryPage(button: ButtonFooter) = append.retry(button)

	override fun onRefresh() {
		invalidateCardEnrichment()
		refreshTrigger.value = Any()
	}

	override fun onRetry() = onRefresh()

	/**
	 * Downloaded shelf entries come from persisted indexes, never from a
	 * filesystem scan during list rendering. If an index row was lost, the downloaded file is
	 * invisible here even though it still exists on disk. Opening the shelf is a deliberate user
	 * action, so it may trigger maintenance (throttled process-wide); the empty state's action
	 * forces the same maintenance without the throttle. The shelf rescan runs the full download
	 * maintenance — ownership repair and missing-folder reconciliation, the same work as the
	 * Settings action — plus a local index rebuild only when its version requires one.
	 * A folder deleted in a file manager is therefore noticed here; a renamed folder is still
	 * treated as missing plus rediscovery, exactly as before.
	 */
	fun onDownloadedShelfOpened() {
		val now = SystemClock.elapsedRealtime()
		if (now - lastDownloadedReindexAtElapsedRealtime < DOWNLOADED_REINDEX_THROTTLE_MS) return
		rescanDownloadedShelf()
	}

	fun onEmptyActionClick(item: EmptyState) {
		// Ignore a replaced row, but allow a loading or retry footer after it.
		if (item !in content.value) return
		when (item.reason as? FavouriteEmptyReason) {
			FavouriteEmptyReason.FILTERED -> clearFilter()
			FavouriteEmptyReason.DOWNLOADS -> rescanDownloadedShelf()
			FavouriteEmptyReason.SIMILAR_TITLES -> exitSimilarTitleScanMode()
			FavouriteEmptyReason.SEARCH, FavouriteEmptyReason.SHELF, null -> Unit
		}
	}

	private fun rescanDownloadedShelf() {
		lastDownloadedReindexAtElapsedRealtime = SystemClock.elapsedRealtime()
		viewModelScope.launch(Dispatchers.IO) {
			runCatchingCancellable {
				downloadMaintenance.run()
				localMangaIndex.rebuildIfRequired()
			}
				.onFailure { it.printStackTraceDebug() }
			onRefresh()
		}
	}

	override fun setFilterOption(option: ListFilterOption, isApplied: Boolean) {
		if (option is ListFilterOption.Source) {
			if (isLocalShelf) return
			sourceFilterStore.set(
				shelfType.value,
				option.mangaSource.name,
				isApplied,
				favouriteSpace,
			)
		} else {
			quickFilter.setFilterOption(option, isApplied)
		}
	}

	override fun toggleFilterOption(option: ListFilterOption) {
		if (option is ListFilterOption.Source) {
			if (isLocalShelf) return
			val type = shelfType.value
			val isSelected = option.mangaSource.name in sourceFilterState.value[type].orEmpty()
			sourceFilterStore.set(type, option.mangaSource.name, !isSelected, favouriteSpace)
		} else {
			quickFilter.toggleFilterOption(option)
		}
	}

	override fun clearFilter() {
		quickFilter.clearFilter()
		if (!isLocalShelf) sourceFilterStore.clear(shelfType.value, favouriteSpace)
	}

	fun dismissScalingTip() {
		settings.closeTip(TIP_UI_SCALING)
	}

	val isSimilarTitleScanAvailable: Boolean
		get() = shelfType.value == FavouriteContentType.MANGA &&
			categoryId != DOWNLOADED_FAVOURITES_CATEGORY_ID &&
			categoryId != LOCAL_FAVOURITES_CATEGORY_ID &&
			(categoryId == NO_ID || categoryId > 0L)

	val isSimilarTitleScanActive: Boolean
		get() = isSimilarTitleScanAvailable && similarTitleScanState.value != null

	suspend fun enterSimilarTitleScanMode(): Int = withContext(Dispatchers.Default) {
		require(isSimilarTitleScanAvailable) { "Similar-title scan is unavailable for this shelf" }
		val visibility = PrivateFavouritesIsolation.searchRevision.value
		val candidates = libraryDuplicateScanUseCase.scan(categoryId, favouriteSpace)
		val mangas = candidates
			.flatMap { it.mangas }
			.distinctBy { it.id }
		val scan = SimilarTitleScanState(mangas, candidates.size, visibility)
		if (favouriteSpace == FavouriteSpace.NORMAL) {
			if (!PrivateFavouritesIsolation.publishIfCurrent(visibility) { similarTitleScanState.value = scan }) return@withContext 0
		} else similarTitleScanState.value = scan
		mangas.size
	}

	fun exitSimilarTitleScanMode() {
		similarTitleScanState.value = null
		invalidateCardEnrichment()
	}

	suspend fun createLibraryGroup(title: String, mangaIds: Collection<Long>): Long = withContext(Dispatchers.Default) {
		libraryGroupsRepository.createGroup(title = title, mangaIds = mangaIds, space = favouriteSpace)
	}

	fun getLibraryGroupsForAdd(): List<LibraryGroup> {
		val pinOrder = pinnedGroupIds.value.withIndex().associate { (index, id) -> id to index }
		return libraryGroups.value.sortedWith(
			compareBy<LibraryGroup> { pinOrder[it.id] ?: Int.MAX_VALUE }
				.thenBy { it.title.lowercase() }
				.thenBy { it.id },
		)
	}

	fun getLibraryGroupConflicts(targetGroupId: Long, mangaIds: Set<Long>): List<LibraryGroup> =
		libraryGroups.value.filter { group ->
			group.id != targetGroupId && group.memberIds.any { it in mangaIds }
		}

	suspend fun addToLibraryGroup(
		groupId: Long,
		mangaIds: Collection<Long>,
		moveFromExistingGroups: Boolean,
	): LibraryGroupAddResult = withContext(Dispatchers.Default) {
		libraryGroupsRepository.addMembers(
			groupId = groupId,
			mangaIds = mangaIds,
			moveFromExistingGroups = moveFromExistingGroups,
			space = favouriteSpace,
		)
	}

	suspend fun getLibraryGroupPlacementCategories(): List<FavouriteCategory> = withContext(Dispatchers.Default) {
		repository.observeCategories(favouriteSpace).first()
	}

	suspend fun setLibraryGroupCategories(groupId: Long, categoryIds: Collection<Long>) =
		withContext(Dispatchers.Default) {
			libraryGroupsRepository.replaceCategories(groupId, categoryIds, favouriteSpace)
		}

	suspend fun getLibraryGroupManageItems(groupId: Long): Pair<LibraryGroup, List<LibraryGroupManageItem>>? =
		withContext(Dispatchers.Default) {
			val group = libraryGroupsRepository.getGroup(groupId, favouriteSpace) ?: return@withContext null
			val items = group.members.mapNotNull { member ->
				mangaDataRepository.findMangaById(member.mangaId, withChapters = false)?.let { manga ->
					LibraryGroupManageItem(member, manga)
				}
			}
			group to items
		}

	suspend fun updateLibraryGroup(groupId: Long, title: String, coverUrl: String?) = withContext(Dispatchers.Default) {
		libraryGroupsRepository.updateGroup(groupId, title, coverUrl, favouriteSpace)
	}

	suspend fun deleteLibraryGroup(groupId: Long) = withContext(Dispatchers.Default) {
		libraryGroupsRepository.deleteGroup(groupId, favouriteSpace)
	}

	suspend fun removeLibraryGroupMember(groupId: Long, mangaId: Long) = withContext(Dispatchers.Default) {
		libraryGroupsRepository.removeMember(groupId, mangaId, favouriteSpace)
	}

	suspend fun reorderLibraryGroup(groupId: Long, orderedMangaIds: List<Long>) = withContext(Dispatchers.Default) {
		libraryGroupsRepository.reorder(groupId, orderedMangaIds, favouriteSpace)
	}

	suspend fun getAllSelectableIds(): Set<Long>? = withContext(Dispatchers.Default) {
		if (isContextSearchExpired) return@withContext emptySet()
		val scope = selectionContext.first()
		val ids = if (scope.scan != null) {
			searchMatcher.filter(scope.scan.mangas, scope.query, noteAccess).mapTo(LinkedHashSet()) { it.id }
		} else {
			querySelectableIds(scope)
		}
		ids.takeIf { selectionContext.first() == scope }
	}

	internal suspend fun categoryRefreshIds(): Set<Long>? = withContext(Dispatchers.Default) {
		if (isContextSearch) return@withContext null
		val scope = selectionContext.first()
		// Refresh the category, including collapsed groups and pages beyond the viewport.
		val filters = scope.filters.filterTo(mutableSetOf()) { it == ListFilterOption.SFW }
		if (isDownloadedShelf) filters.add(ListFilterOption.Downloaded)
		val ids = querySelectableIds(scope.copy(query = "", filters = filters, scan = null), includeGrouped = true)
		ids.takeIf { selectionContext.first() == scope }
	}

	private suspend fun querySelectableIds(scope: SelectionContext, includeGrouped: Boolean = false): Set<Long> {
		if (ListFilterOption.Group.ONLY in scope.filters) return emptySet()
		val ungrouped = ListFilterOption.Group.UNGROUPED in scope.filters
		val excluded = if (ungrouped) libraryGroupsRepository.observeGroups(favouriteSpace).first().groupedIds(favouriteSpace) else emptySet()
		val filters = systemShelfFilters(scope.filters - ListFilterOption.Group.UNGROUPED)
		if (usesIndexedDownloadedShelf) {
			val entries = repository.getDownloadedEntries(favouriteSpace, filters)
				.filter { it.mangaId !in excluded && scope.type.includes(MangaSource(it.source).isNovelSource) }
			return searchMatcher.matchingIds(entries, scope.query, noteAccess)
		}
		val order = sortOrder.filterNotNull().first()
		val queryFilters = scopeDownloadStatusFilters(filters)
		val allItems = when (categoryId) {
			DOWNLOADED_FAVOURITES_CATEGORY_ID -> repository.observeAll(
				order = order,
				filterOptions = queryFilters,
				limit = Int.MAX_VALUE,
				space = favouriteSpace,
			).first()
			LOCAL_FAVOURITES_CATEGORY_ID -> repository.observeAll(
				order = order,
				filterOptions = localShelfFilters(filters),
				limit = Int.MAX_VALUE,
				space = favouriteSpace,
			).first()
			NO_ID -> repository.observeInCategories(
				categoryIds = scope.categoryIds.orEmpty(), order = order, filters = queryFilters,
				limit = Int.MAX_VALUE, pinned = emptyList(), space = favouriteSpace,
			).first()
			PRIVATE_IN_PROGRESS_CATEGORY_ID, PRIVATE_COMPLETED_CATEGORY_ID -> repository.observeAll(
				order = order,
				filterOptions = queryFilters,
				limit = Int.MAX_VALUE,
				space = favouriteSpace,
			).first()
			else -> repository.observeAll(
				categoryId = categoryId,
				order = order,
				filterOptions = queryFilters,
				limit = Int.MAX_VALUE,
				space = favouriteSpace,
			).first()
		}
		val canonicalItems = separateLocalFromFavourites(allItems)
		val scopedItems = if (usesSpaceScopedDownloadStatus) {
			val hasDownloadedFilter = isDownloadedShelf || ListFilterOption.Downloaded in filters
			val hasNotDownloadedFilter = filters.any {
				it is ListFilterOption.Inverted && it.option == ListFilterOption.Downloaded
			}
			if (hasDownloadedFilter || hasNotDownloadedFilter) {
				val downloadedIds = downloadedContentClassifier.getKnownDownloadedIds(
					favouriteSpace,
					canonicalItems.map { it.id },
				)
				if (hasDownloadedFilter) {
					canonicalItems.filter { it.id in downloadedIds }
				} else {
					canonicalItems.filterNot { it.id in downloadedIds }
				}
			} else {
				canonicalItems
			}
		} else {
			canonicalItems
		}
		val typed = scopedItems.filter { manga -> scope.type.includes(isNovelContent(manga)) && manga.id !in excluded }
		if (includeGrouped) return typed.mapTo(LinkedHashSet()) { it.id }
		val groups = if (!ungrouped && scope.type.supportsGroups && isLibraryGroupingAvailable) {
			libraryGroups.value.groupsInScope(favouriteSpace, scope.categoryIds.orEmpty(), ListFilterOption.SFW in filters)
		} else emptyList()
		val matched = searchWithLibraryGroups(typed, scope.query, groups)
		val hiddenGroupMembers = groups.flatMapTo(HashSet()) { it.memberIds }
		return matched.mapNotNullTo(LinkedHashSet(matched.size)) {
			it.id.takeUnless(hiddenGroupMembers::contains)
		}
	}

	internal suspend fun resolveSelectedManga(ids: Set<Long>, loaded: Set<Manga>): Set<Manga>? =
		withContext(Dispatchers.Default) {
			val byId = loaded.associateByTo(HashMap()) { it.id }
			val missing = ids - byId.keys
			for (manga in mangaDataRepository.findMangaByIds(missing)) byId[manga.id] = manga
			val selected = ids.mapNotNullTo(LinkedHashSet(ids.size), byId::get)
			selected.takeIf { it.size == ids.size }
		}

	private data class SelectionContext(
		val query: String,
		val type: FavouriteContentType,
		val filters: Set<ListFilterOption>,
		val categoryIds: List<Long>?,
		val scan: SimilarTitleScanState?,
	)

	fun markAsRead(items: Set<Manga>) {
		launchLoadingJob(Dispatchers.Default) {
			markAsReadUseCase(items, favouriteSpace)
			onRefresh()
		}
	}

	fun removeFromFavourites(ids: Set<Long>) {
		if (ids.isEmpty()) return
		launchJob {
			removeFromFavouritesAndWait(ids)
		}
	}

	/**
	 * Awaitable variant used by compound operations such as "remove + downloaded files". Keeping the
	 * database step in the same coroutine prevents the UI from reporting success while the title is
	 * still present in Normal/Private membership.
	 */
	suspend fun removeFromFavouritesAndWait(ids: Set<Long>) {
		if (ids.isEmpty()) return
		withContext(Dispatchers.Default) {
			// The trash action removes the title from the whole active library. Category membership is
			// edited independently through the Categories action/checkboxes.
			val handle = repository.removeFromFavourites(ids, favouriteSpace)
			libraryGroupsRepository.repairInvalidGroups(favouriteSpace)
			onActionDone.call(ReversibleAction(R.string.removed_from_favourites, handle))
		}
	}

	internal val hasNextPage get() = isPaginationReady.get() || append.pending

	fun requestMoreItems() {
		if (append.pending) return
		if (!isPaginationReady.compareAndSet(true, false)) return
		val currentLimit = limit.value
		val pageStep = if (loadingMode.value == FavouriteListLoadingMode.FULL) {
			// Full/continuous mode advances more aggressively but keeps each DB/list window bounded.
			when {
				currentLimit < PAGINATION_MEDIUM_THRESHOLD -> PAGE_SIZE * 2
				currentLimit < PAGINATION_LARGE_THRESHOLD -> PAGE_SIZE * 4
				else -> PAGE_SIZE * 8
			}
		} else {
			when {
				currentLimit < PAGINATION_MEDIUM_THRESHOLD -> PAGE_SIZE
				currentLimit < PAGINATION_LARGE_THRESHOLD -> PAGE_SIZE * 2
				else -> PAGE_SIZE * 4
			}
		}
		val nextLimit = (currentLimit.toLong() + pageStep)
			.coerceAtMost(Int.MAX_VALUE.toLong())
			.toInt()
		if (nextLimit == currentLimit) {
			isPaginationReady.set(true)
			return
		}
		append.start()
		limit.value = nextLimit

		// Keep only a small runway ahead of the visible models. This prevents a 6k+ library from being
		// pulled into memory at once while still making fast flings much less likely to hit a dry end.
		val preferredWindow = (nextLimit.toLong() + pageStep * 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
		if (databaseWindow.value < preferredWindow) {
			databaseWindow.value = preferredWindow
		}
	}

	fun requestBottomPage(): Boolean {
		if (fromBottom.value) return false
		isPaginationReady.set(false)
		limit.value = PAGE_SIZE
		databaseWindow.value = DATABASE_WINDOW_INITIAL
		fromBottom.value = true
		return true
	}

	fun requestTopPage(): Boolean {
		if (!fromBottom.value) return false
		isPaginationReady.set(false)
		limit.value = PAGE_SIZE
		databaseWindow.value = DATABASE_WINDOW_INITIAL
		fromBottom.value = false
		return true
	}


	private suspend fun searchWithLibraryGroups(
		items: List<Manga>,
		query: String,
		groups: List<LibraryGroup>,
		fromBottom: Boolean = false,
	): List<Manga> {
		val searched = searchMatcher.filter(items, query, noteAccess)
		if (query.isBlank() || groups.isEmpty()) return searched
		if (fromBottom) {
			val matches = searched.mapTo(HashSet()) { it.id }
			for (group in groups) {
				if (group.title.contains(query, ignoreCase = true)) matches.addAll(group.memberIds)
			}
			return items.filter { it.id in matches }
		}
		val byId = items.associateBy { it.id }
		val seen = searched.mapTo(HashSet(searched.size)) { it.id }
		val result = ArrayList<Manga>(searched.size + groups.size)
		result += searched
		for (group in groups) {
			if (!group.title.contains(query, ignoreCase = true)) continue
			for (member in group.members) {
				val manga = byId[member.mangaId] ?: continue
				if (seen.add(manga.id)) result += manga
				break
			}
		}
		return result
	}

	private fun LibraryGroup.isExplicitlyPlacedHere(): Boolean =
		categoryId != NO_ID && categoryIds.isNotEmpty() && categoryId in categoryIds

	private fun explicitGroupsForRender(
		groups: List<LibraryGroup>,
		filters: Set<ListFilterOption>,
		isSearchActive: Boolean,
	): List<LibraryGroup> {
		if (filters.any { it != ListFilterOption.SFW }) return emptyList()
		val query = searchQuery.value?.trim() ?: return emptyList()
		return groups.filter { group ->
			group.isExplicitlyPlacedHere() &&
				(!isSearchActive || group.title.contains(query, ignoreCase = true))
		}
	}

	private fun scheduleCardEnrichment(key: CardEnrichmentKey) {
		synchronized(cardEnrichmentGate) {
			if (key.revision != cardEnrichmentRevision.get()) return
			requestedKey = key
			if (key.ids.isEmpty()) {
				cardEnrichmentJob?.cancel()
				cardEnrichmentJob = null
				pendingCardEnrichmentRequest = null
				// No visible IDs remain: the previous key cannot be treated as fresh if they return.
				// Clearing here is safe; warm resume with visible IDs retains its last snapshot.
				cardEnrichment.value = null
				deferredIds.clear()
				hasDeferredMetadata = false
				return
			}
			if (pendingCardEnrichmentRequest?.key == key) return
			if (pendingCardEnrichmentRequest != null) {
				cardEnrichmentJob?.cancel()
				pendingCardEnrichmentRequest = null
			}

			val viewport = visibleCards
			val previous = cardEnrichment.value?.takeIf { cached ->
				cached.key.context == key.context && (cached.key.revision == key.revision || viewport != null)
			}
			if (previous?.key == key) {
				requestedKey = previous.key
				if (!hasDeferredMetadata || viewport.orEmpty().none { it in deferredIds }) return
			}
			val (queryIds, replace) = cardRefresh(
				previous?.key?.ids.orEmpty(), key.ids, previous?.key?.legacyNovelIds.orEmpty(), key.legacyNovelIds,
				viewport.orEmpty(), deferredIds,
			)

			val request = CardEnrichmentRequest(key)
			pendingCardEnrichmentRequest = request
			cardEnrichmentJob = listWorkScope.launch(Dispatchers.IO) {
				val work = PerformanceDiagnostics.begin("work", "favourites_card_enrichment")
				var outcome = "complete"
				try {
					val deltaSnapshot = PerformanceDiagnostics.measure("repository", "favourites_history_unread") {
						unreadCounter.getSnapshot(
							mangaIds = queryIds,
							includeUnread = key.includeUnread ||
								key.context.progressMode == org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode.CHAPTERS_READ,
							space = favouriteSpace,
							legacyNovelIds = key.legacyNovelIds.intersect(queryIds.toSet()),
						)
					}
					val snapshot = previous?.snapshot?.merge(deltaSnapshot, replace) ?: deltaSnapshot
					val deltaDownloadedIds = if (key.includeDownloaded) {
						PerformanceDiagnostics.measure("repository", "favourites_download_state") {
							downloadedContentClassifier.getKnownDownloadedIds(favouriteSpace, queryIds)
						}
					} else null
					val downloadedIds = when {
						!key.includeDownloaded -> null
						previous == null -> deltaDownloadedIds.orEmpty()
						else -> updatedDownloads(previous.downloadedIds.orEmpty(), deltaDownloadedIds.orEmpty(), replace)
					}
					// The history handoff is also generation-owned: never publish from cancelled work.
					coroutineContext.ensureActive()
					synchronized(cardEnrichmentGate) {
						if (canPublishCardEnrichment(
								key.revision, cardEnrichmentRevision.get(),
								pendingCardEnrichmentRequest === request, coroutineContext.isActive,
						)) {
							if (previous == null) deferredIds.clear() else deferredIds.removeAll(replace)
							hasDeferredMetadata = deferredIds.isNotEmpty()
							detailsNavigationCache.updateHistory(queryIds.takeLast(16), favouriteSpace, snapshot::getHistory)
							cardEnrichment.value = CardEnrichment(key, snapshot, downloadedIds)
							pendingCardEnrichmentRequest = null
							// A scroll during the query may have exposed a different batch.
							if (hasDeferredMetadata && visibleCards.orEmpty().any { it in deferredIds }) viewportChanges.trySend(Unit)
						} else {
							outcome = "stale_generation_discard"
						}
					}
				} catch (error: Throwable) {
					outcome = if (error is kotlinx.coroutines.CancellationException) "cancel" else "failure"
					throw error
				} finally {
					PerformanceDiagnostics.end(work, outcome)
					synchronized(cardEnrichmentGate) {
						if (pendingCardEnrichmentRequest === request) pendingCardEnrichmentRequest = null
					}
				}
			}
		}
	}

	private fun invalidateCardEnrichment() {
		synchronized(cardEnrichmentGate) {
			val nextRevision = cardEnrichmentRevision.incrementAndGet()
			cardEnrichmentJob?.cancel()
			cardEnrichmentJob = null
			pendingCardEnrichmentRequest = null
			// Re-evaluate the published list without wiping last-known valid metadata.
			deferRetainedCards()
			cardEnrichmentEpoch.value = nextRevision
		}
	}

	private suspend fun List<Manga>.mapList(
		mode: ListMode,
		filters: Set<ListFilterOption>,
		pinned: List<Long>,
		isScalingTipVisible: Boolean,
		isSearchActive: Boolean,
		display: FavouriteDisplayPreferences.Options,
		groups: List<LibraryGroup>,
		pinnedGroups: List<Long>,
		cardSnapshot: FavouriteUnreadCounter.Snapshot,
		downloadedIds: Set<Long>?,
		knownCardIds: Set<Long>,
		knownDownloadedIds: Set<Long>,
		byMember: Map<Long, LibraryGroup> = emptyMap(),
	): List<ListModel> {
		val explicitGroups = explicitGroupsForRender(groups, filters, isSearchActive)
		val pinnedGroupSet = pinnedGroups.toSet()
		if (isEmpty()) {
			if (ListFilterOption.Group.UNGROUPED in filters) {
				return listOfNotNull(quickFilter.filterItem(filters), FavouriteEmptyReason.FILTERED.row(R.string.favorites_no_ungrouped))
			}
			if (explicitGroups.isNotEmpty()) {
				val pinOrder = pinnedGroups.withIndex().associate { (index, id) -> id to index }
				val result = ArrayList<ListModel>(explicitGroups.size + 2)
				if (isScalingTipVisible) result += uiScalingTip
				quickFilter.filterItem(filters)?.let(result::add)
				explicitGroups
					.sortedWith(compareBy<LibraryGroup> { pinOrder[it.id] ?: Int.MAX_VALUE }.thenBy { it.title.lowercase() })
					.mapTo(result) { group -> group.toUiModel(display, group.id in pinnedGroupSet) }
				return result
			}
			return when {
				isSearchActive -> listOfNotNull(quickFilter.filterItem(filters), FavouriteEmptyReason.SEARCH.row())
				filters.any { it != ListFilterOption.SFW } ->
					listOfNotNull(quickFilter.filterItem(filters), FavouriteEmptyReason.FILTERED.row())
				isDownloadedShelf -> listOf(FavouriteEmptyReason.DOWNLOADS.row())
				categoryId == NO_ID -> listOf(FavouriteEmptyReason.SHELF.row(R.string.you_have_not_favourites_yet))
				else -> listOf(FavouriteEmptyReason.SHELF.row())
			}
		}

		val result = ArrayList<ListModel>(size + 2)
		if (isScalingTipVisible) result += uiScalingTip
		quickFilter.filterItem(filters)?.let(result::add)
		mangaListMapper.toListModelList(
			destination = result,
			manga = this,
			mode = mode,
			flags = MangaListMapper.NO_FAVORITE or MangaListMapper.NO_PROGRESS or MangaListMapper.NO_COUNTER or MangaListMapper.NO_SAVED,
			space = favouriteSpace,
		)
		val localSaved = if (!usesSpaceScopedDownloadStatus && display.showDownloaded) {
			if (favouriteSpace == FavouriteSpace.NORMAL) localMangaIndex.normalSearchSavedIds(map { it.id })
			else downloadedContentClassifier.getKnownDownloadedIds(favouriteSpace, map { it.id })
		} else emptySet()
		val pinnedSet = pinned.toSet()
		val usePermanentStatus = settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN &&
			(mode == ListMode.GRID || mode == ListMode.COVER_ONLY)
		val libraryIds = if (usePermanentStatus) {
			repository.getMembershipIds(favouriteSpace, map { it.id })
		} else emptySet()
		val persistedPins = if (usePermanentStatus) pinnedIds.value.toSet() else pinnedSet
		for (i in result.indices) {
			val model = result[i]
			if (model !is MangaListModel) continue
			val mangaId = model.manga.id
			val isPinned = mangaId in pinnedSet
			val source = model.manga.source
			val downloadKnown = mangaId in knownDownloadedIds
			val downloadVerification = if (usesSpaceScopedDownloadStatus && display.showDownloaded) {
				when {
					!downloadKnown -> org.koitharu.kotatsu.list.ui.model.DownloadVerification.UNRESOLVED
					mangaId in downloadedIds.orEmpty() -> org.koitharu.kotatsu.list.ui.model.DownloadVerification.VERIFIED_DOWNLOADED
					else -> org.koitharu.kotatsu.list.ui.model.DownloadVerification.VERIFIED_NOT_DOWNLOADED
				}
			} else null
			val isSaved = when {
				!display.showDownloaded -> false
				usesSpaceScopedDownloadStatus -> downloadKnown && mangaId in downloadedIds.orEmpty()
				else -> mangaId in localSaved
			}
			val isLocalSource = display.showLocalSource && source.isLocal
			val languageLabel = if (display.showLanguage) source.getLanguageCode() else null
			val hasCardMetadata = mangaId in knownCardIds
			val unreadCount = if (display.showUnread && hasCardMetadata) cardSnapshot.getUnreadCountOrNull(mangaId) else null
			val hasReadingHistory = display.showContinueReading && hasCardMetadata && cardSnapshot.hasHistory(mangaId)
			val progress = if (hasCardMetadata) cardSnapshot.getProgress(mangaId, settings.progressIndicatorMode) else null
			result[i] = when (model) {
				is MangaGridModel -> model.copy(
					unreadCount = unreadCount,
					counter = unreadCount ?: 0,
					readingMetadataPending = display.showUnread && !hasCardMetadata,
					progress = progress,
					isFavorite = if (usePermanentStatus) mangaId in libraryIds else model.isFavorite,
					isSaved = isSaved,
					downloadVerification = downloadVerification,
					isPinned = mangaId in persistedPins,
					isTitleOverCover = display.titleOverCover,
					isGridSpacingIncreased = display.gridSpacingIncreased,
					isLocalSource = isLocalSource,
					languageLabel = languageLabel,
					showContinueReading = hasReadingHistory,
				)
				is MangaDetailedListModel -> model.copy(
					counter = unreadCount ?: 0,
					progress = progress,
					isSaved = isSaved,
					isPinned = isPinned,
					isLocalSource = isLocalSource,
					languageLabel = languageLabel,
					showContinueReading = hasReadingHistory,
				)
				is MangaCompactListModel -> model.copy(
					counter = unreadCount ?: 0,
					isPinned = isPinned,
					isSaved = isSaved,
					isLocalSource = isLocalSource,
					languageLabel = languageLabel,
					showContinueReading = hasReadingHistory,
				)
			}
		}
		return collapseLibraryGroups(
			models = result,
			groups = groups,
			explicitGroups = explicitGroups,
			display = display,
			pinnedGroupIds = pinnedGroups,
			elevatePinned = !isSearchActive && filters.all { it == ListFilterOption.SFW },
			byMember = byMember,
		)
	}

	private fun collapseLibraryGroups(
		models: List<ListModel>,
		groups: List<LibraryGroup>,
		explicitGroups: List<LibraryGroup>,
		display: FavouriteDisplayPreferences.Options,
		pinnedGroupIds: List<Long>,
		elevatePinned: Boolean,
		byMember: Map<Long, LibraryGroup>,
	): List<ListModel> {
		if (groups.isEmpty()) return models
		val pinnedSet = pinnedGroupIds.toSet()
		val emitted = HashSet<Long>()
		val result = ArrayList<ListModel>(models.size + explicitGroups.size + pinnedGroupIds.size)
		val firstMangaIndex = models.indexOfFirst { it is MangaListModel }.let { if (it < 0) models.size else it }
		for (index in 0 until firstMangaIndex) result += models[index]

		if (elevatePinned && pinnedGroupIds.isNotEmpty()) {
			val present = models.mapNotNullTo(HashSet()) { (it as? MangaListModel)?.id }
			val groupsById = groups.associateBy { it.id }
			for (groupId in pinnedGroupIds) {
				val group = groupsById[groupId] ?: continue
				if (group !in explicitGroups && group.members.none { it.mangaId in present }) continue
				if (emitted.add(group.id)) result += group.toUiModel(display, true)
			}
		}

		for (index in firstMangaIndex until models.size) {
			val model = models[index]
			if (model !is MangaListModel) {
				result += model
				continue
			}
			val group = byMember[model.manga.id]
			if (group == null) {
				result += model
			} else if (emitted.add(group.id)) {
				result += group.toUiModel(display, group.id in pinnedSet)
			}
		}
		for (group in explicitGroups) {
			if (emitted.add(group.id)) result += group.toUiModel(display, group.id in pinnedSet)
		}
		return result
	}

	private fun LibraryGroup.toUiModel(
		display: FavouriteDisplayPreferences.Options,
		isPinned: Boolean,
	): ListModel = when (display.listMode) {
		ListMode.COVER_ONLY, ListMode.GRID -> if (preserveModernGroupSize()) {
			LibraryGroupGridModel(
				this, isPinned, display.gridSize, display.gridSpacingIncreased,
				titleOverCover = display.titleOverCover, coverOnly = display.listMode == ListMode.COVER_ONLY,
			)
		} else {
			LibraryGroupGridModel(this, isPinned)
		}
		ListMode.LIST, ListMode.DETAILED_LIST -> LibraryGroupListModel(this, isPinned)
	}

	private fun preserveModernGroupSize() = favouriteSpace == FavouriteSpace.NORMAL &&
		settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN

	fun setPinned(ids: Set<Long>, isPinned: Boolean) {
		val current = settings.getPinnedFavourites(pinnedPreferenceId)
		val updated = if (isPinned) current + (ids - current.toSet()) else current - ids
		settings.setPinnedFavourites(pinnedPreferenceId, updated)
	}

	fun isLibraryGroupPinned(groupId: Long): Boolean = groupId in pinnedGroupIds.value

	fun setLibraryGroupPinned(groupId: Long, isPinned: Boolean) {
		val current = settings.getPinnedFavourites(groupPinnedPreferenceId)
		val updated = if (isPinned) {
			current + listOf(groupId).filterNot { it in current }
		} else {
			current - groupId
		}
		settings.setPinnedFavourites(groupPinnedPreferenceId, updated)
	}

	private data class FavouritePage(
		val items: List<Manga>,
		val filters: Set<ListFilterOption>,
		val categories: List<Long>,
		val window: Int,
		val bottom: Boolean,
	)

	private fun observeFavorites() = combine(
		sortOrder.filterNotNull(),
		effectiveFilters,
		combine(pinnedIds, fromBottom) { pinned, bottom -> pinned to bottom },
		effectiveDatabaseWindow,
		combine(
			shelfType, refreshTrigger,
			activeSetCategoryIds.filterNotNull(), downloadChanges,
		) { contentType, _, ids, _ -> contentType to ids },
	) { order, filters, pinnedAndBottom, queryLimit, scope ->
		val (contentType, setCategoryIds) = scope
		val (pinned, bottom) = pinnedAndBottom
		// Scan results already own their rows. Do not repeat a failed shelf read to display them.
		if (isSimilarTitleScanActive) {
			return@combine flowOf(FavouritePage(emptyList(), filters, setCategoryIds, queryLimit, bottom))
		}
		val configurationChanged =
			(lastSortOrder != null && lastSortOrder != order) ||
				(lastFilters != null && lastFilters != filters) ||
				(lastContentType != null && lastContentType != contentType)
		lastSortOrder = order
		lastFilters = filters
		lastContentType = contentType

		val effectiveLimit = if (configurationChanged && queryLimit != Int.MAX_VALUE) {
			limit.value = PAGE_SIZE
			databaseWindow.value = DATABASE_WINDOW_INITIAL
			DATABASE_WINDOW_INITIAL
		} else {
			queryLimit
		}
		// Query/window changes must not consume the pagination permit. requestMoreItems() owns the
		// false -> true handshake; a DB-window refresh can map to the same visible list and be dropped
		// by distinctUntilChanged(), which previously left the permit stuck false forever.
		val categoryFilters = systemShelfFilters(filters.filterNotTo(LinkedHashSet()) { it is ListFilterOption.Group })
		val queryFilters = scopeDownloadStatusFilters(categoryFilters)
		val effectivePinned = if (bottom) emptyList() else pinned.takeIfDefaultState(categoryFilters)
		val queryOrder = if (bottom) order.type.toSortOrder(!order.isAscending) else order
		val rows = if (categoryId < NO_ID && ListFilterOption.Group.ONLY in filters) {
			// Virtual shelves normally span sets. Group cards still need a member in the active set.
			val scoped = if (isDownloadedShelf) scopeDownloadStatusFilters(categoryFilters + ListFilterOption.Downloaded) else queryFilters
			repository.observeInCategories(setCategoryIds, queryOrder, scoped, effectiveLimit, effectivePinned, favouriteSpace)
		} else when (categoryId) {
			DOWNLOADED_FAVOURITES_CATEGORY_ID -> if (usesIndexedDownloadedShelf) {
				repository.observeDownloaded(queryOrder, categoryFilters, effectiveLimit, effectivePinned, favouriteSpace)
			} else {
				repository.observeAll(queryOrder, queryFilters, effectiveLimit, effectivePinned, favouriteSpace)
			}
			LOCAL_FAVOURITES_CATEGORY_ID -> repository.observeAll(
				queryOrder,
				localShelfFilters(categoryFilters),
				effectiveLimit,
				effectivePinned,
				favouriteSpace,
			)
			NO_ID -> repository.observeInCategories(setCategoryIds, queryOrder, queryFilters, effectiveLimit, effectivePinned, favouriteSpace)
			PRIVATE_IN_PROGRESS_CATEGORY_ID, PRIVATE_COMPLETED_CATEGORY_ID -> repository.observeAll(
				queryOrder,
				queryFilters,
				effectiveLimit,
				effectivePinned,
				favouriteSpace,
			)
			else -> repository.observeAll(
				categoryId,
				queryOrder,
				queryFilters,
				effectiveLimit,
				effectivePinned,
				favouriteSpace,
			)
		}
		PerformanceDiagnostics.firstResult(rows, "favourites_subscription_first_result").map {
			// Keep placements and filters paired with the Room window that produced the matches.
			FavouritePage(it, filters, setCategoryIds, effectiveLimit, bottom)
		}
	}.flattenLatest()

	/**
	 * LOCAL is a filesystem shelf, not a second favourite identity. Keep Local/import/download rows
	 * visible only on the Local shelf; every ordinary category (including All and Downloaded) renders
	 * the canonical source favourite. Physical files are still linked by DownloadedContentClassifier.
	 */
	private fun separateLocalFromFavourites(items: List<Manga>): List<Manga> =
		if (isLocalShelf) items else items.filterNot { it.isLocal }

	private fun scopeDownloadStatusFilters(filters: Set<ListFilterOption>): Set<ListFilterOption> {
		if (!usesSpaceScopedDownloadStatus) return filters
		val mangaIdColumn = if (favouriteSpace == FavouriteSpace.PRIVATE) {
			"private_favourites.manga_id"
		} else {
			"favourites.manga_id"
		}
		val scopedDownloadedCondition = downloadedContentClassifier.favouriteCondition(favouriteSpace, mangaIdColumn)
		val anyDownloadedCondition = downloadedContentClassifier.getAnyDownloadedCondition(mangaIdColumn)
		return filters.mapTo(LinkedHashSet(filters.size)) { option ->
			when {
				option == ListFilterOption.Downloaded -> ListFilterOption.SqlCondition(
					// Coarse superset: persisted Normal/Private ownership is verified in the bounded result window.
					condition = anyDownloadedCondition,
					delegate = option,
				)
				option is ListFilterOption.Inverted && option.option == ListFilterOption.Downloaded ->
					ListFilterOption.SqlCondition(
						// Fast coarse rejection. Dual-copy false positives are removed by the bounded persisted-index verification.
						condition = "NOT($scopedDownloadedCondition)",
						delegate = option,
					)
				else -> option
			}
		}
	}

	private fun systemShelfFilters(filters: Set<ListFilterOption>): Set<ListFilterOption> = when (categoryId) {
		PRIVATE_IN_PROGRESS_CATEGORY_ID -> buildSet {
			addAll(filters.filterNot { it is ListFilterOption.ReadingProgress })
			add(ListFilterOption.ReadingProgress.IN_PROGRESS)
		}
		PRIVATE_COMPLETED_CATEGORY_ID -> buildSet {
			addAll(filters.filterNot { it is ListFilterOption.ReadingProgress })
			add(ListFilterOption.ReadingProgress.COMPLETED)
		}
		else -> filters
	}

	private fun localShelfFilters(filters: Set<ListFilterOption>): Set<ListFilterOption> = buildSet {
		addAll(filters.filterNot {
			it == ListFilterOption.Downloaded ||
				(it is ListFilterOption.Inverted && it.option == ListFilterOption.Downloaded) ||
				it is ListFilterOption.Source
		})
		add(ListFilterOption.Source(LocalMangaSource))
	}

	private fun maybeExpandDatabaseWindow(
		loadedCount: Int,
		matchingCount: Int,
		targetCount: Int,
	) {
		if (matchingCount >= targetCount) return
		val current = databaseWindow.value
		if (loadedCount < current || current == Int.MAX_VALUE) return

		val next = nextGroupWindow(current, targetCount, PAGE_SIZE)
		if (next != current) {
			append.start()
			databaseWindow.compareAndSet(current, next)
		}
	}

	private fun List<Long>.takeIfDefaultState(filters: Set<ListFilterOption>): List<Long> =
		if (filters.all { it == ListFilterOption.SFW }) this else emptyList()

	private data class SimilarTitleScanState(
		val mangas: List<Manga>,
		val groupCount: Int,
		val visibility: PrivateFavouritesIsolation.SearchRevision,
	)

	private data class DisplayState(
		val query: String,
		val type: FavouriteContentType,
		val limit: Int,
		val options: FavouriteDisplayPreferences.Options,
		val fromBottom: Boolean,
	)

	private fun cardEnrichmentKey(
		display: DisplayState,
		manga: List<Manga>,
		includeDownloaded: Boolean,
		similarTitleScan: Boolean,
	) = CardEnrichmentKey(
		revision = cardEnrichmentRevision.get(),
		context = CardMetadataContext(
			space = favouriteSpace,
			categoryId = categoryId,
			selectedCategoryIds = if (categoryId == NO_ID) activeSetCategoryIds.value else null,
			contentType = display.type,
			progressMode = settings.progressIndicatorMode,
			includeUnread = display.options.showUnread,
			includeDownloaded = includeDownloaded,
			similarTitleScan = similarTitleScan,
		),
		ids = manga.map { it.id },
		legacyNovelIds = manga.asSequence().filter { it.isNovelContent }.mapTo(HashSet()) { it.id },
	)

	private data class CardEnrichmentKey(
		val revision: Long,
		val context: CardMetadataContext,
		val ids: List<Long>,
		val legacyNovelIds: Set<Long>,
	) {
		val includeUnread: Boolean get() = context.includeUnread
		val includeDownloaded: Boolean get() = context.includeDownloaded
	}

	private data class CardEnrichment(
		val key: CardEnrichmentKey,
		val snapshot: FavouriteUnreadCounter.Snapshot,
		val downloadedIds: Set<Long>?,
	)
}
