package org.koitharu.kotatsu.favourites.ui.list

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getLanguageCode
import org.koitharu.kotatsu.local.data.visibleLocalItems
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.MiyorareDesignStyle
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.details.data.DetailsNavigationCache
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouriteDisplayPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteUnreadCounter
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.domain.FavouritesSearchMatcher
import org.koitharu.kotatsu.favourites.domain.LOCAL_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.debounceFavouritesSearch
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.list.ui.model.MangaDetailedListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.local.data.LocalFavouritesRepository
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

private const val LOCAL_SEARCH_PAGE_SIZE = 16
private const val PRIVATE_LOCAL_PIN_NAMESPACE = 1L shl 62

@HiltViewModel
class LocalFavouritesListViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val settings: AppSettings,
	mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges private val localStorageChanges: SharedFlow<LocalManga?>,
	private val localFavouritesRepository: LocalFavouritesRepository,
	private val localMangaRepository: LocalMangaRepository,
	private val mangaListMapper: MangaListMapper,
	private val searchMatcher: FavouritesSearchMatcher,
	private val detailsNavigationCache: DetailsNavigationCache,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val displayPreferences: FavouriteDisplayPreferences,
	private val unreadCounter: FavouriteUnreadCounter,
	private val favouritesRepository: FavouritesRepository,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges) {

	internal val favouriteSpace = FavouriteSpace.fromArgument(
		savedStateHandle[EXTRA_FAVOURITE_SPACE] ?: FavouriteSpace.NORMAL.dbValue,
	)
	private val noteAccess = searchMatcher.access(favouriteSpace)
	private val pinnedPreferenceId = if (favouriteSpace == FavouriteSpace.PRIVATE) {
		LOCAL_FAVOURITES_CATEGORY_ID xor PRIVATE_LOCAL_PIN_NAMESPACE
	} else {
		LOCAL_FAVOURITES_CATEGORY_ID
	}
	private val limit = MutableStateFlow(LOCAL_SEARCH_PAGE_SIZE)
	private var detailsPrefetchJob: Job? = null
	private var lastSearchQuery = FavouritesContainerFragment.queryFor(favouriteSpace).value.trim()
	private val searchQuery = FavouritesContainerFragment.queryFor(favouriteSpace)
		.debounceFavouritesSearch()
		.onEach { query ->
			if (query != lastSearchQuery) {
				lastSearchQuery = query
				limit.value = LOCAL_SEARCH_PAGE_SIZE
			}
		}
		.stateIn(
			viewModelScope + Dispatchers.Default,
			SharingStarted.Eagerly,
			lastSearchQuery,
		)

	private val shelfType = contentTypeStore.selectedType(favouriteSpace)
	private val displayOptions = combine(shelfType, displayPreferences.state(favouriteSpace)) { type, state ->
		state.getValue(type)
	}.distinctUntilChanged()

	private val initialDisplay = displayPreferences.current(shelfType.value, favouriteSpace)
	override val listMode = displayOptions.map { it.localListMode }
		.stateIn(viewModelScope, SharingStarted.Eagerly, initialDisplay.localListMode)
	override val gridScale = displayOptions.map { it.localGridSize / 100f }
		.stateIn(viewModelScope, SharingStarted.Eagerly, initialDisplay.localGridSize / 100f)
	override val gridColumns = displayOptions.map { it.localGridColumns }
		.stateIn(viewModelScope, SharingStarted.Eagerly, initialDisplay.localGridColumns)

	val pinnedIds: StateFlow<List<Long>> = settings.observeAsFlow(
		AppSettings.KEY_FAVORITES_PINNED + pinnedPreferenceId,
	) { getPinnedFavourites(pinnedPreferenceId) }.stateIn(
		viewModelScope + Dispatchers.Default,
		SharingStarted.Eagerly,
		settings.getPinnedFavourites(pinnedPreferenceId),
	)

	private val pagingState = combine(pinnedIds, limit) { pinned, pageLimit -> pinned to pageLimit }

	private val localItemsWithSkipped = combine(
		localFavouritesRepository.shelfEntries(favouriteSpace),
		localFavouritesRepository.skippedFolderCount(favouriteSpace),
		contentTypeStore.shelfFilter(favouriteSpace),
		settings.observeAsFlow(AppSettings.KEY_DISABLE_NSFW) { isNsfwContentDisabled },
	) { items, skipped, filter, hideNsfw -> Triple(items, skipped, filter to hideNsfw) }

	override val content = combine(
		localItemsWithSkipped,
		observeListModeWithTriggers(),
		searchQuery,
		pagingState,
		displayOptions,
	) { itemsWithSkipped, _, query, paging, display ->
		val mode = display.localListMode
		val (items, skippedFolders, visibility) = itemsWithSkipped
		val (filter, hideNsfw) = visibility
		val (pinned, pageLimit) = paging
		val matching = items.visibleLocalItems(filter, hideNsfw)
		val searched = searchMatcher.filter(matching, query, noteAccess)
		val pinnedSet = pinned.toHashSet()
		val ordered = if (pinnedSet.isEmpty()) {
			searched
		} else {
			ArrayList<Manga>(searched.size).also { result ->
				for (id in pinned) {
					searched.firstOrNull { it.id == id }?.let(result::add)
				}
				for (manga in searched) {
					if (manga.id !in pinnedSet) result.add(manga)
				}
			}
		}
		if (ordered.isEmpty()) {
			listOfNotNull(
				if (skippedFolders > 0) {
					ListHeader(
						textRes = R.string.local_favourites_unreadable_folders,
						badge = skippedFolders.toString(),
						buttonStyle = ListHeader.ButtonStyle.NOTICE,
					)
				} else {
					null
				},
				if (query.isBlank()) FavouriteEmptyReason.SHELF.row().forShelf(filter) else FavouriteEmptyReason.SEARCH.row(),
			)
		} else {
			val visible = ordered.take(pageLimit)
			val usePermanentStatus = settings.miyorareDesignStyle == MiyorareDesignStyle.MODERN &&
				(mode == ListMode.GRID || mode == ListMode.COVER_ONLY)
			val libraryIds = if (usePermanentStatus) favouritesRepository.getMemberships(favouriteSpace)
				.mapTo(HashSet()) { it.mangaId } else emptySet()
			val novelIds = items.asSequence().filter { it.isNovel }.map { it.manga.id }.toHashSet()
			prefetchDetailsSnapshots(visible, novelIds)
			val cardSnapshot = unreadCounter.getSnapshot(
				mangaIds = visible.map { it.id },
				includeUnread = display.showUnread || settings.progressIndicatorMode == org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode.CHAPTERS_READ,
				space = favouriteSpace,
                legacyNovelIds = visible.asSequence().filter { it.id in novelIds }.map { it.id }.toSet(),
			)
			ArrayList<ListModel>(visible.size).also { result ->
				mangaListMapper.toListModelList(
					destination = result,
					manga = visible,
					mode = mode,
					flags = MangaListMapper.NO_FAVORITE or MangaListMapper.NO_PROGRESS or MangaListMapper.NO_COUNTER,
					space = favouriteSpace,
				)
				if (skippedFolders > 0) {
					result.add(
						0,
						ListHeader(
							textRes = R.string.local_favourites_unreadable_folders,
							badge = skippedFolders.toString(),
							buttonStyle = ListHeader.ButtonStyle.NOTICE,
						),
					)
				}
				for (i in result.indices) {
					val model = result[i]
					if (model !is MangaListModel) continue
					val mangaId = model.manga.id
					val isPinned = mangaId in pinnedSet
					val unreadCount = if (display.showUnread) cardSnapshot.unreadCounts[mangaId] ?: 0 else 0
					val progress = cardSnapshot.getProgress(mangaId, settings.progressIndicatorMode)
					val hasReadingHistory = display.showContinueReading && cardSnapshot.hasHistory(mangaId)
					val languageLabel = if (display.showLanguage) model.manga.source.getLanguageCode() else null
					result[i] = when (model) {
						is MangaGridModel -> model.copy(
							unreadCount = unreadCount,
							counter = unreadCount,
							progress = progress,
							isFavorite = if (usePermanentStatus) mangaId in libraryIds else model.isFavorite,
							isSaved = model.isSaved && display.showDownloaded,
							isPinned = isPinned,
							isTitleOverCover = display.titleOverCover,
							isGridSpacingIncreased = display.gridSpacingIncreased,
							isLocalSource = display.showLocalSource,
							languageLabel = languageLabel,
							showContinueReading = hasReadingHistory,
						)
						is MangaDetailedListModel -> model.copy(
							counter = unreadCount,
							progress = progress,
							isSaved = model.isSaved && display.showDownloaded,
							isPinned = isPinned,
							isLocalSource = display.showLocalSource,
							languageLabel = languageLabel,
							showContinueReading = hasReadingHistory,
						)
						is MangaCompactListModel -> model.copy(
							counter = unreadCount,
							isSaved = model.isSaved && display.showDownloaded,
							isPinned = isPinned,
							isLocalSource = display.showLocalSource,
							languageLabel = languageLabel,
							showContinueReading = hasReadingHistory,
						)
					}
				}
			}
		}
	}.stateIn(
		viewModelScope + Dispatchers.Default,
		SharingStarted.Eagerly,
		listOf(LoadingState),
	)

	init {
		viewModelScope.launch(Dispatchers.IO) {
			localFavouritesRepository.ensureInitialized(favouriteSpace)
		}
		viewModelScope.launch {
			localStorageChanges.filter { changed ->
				changed == null || changed.file.isInsideLocalFolder()
			}.distinctUntilChanged { old, new ->
				old != null && new != null &&
					old.manga.id == new.manga.id && old.file.path == new.file.path
			}.collect {
				localFavouritesRepository.refresh(favouriteSpace)
			}
		}
	}

	private fun java.io.File.isInsideLocalFolder(): Boolean = generateSequence(this) { it.parentFile }
		.any { it.name.isLocalFolderName() }

	private fun String.isLocalFolderName(): Boolean =
		equals("local", ignoreCase = true) || equals("lokal", ignoreCase = true)

	internal suspend fun categoryRefreshIds(): Set<Long> {
		val (items, _, visibility) = localItemsWithSkipped.first()
		return items.visibleLocalItems(visibility.first, visibility.second).mapTo(LinkedHashSet()) { it.id }
	}

	override fun onRefresh() {
		launchLoadingJob(Dispatchers.IO) {
			localFavouritesRepository.refresh(favouriteSpace)
		}
	}

	override fun onRetry() = onRefresh()

	fun requestMoreItems() {
		limit.value += LOCAL_SEARCH_PAGE_SIZE
	}

	fun setPinned(ids: Set<Long>, isPinned: Boolean) {
		val current = settings.getPinnedFavourites(pinnedPreferenceId)
		val updated = if (isPinned) current + (ids - current.toSet()) else current - ids
		settings.setPinnedFavourites(pinnedPreferenceId, updated)
	}

	private fun prefetchDetailsSnapshots(items: List<Manga>, novelIds: Set<Long>) {
		if (favouriteSpace == FavouriteSpace.PRIVATE) return
		val missing = items.filterNot { it.id in novelIds || detailsNavigationCache.getLocalManga(it, favouriteSpace) != null }
		if (missing.isEmpty()) return
		detailsPrefetchJob?.cancel()
		detailsPrefetchJob = viewModelScope.launch(Dispatchers.IO) {
			val snapshots = missing.mapNotNull { item ->
				runCatchingCancellable { localMangaRepository.getDetails(item, favouriteSpace) }.getOrNull()
			}
			detailsNavigationCache.putLocalAll(snapshots, favouriteSpace)
		}
	}
}
