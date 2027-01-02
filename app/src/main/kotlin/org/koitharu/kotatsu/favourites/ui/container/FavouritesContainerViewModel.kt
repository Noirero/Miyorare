package org.koitharu.kotatsu.favourites.ui.container

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.local.data.LocalShelfEntry
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.local.data.visibleLocalItems
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.favourites.domain.groupedIds
import org.koitharu.kotatsu.favourites.domain.groupsInScope
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroupsRepository
import org.koitharu.kotatsu.favourites.groups.domain.LibraryGroup
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.ui.util.ReversibleHandle
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.DOWNLOADED_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.DOWNLOADED_FAVOURITES_CATEGORY_TITLE
import org.koitharu.kotatsu.favourites.domain.DownloadedContentClassifier
import org.koitharu.kotatsu.favourites.domain.FavouriteContentType
import org.koitharu.kotatsu.favourites.domain.FavouriteContentTypeStore
import org.koitharu.kotatsu.favourites.domain.FavouriteDisplayPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteNavigationPreferences
import org.koitharu.kotatsu.favourites.domain.FavouriteQuickFilterStore
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter
import org.koitharu.kotatsu.favourites.domain.FavouriteSourceFilterStore
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.domain.FavouritesSearchMatcher
import org.koitharu.kotatsu.favourites.domain.FavouritesSearchRepository
import org.koitharu.kotatsu.favourites.domain.LOCAL_FAVOURITES_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.LOCAL_FAVOURITES_CATEGORY_TITLE
import org.koitharu.kotatsu.favourites.domain.PRIVATE_COMPLETED_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.PRIVATE_COMPLETED_CATEGORY_TITLE
import org.koitharu.kotatsu.favourites.domain.PRIVATE_IN_PROGRESS_CATEGORY_ID
import org.koitharu.kotatsu.favourites.domain.PRIVATE_IN_PROGRESS_CATEGORY_TITLE
import org.koitharu.kotatsu.favourites.domain.debounceFavouritesSearch
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListFragment.Companion.NO_ID
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.local.data.LocalFavouritesRepository
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import javax.inject.Inject

@HiltViewModel
class FavouritesContainerViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val settings: AppSettings,
	private val favouritesRepository: FavouritesRepository,
	private val searchMatcher: FavouritesSearchMatcher,
	private val searchRepository: FavouritesSearchRepository,
	private val contentTypeStore: FavouriteContentTypeStore,
	private val localFavouritesRepository: LocalFavouritesRepository,
	private val displayPreferences: FavouriteDisplayPreferences,
	private val navigation: FavouriteNavigationPreferences,
	private val downloadedContentClassifier: DownloadedContentClassifier,
	groupsRepository: LibraryGroupsRepository,
	private val filterStore: FavouriteQuickFilterStore,
	sourceFilterStore: FavouriteSourceFilterStore,
	private val setSelection: org.koitharu.kotatsu.favourites.domain.FavouriteSetSelectionStore,
) : BaseViewModel() {

	val favouriteSpace: FavouriteSpace = FavouriteSpace.fromArgument(
		savedStateHandle[EXTRA_FAVOURITE_SPACE] ?: FavouriteSpace.NORMAL.dbValue,
	)
	private val noteAccess = searchMatcher.access(favouriteSpace)

	val categoryNavigationMode = navigation.mode(favouriteSpace)
	val deletedCategoryIds = favouritesRepository.observeDeletedCategoryIds(favouriteSpace)
		.map { it.toSet() }.distinctUntilChanged()

	val sets = favouritesRepository.observeSets(favouriteSpace).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
	private val selectedSet = setSelection.observeSelection(favouriteSpace, contentTypeStore.selectedType(favouriteSpace))
		.stateIn(viewModelScope, SharingStarted.Eagerly, null)
	val activeSet = selectedSet.map { it?.set }
		.stateIn(viewModelScope, SharingStarted.Eagerly, null)
	fun selectSet(set: org.koitharu.kotatsu.favourites.data.FavouriteCategorySetEntity) =
		setSelection.select(set, favouriteSpace, contentTypeStore.selectedType(favouriteSpace).value)

	init {
		launchJob(Dispatchers.IO) {
			// Ordinary Favourites must not pay for a cold-start filesystem scan. Use the persisted
			// Local snapshot for counts; the Local shelf itself owns full discovery/refresh.
			localFavouritesRepository.ensureSnapshotInitialized(favouriteSpace)
		}
	}

	val onActionDone = MutableEventFlow<ReversibleAction>()

	private val searchQuery = FavouritesContainerFragment.queryFor(favouriteSpace)
		.debounceFavouritesSearch()
		.stateIn(
			viewModelScope + Dispatchers.Default,
			SharingStarted.Eagerly,
			FavouritesContainerFragment.queryFor(favouriteSpace).value.trim(),
		)

	private val favouritesChanges = merge(
		// Only membership changes invalidate cached search metadata. Download/local-index events still
		// recalculate counts, but should not force the same favourite rows to be reloaded from Room.
		favouritesRepository.observeFavouritesChanges(favouriteSpace)
			.onEach { searchRepository.invalidate(favouriteSpace) },
		favouritesRepository.observeDownloadedShelfChanges(),
		LocalMangaIndex.rebuildEvents,
	)

	private val categoriesStateFlow = selectedSet.filterNotNull().flatMapLatest { selection ->
		favouritesRepository.observeCategoriesForLibrary(selection.set.setId, favouriteSpace)
			.map { ScopedCategories(selection.type, selection.set.setId, it) }
	}
		.withErrorHandling()
		.distinctUntilChanged { old, new ->
			old.type == new.type && old.setId == new.setId && old.items.size == new.items.size && old.items.indices.all { index ->
				old.items[index].id == new.items[index].id && old.items[index].title == new.items[index].title
			}
		}
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	private val localItemsForCounts: Flow<List<LocalShelfEntry>> = localFavouritesRepository.shelfEntries(favouriteSpace)

	private val contentTypeState = combine(
		contentTypeStore.selectedType(favouriteSpace),
		contentTypeStore.novelCategoryIds,
		localItemsForCounts,
	) { type, _, localManga ->
		ContentTypeState(
			type = type,
			localManga = localManga,
		)
	}

	// A shortcut can reveal a hidden Local tab for this visit without editing visibility preferences.
	internal val showLocalShortcut = MutableStateFlow<LocalShortcut?>(null)

	private val categoryStructure = combine(
		categoriesStateFlow.filterNotNull(),
		navigation.allVisible(favouriteSpace),
		contentTypeStore.novelCategoryIds,
		displayPreferences.hiddenVirtualCategoryIds,
		showLocalShortcut,
	) { scope, showAll, novelCategoryIds, hiddenBySpace, shortcut ->
		val type = scope.type
		val hiddenVirtualCategoryIds = hiddenBySpace[favouriteSpace]?.get(type).orEmpty()
		CategoryStructure(
			type = type,
			setId = scope.setId,
			categories = scope.items.filter { category ->
				type.includes(category.id in novelCategoryIds)
			},
			showAll = showAll,
			includeDownloaded = DOWNLOADED_FAVOURITES_CATEGORY_ID !in hiddenVirtualCategoryIds,
			// The Local shelf exists for novels too: local EPUB folders are parsed by the same
			// filesystem shelf (see LocalFavouritesRepository), so the category is no longer
			// manga-only.
			includeLocal = (shortcut?.type == type && shortcut.visible) || LOCAL_FAVOURITES_CATEGORY_ID !in hiddenVirtualCategoryIds,
			includePrivateInProgress = favouriteSpace == FavouriteSpace.PRIVATE &&
				PRIVATE_IN_PROGRESS_CATEGORY_ID !in hiddenVirtualCategoryIds,
			includePrivateCompleted = favouriteSpace == FavouriteSpace.PRIVATE &&
				PRIVATE_COMPLETED_CATEGORY_ID !in hiddenVirtualCategoryIds,
		)
	}.distinctUntilChanged()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	private val countFilters = combine(
		filterStore.state(favouriteSpace),
		sourceFilterStore.state(favouriteSpace),
		settings.observeAsFlow(AppSettings.KEY_DISABLE_NSFW) { isNsfwContentDisabled },
		contentTypeStore.shelfFilter(favouriteSpace),
		groupsRepository.observeGroups(favouriteSpace),
	) { quick, sources, hideNsfw, shelf, groups ->
		CountFilters(quick, sources, hideNsfw, shelf, groups)
	}

	private val countRequests = combine(
		categoriesStateFlow.filterNotNull(),
		favouritesChanges,
		contentTypeState,
		searchQuery,
		countFilters,
	) { scope, _, state, query, filters ->
		if (scope.type != state.type || !filters.shelf.includes(state.type == FavouriteContentType.NOVEL)) return@combine null
		CountRequest(
			groupMode = filters.quick.filtersFor(state.type).filterIsInstance<ListFilterOption.Group>().firstOrNull(),
			groups = filters.groups,
			shelf = filters.shelf,
			hideNsfw = filters.hideNsfw,
			categories = scope.items.filter { contentTypeStore.isCategoryForType(it.id, state.type) },
			state = state,
			query = query,
			downloadStatus = filters.quick.filtersFor(state.type).downloadStatus(),
			downloadedFilters = downloadedFilters(filters, state.type),
		)
	}

	private val countState = countRequests.filterNotNull().mapLatest { request ->
		val typedCategories = request.categories
		val state = request.state
		val query = request.query
		val key = CountKey(
			groupMode = request.groupMode,
			groups = request.groups,
			shelf = request.shelf,
			hideNsfw = request.hideNsfw,
			type = state.type,
			query = query,
			categoryIds = typedCategories.map { it.id },
			downloadStatus = request.downloadStatus,
			downloadedFilters = request.downloadedFilters,
		)
		val remote = calculateRemoteCounts(request)
		val downloadedCount = remote.counts[DOWNLOADED_FAVOURITES_CATEGORY_ID]
			?: calculateDownloadedCount(request)
		val localCount = calculateLocalCount(request)
		CountSnapshot(
			key = key,
			allCount = remote.allCount,
			counts = remote.counts,
			localCount = localCount,
			downloadedCount = downloadedCount,
		)
	}.withErrorHandling()
		.distinctUntilChanged()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, CountSnapshot.EMPTY)

	internal val categories = combine(
		categoryStructure.filterNotNull(),
		countState,
		searchQuery,
		countFilters,
	) { structure, snapshot, query, filters ->
		val expectedKey = CountKey(
			groupMode = filters.quick.filtersFor(structure.type).filterIsInstance<ListFilterOption.Group>().firstOrNull(),
			groups = filters.groups,
			shelf = filters.shelf,
			hideNsfw = filters.hideNsfw,
			type = structure.type,
			query = query,
			categoryIds = structure.categories.map { it.id },
			downloadStatus = filters.quick.filtersFor(structure.type).downloadStatus(),
			downloadedFilters = downloadedFilters(filters, structure.type),
		)
		val counts = snapshot.takeIf { it.key == expectedKey }
		FavouriteTabs(
			type = structure.type,
			setId = structure.setId,
			items = structure.categories.toUi(
				showAll = structure.showAll,
				allCount = counts?.allCount ?: 0,
				counts = counts?.counts.orEmpty(),
				includeDownloaded = structure.includeDownloaded,
				includeLocal = structure.includeLocal,
				includePrivateInProgress = structure.includePrivateInProgress,
				includePrivateCompleted = structure.includePrivateCompleted,
				localCount = counts?.localCount ?: 0,
				downloadedCount = counts?.downloadedCount ?: 0,
			),
		)
	}.withErrorHandling()
		.distinctUntilChanged()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	val isEmpty = categories.map { it?.items?.isEmpty() == true }
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, false)

	private suspend fun calculateRemoteCounts(request: CountRequest): RemoteCounts {
		val categoryIds = request.categories.mapTo(HashSet()) { it.id }
		val type = request.state.type
		val query = request.query
		val filters = request.downloadedFilters
		val only = request.groupMode == ListFilterOption.Group.ONLY
		val excluded = request.excludedMembers(favouriteSpace)
		val groups = if (type.supportsGroups && request.groupMode != ListFilterOption.Group.UNGROUPED) {
			request.groups.groupsInScope(favouriteSpace, categoryIds, ListFilterOption.SFW in filters)
				.map { BadgeGroup(it.id, it.title, it.memberIds, it.categoryIds) }
		} else emptyList()
		val matching = if (query.isBlank()) null else searchMatcher.matchingIds(
			searchRepository.getEntries(favouriteSpace), query, noteAccess,
		)
		val sourceVisibility = HashMap<String, Boolean>()
		val isPrivate = favouriteSpace == FavouriteSpace.PRIVATE
		val candidates = HashMap<Long, MutableSet<Long>>()
		val all = HashSet<Long>()
		// Private system shelves span visible categories across sets. All stays in the active set.
		suspend fun collectRows(options: Set<ListFilterOption>, system: Long? = null) {
			val rows = if (options.isEmpty() && !isPrivate) {
				searchRepository.getMemberships(favouriteSpace)
			} else {
				favouritesRepository.visibleMemberships(favouriteSpace, options)
			}
			for ((index, row) in rows.withIndex()) {
				if ((index and CANCELLATION_CHECK_MASK) == 0) currentCoroutineContext().ensureActive()
				val visible = sourceVisibility.getOrPut(row.source) {
					val source = MangaSource(row.source)
					!source.isLocal && type.includes(source.isNovelSource)
				}
				if (!visible) continue
				if (system != null) {
					if (only && row.categoryId !in categoryIds) continue
					candidates.getOrPut(system) { HashSet() }.add(row.mangaId)
					continue
				}
				if (isPrivate) candidates.getOrPut(DOWNLOADED_FAVOURITES_CATEGORY_ID) { HashSet() }.add(row.mangaId)
				if (row.categoryId in categoryIds) {
					all.add(row.mangaId)
					candidates.getOrPut(row.categoryId) { HashSet() }.add(row.mangaId)
				}
			}
		}
		collectRows(filters)
		if (isPrivate) {
			val base = filters.filterNotTo(LinkedHashSet()) { it is ListFilterOption.ReadingProgress }
			collectRows(base + ListFilterOption.ReadingProgress.IN_PROGRESS, PRIVATE_IN_PROGRESS_CATEGORY_ID)
			collectRows(base + ListFilterOption.ReadingProgress.COMPLETED, PRIVATE_COMPLETED_CATEGORY_ID)
		}
		val downloaded = if (request.downloadStatus != null || isPrivate || only) {
			downloadedContentClassifier.getKnownDownloadedIds(favouriteSpace, candidates.values.flatten().toSet())
		} else emptySet()
		fun Set<Long>.countCards(category: Long?, virtual: Boolean = false, downloads: Boolean = false): Int {
			val visible = when (if (downloads) DownloadStatus.DOWNLOADED else request.downloadStatus) {
				DownloadStatus.DOWNLOADED -> intersect(downloaded)
				DownloadStatus.NOT_DOWNLOADED -> this - downloaded
				null -> this
			}
			return visible.visibleCardCount(
				category, matching, groups, query,
				allowExplicit = !virtual && request.downloadStatus == null && filters.all { it == ListFilterOption.SFW },
				mode = request.groupMode,
				groupedIds = excluded,
			)
		}
		val counts = categoryIds.associateWith { candidates[it].orEmpty().countCards(it) }.toMutableMap()
		if (isPrivate) {
			for (id in listOf(PRIVATE_IN_PROGRESS_CATEGORY_ID, PRIVATE_COMPLETED_CATEGORY_ID)) {
				counts[id] = candidates[id].orEmpty().countCards(null, virtual = true)
			}
			counts[DOWNLOADED_FAVOURITES_CATEGORY_ID] = candidates[DOWNLOADED_FAVOURITES_CATEGORY_ID].orEmpty()
				.count { it !in excluded && it in downloaded && (matching == null || it in matching) }
		}
		if (only) counts[DOWNLOADED_FAVOURITES_CATEGORY_ID] = all.countCards(null, virtual = true, downloads = true)
		return RemoteCounts(all.countCards(null), counts)
	}

	private suspend fun calculateLocalCount(request: CountRequest): Int {
		val visible = request.state.localManga.visibleLocalItems(request.shelf, request.hideNsfw)
		return if (request.query.isBlank()) visible.size else searchMatcher.filter(visible, request.query, noteAccess).size
	}

	private fun List<FavouriteCategory>.toUi(
		showAll: Boolean,
		allCount: Int,
		counts: Map<Long, Int>,
		includeDownloaded: Boolean,
		includeLocal: Boolean,
		includePrivateInProgress: Boolean,
		includePrivateCompleted: Boolean,
		localCount: Int,
		downloadedCount: Int,
	): List<FavouriteTabModel> {
		val result = ArrayList<FavouriteTabModel>(
			size + (if (showAll) 1 else 0) + (if (includeDownloaded) 1 else 0) +
				(if (includeLocal) 1 else 0) + (if (includePrivateInProgress) 1 else 0) +
				(if (includePrivateCompleted) 1 else 0),
		)
		if (showAll) result.add(FavouriteTabModel(NO_ID, null, allCount))
		if (includePrivateInProgress) {
			result.add(FavouriteTabModel(PRIVATE_IN_PROGRESS_CATEGORY_ID, PRIVATE_IN_PROGRESS_CATEGORY_TITLE, counts[PRIVATE_IN_PROGRESS_CATEGORY_ID] ?: 0))
		}
		if (includePrivateCompleted) {
			result.add(FavouriteTabModel(PRIVATE_COMPLETED_CATEGORY_ID, PRIVATE_COMPLETED_CATEGORY_TITLE, counts[PRIVATE_COMPLETED_CATEGORY_ID] ?: 0))
		}
		if (includeDownloaded) {
			result.add(
				FavouriteTabModel(
					DOWNLOADED_FAVOURITES_CATEGORY_ID,
					DOWNLOADED_FAVOURITES_CATEGORY_TITLE,
					downloadedCount,
				),
			)
		}
		if (includeLocal) {
			result.add(
				FavouriteTabModel(
					LOCAL_FAVOURITES_CATEGORY_ID,
					LOCAL_FAVOURITES_CATEGORY_TITLE,
					localCount,
				),
			)
		}
		mapTo(result) { FavouriteTabModel(it.id, it.title, counts[it.id] ?: 0) }
		return result
	}

	private fun downloadedFilters(filters: CountFilters, type: FavouriteContentType): Set<ListFilterOption> {
		return buildSet {
			filters.quick.filtersFor(type).filterTo(this) {
				it != ListFilterOption.Downloaded && it != ListFilterOption.NOT_DOWNLOADED &&
					it !is ListFilterOption.Source && it !is ListFilterOption.Group
			}
			filters.sources[type].orEmpty().mapTo(this) { ListFilterOption.Source(MangaSource(it)) }
			if (filters.hideNsfw) add(ListFilterOption.SFW)
		}
	}

	private suspend fun calculateDownloadedCount(request: CountRequest): Int {
		val wantNovel = request.state.type == FavouriteContentType.NOVEL
		val query = request.query
		val excluded = request.excludedMembers(favouriteSpace)
		val entries = favouritesRepository.getDownloadedEntries(favouriteSpace, request.downloadedFilters)
			.filter { it.mangaId !in excluded && MangaSource(it.source).isNovelSource == wantNovel }
		return if (query.isBlank()) entries.size else searchMatcher.matchingIds(entries, query, noteAccess).size
	}

	fun hide(categoryId: Long) {
		if (categoryId == LOCAL_FAVOURITES_CATEGORY_ID ||
			categoryId == DOWNLOADED_FAVOURITES_CATEGORY_ID ||
			categoryId == PRIVATE_IN_PROGRESS_CATEGORY_ID ||
			categoryId == PRIVATE_COMPLETED_CATEGORY_ID
		) {
			val selected = contentTypeStore.selectedType(favouriteSpace)
			val type = selected.value
			val alreadyHidden = categoryId in displayPreferences.currentHiddenVirtualCategoryIds(favouriteSpace, type)
			val undoShortcut = if (categoryId == LOCAL_FAVOURITES_CATEGORY_ID) showLocalShortcut.hideShortcut(selected) else null
			if (alreadyHidden && undoShortcut == null) return
			if (!alreadyHidden) displayPreferences.setVirtualCategoryVisible(favouriteSpace, type, categoryId, false)
			val reverse = ReversibleHandle {
				if (alreadyHidden) undoShortcut?.invoke()
				else displayPreferences.setVirtualCategoryVisible(favouriteSpace, type, categoryId, true)
			}
			onActionDone.call(ReversibleAction(R.string.category_hidden_done, reverse))
			return
		}
		if (categoryId == NO_ID) {
			navigation.setAllVisible(favouriteSpace, false)
			return
		}
		launchJob(Dispatchers.Default) {
			favouritesRepository.updateCategory(categoryId, isVisibleInLibrary = false)
			val reverse = ReversibleHandle {
				favouritesRepository.updateCategory(categoryId, isVisibleInLibrary = true)
			}
			onActionDone.call(ReversibleAction(R.string.category_hidden_done, reverse))
		}
	}

	fun deleteCategory(categoryId: Long) {
		if (categoryId == LOCAL_FAVOURITES_CATEGORY_ID ||
			categoryId == DOWNLOADED_FAVOURITES_CATEGORY_ID ||
			categoryId == PRIVATE_IN_PROGRESS_CATEGORY_ID ||
			categoryId == PRIVATE_COMPLETED_CATEGORY_ID
		) return
		launchJob(Dispatchers.Default) {
			favouritesRepository.removeCategories(setOf(categoryId))
			contentTypeStore.removeCategories(setOf(categoryId))
		}
	}

	private fun Set<ListFilterOption>.downloadStatus(): DownloadStatus? = when {
		ListFilterOption.Downloaded in this -> DownloadStatus.DOWNLOADED
		ListFilterOption.NOT_DOWNLOADED in this -> DownloadStatus.NOT_DOWNLOADED
		else -> null
	}

	private data class ScopedCategories(val type: FavouriteContentType, val setId: Long, val items: List<FavouriteCategory>)

	private data class ContentTypeState(
		val type: FavouriteContentType,
		val localManga: List<LocalShelfEntry>,
	)

	private data class CategoryStructure(
		val type: FavouriteContentType,
		val setId: Long,
		val categories: List<FavouriteCategory>,
		val showAll: Boolean,
		val includeDownloaded: Boolean,
		val includeLocal: Boolean,
		val includePrivateInProgress: Boolean,
		val includePrivateCompleted: Boolean,
	)

	private data class CountFilters(
		val quick: FavouriteQuickFilterStore.Snapshot,
		val sources: Map<FavouriteContentType, Set<String>>,
		val hideNsfw: Boolean,
		val shelf: FavouriteShelfFilter,
		val groups: List<LibraryGroup>,
	)

	private data class CountRequest(
		val groupMode: ListFilterOption.Group?,
		val groups: List<LibraryGroup>,
		val shelf: FavouriteShelfFilter,
		val hideNsfw: Boolean,
		val categories: List<FavouriteCategory>,
		val state: ContentTypeState,
		val query: String,
		val downloadStatus: DownloadStatus?,
		val downloadedFilters: Set<ListFilterOption>,
	) {
		fun excludedMembers(space: FavouriteSpace): Set<Long> =
			if (groupMode == ListFilterOption.Group.UNGROUPED) groups.groupedIds(space) else emptySet()
	}

	private data class CountKey(
		val groupMode: ListFilterOption.Group?,
		val groups: List<LibraryGroup>,
		val shelf: FavouriteShelfFilter,
		val hideNsfw: Boolean,
		val type: FavouriteContentType,
		val query: String,
		val categoryIds: List<Long>,
		val downloadStatus: DownloadStatus?,
		val downloadedFilters: Set<ListFilterOption>,
	)

	private data class CountSnapshot(
		val key: CountKey?,
		val allCount: Int,
		val counts: Map<Long, Int>,
		val localCount: Int,
		val downloadedCount: Int,
	) {
		companion object {
			val EMPTY = CountSnapshot(null, 0, emptyMap(), 0, 0)
		}
	}

	private data class RemoteCounts(
		val allCount: Int,
		val counts: Map<Long, Int>,
	)

	private enum class DownloadStatus {
		DOWNLOADED,
		NOT_DOWNLOADED,
	}

	private companion object {
		const val CANCELLATION_CHECK_MASK = 0xFF
	}
}
