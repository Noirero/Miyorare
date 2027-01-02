package org.koitharu.kotatsu.search.ui.multi

import androidx.annotation.MainThread
import androidx.collection.ArraySet
import androidx.collection.LongSet
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.isNovelContentSource
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.model.parcelable.ParcelableMangaListFilter
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.domain.NormalLibraryMembership
import org.koitharu.kotatsu.list.ui.model.ListHeader
import kotlinx.coroutines.flow.flowOf
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.ErrorState
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.mihon.MihonNovelIdentitySnapshot
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.search.domain.SearchExecutionOwner
import org.koitharu.kotatsu.search.domain.SearchCachePolicy
import org.koitharu.kotatsu.search.domain.SearchResultCache
import org.koitharu.kotatsu.search.domain.SearchResults
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchSourceMode
import org.koitharu.kotatsu.search.domain.SearchSourcePreferences
import org.koitharu.kotatsu.search.domain.SearchV2Helper
import org.koitharu.kotatsu.search.domain.parseSearchQuery
import org.koitharu.kotatsu.search.domain.SearchSessionOutcomes
import javax.inject.Inject

private const val MAX_PARALLELISM = 5
private const val POPULAR_SOURCE_LIMIT = 100

data class GlobalSearchProgress(val completed: Int = 0, val total: Int = 0)

@HiltViewModel
class SearchViewModel @Inject constructor(
	private val savedStateHandle: SavedStateHandle,
	private val mangaListMapper: MangaListMapper,
	private val searchHelperFactory: SearchV2Helper.Factory,
	private val sourcesRepository: MangaSourcesRepository,
	private val historyRepository: HistoryRepository,
	private val favouritesRepository: FavouritesRepository,
	private val settings: AppSettings,
	private val searchPreferences: SearchSourcePreferences,
	private val searchCache: SearchResultCache,
) : BaseViewModel() {

	val query = savedStateHandle.get<String>(AppRouter.KEY_QUERY).orEmpty()
	val kind = savedStateHandle.get<SearchKind>(AppRouter.KEY_KIND) ?: SearchKind.SIMPLE
	@Volatile
	private var selectedNovelScope = (savedStateHandle.get<Boolean>(AppRouter.KEY_CATALOG_NOVEL_SCOPE) ?: settings.isGlobalSearchNovelScope)
		.also { savedStateHandle[AppRouter.KEY_CATALOG_NOVEL_SCOPE] = it }
	internal val isNovelScope: Boolean get() = selectedNovelScope
	internal val isLocalMore = savedStateHandle.get<Boolean>(AppRouter.KEY_NORMAL_LOCAL_SEARCH) == true
	private val localMoreFilter = savedStateHandle.get<ParcelableMangaListFilter>(AppRouter.KEY_FILTER)?.filter
	private val localMoreOrder = savedStateHandle.get<SortOrder>(AppRouter.KEY_SORT_ORDER)
	private var localMorePages = savedStateHandle.get<Int>("normal_local_pages")?.coerceAtLeast(1) ?: 1

	private val sourceModeState = MutableStateFlow(
		if (settings.isSearchPinnedOnly) SearchSourceMode.PINNED_ONLY else searchPreferences.globalMode,
	)
	val sourceMode: StateFlow<SearchSourceMode> = sourceModeState

	private val hasResultsOnlyState = MutableStateFlow(searchPreferences.globalHasResultsOnly)
	val hasResultsOnly: StateFlow<Boolean> = hasResultsOnlyState

	private val flatViewState = MutableStateFlow(isLocalMore || searchPreferences.globalFlatView)
	val flatView: StateFlow<Boolean> = flatViewState

	private val hideLibraryState = MutableStateFlow(searchPreferences.globalHideLibrary)
	val hideLibrary: StateFlow<Boolean> = hideLibraryState

	private val libraryMembership: StateFlow<NormalLibraryMembership?> =
		(if (isLocalMore) flowOf(null) else favouritesRepository.observeNormalLibraryMembership())
			.withErrorHandling()
			.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	private val localOnly = MutableStateFlow(isLocalMore || settings.isSearchLocalOnly)
	// One immutable frame per selected search run. Private metadata is a projection,
	// not a condition for executing a provider or displaying its public results.
	private data class Group(
		val model: SearchResultsListModel,
		val publicModel: SearchResultsListModel? = null,
		val isolation: PrivateFavouritesIsolation.SearchRevision? = null,
		val remote: RemoteValidity? = null,
		val rawModel: SearchResultsListModel? = null,
	) {
		private val awaitingSafety = rawModel?.takeIf {
			remote?.policy?.nsfwDisabled == true && it.list.isNotEmpty()
		}?.copy(list = emptyList(), isLoading = true)

		fun visible(revision: PrivateFavouritesIsolation.SearchRevision): SearchResultsListModel? {
			if (awaitingSafety != null && (isolation != revision || revision.mutations != 0)) {
				return awaitingSafety
			}
			return if (isolation == null || (isolation == revision && revision.mutations == 0)) model else publicModel
		}

		// Preserve the exact row instances used by action authorization. Cache only this group's
		// transient projection, never the provider outcome or generic search cache.
		private var projectedFrom: SearchResultsListModel? = null
		private var projectedMembership: NormalLibraryMembership? = null
		private var projected: GroupProjection? = null

		@Synchronized
		fun project(
			revision: PrivateFavouritesIsolation.SearchRevision,
			hideLibrary: Boolean,
			membership: NormalLibraryMembership?,
		): GroupProjection? {
			val eligible = visible(revision) ?: return null
			if (!hideLibrary || remote == null || eligible.list.isEmpty()) return GroupProjection(eligible)
			if (membership == null || membership.revision != revision || !membership.isCurrent) return null
			if (projectedFrom === eligible && projectedMembership == membership) return projected
			val hidden = eligible.list.filter { it.id in membership.ids }.mapTo(HashSet()) { it.id }
			val result = GroupProjection(
				if (hidden.isEmpty()) eligible else eligible.copy(list = eligible.list.filterNot { it.id in hidden }),
				hidden,
			)
			projectedFrom = eligible
			projectedMembership = membership
			projected = result
			return result
		}
	}

	private data class GroupProjection(
		val model: SearchResultsListModel,
		val hiddenIds: Set<Long> = emptySet(),
	)

	private data class Frame(
		val epoch: Long,
		val groups: List<Group>,
		val progress: GlobalSearchProgress,
		val policy: SearchCachePolicy,
		val remoteLoading: Boolean,
		val localLoading: Boolean,
	) {
		val loading: Boolean get() = remoteLoading || localLoading
	}
	private val frame = MutableStateFlow(Frame(0L, emptyList(), GlobalSearchProgress(), searchCache.capturePolicy(), false, false))
	val searchProgress: StateFlow<GlobalSearchProgress> = frame.map { it.progress }
		.stateIn(viewModelScope, SharingStarted.Eagerly, GlobalSearchProgress())

	private var searchJob: Job? = null
	private var projectionJob: Job? = null
	private var remoteProjectionJob: Job? = null
	private val executionOwner = SearchExecutionOwner.globalSearch
	@Volatile private var executionToken: Long? = null
	@Volatile private var searchActive = false
	private val remoteOutcomes = SearchSessionOutcomes<RemoteValidity, Result<SearchResults?>>(RemoteValidity::matches)

	private data class RemoteValidity(
		val name: String,
		val policy: SearchCachePolicy,
		val sourceTicket: Any,
		val identity: MihonNovelIdentitySnapshot?,
	) {
		fun matches(other: RemoteValidity): Boolean =
			policy == other.policy && sourceTicket === other.sourceTicket && identity === other.identity
	}

	private fun remoteValidity(name: String): RemoteValidity? {
		val ticket = runCatchingCancellable { sourcesRepository.captureSearchSourceTicket(name) }.getOrNull() ?: return null
		return RemoteValidity(name, searchCache.capturePolicy(), ticket,
			MihonExtensionManager.novelIdentityState.value.takeIf { name.startsWith("MIHON_") })
	}

	private fun RemoteValidity.isCurrent(): Boolean =
		remoteValidity(name)?.let(::matches) == true

	private fun visibleProjections(
		current: Frame,
		revision: PrivateFavouritesIsolation.SearchRevision,
		policy: SearchCachePolicy,
		hide: Boolean,
		membership: NormalLibraryMembership?,
	): List<GroupProjection> =
		if (current.policy != policy || policy.mutations != 0) emptyList()
		else current.groups.mapNotNull { group ->
			if (group.remote?.isCurrent() == false) null
			else group.project(revision, hide, membership)
		}

	private fun visibleGroups(): List<SearchResultsListModel> = visibleProjections(
		frame.value, PrivateFavouritesIsolation.searchRevision.value, searchCache.capturePolicy(),
		!isLocalMore && hideLibraryState.value, libraryMembership.value,
	).map { it.model }

	private fun Group.isProjectedGroup(group: SearchResultsListModel): Boolean = project(
		PrivateFavouritesIsolation.searchRevision.value, !isLocalMore && hideLibraryState.value,
		libraryMembership.value,
	)?.model === group

	private data class LocalRowBridge(
		val epoch: Long,
		val generation: Long,
		val group: SearchResultsListModel,
	)

	@Volatile private var currentLocalRowBridge: LocalRowBridge? = null
	@Volatile private var previousLocalRowBridge: LocalRowBridge? = null

	// Rendering is the only place that knows which Local group the user is
	// actually looking at, and under which private-visibility generation it was
	// projected. Remember the latest rendered Local group and the one it
	// replaced, so a tap on a just-superseded row can be recognised by instance
	// instead of guessing from stable ids.
	private fun recordLocalRowBridge(epoch: Long, generation: Long, group: SearchResultsListModel?) {
		val current = currentLocalRowBridge
		if (group == null) {
			if (current != null && current.epoch == epoch) {
				previousLocalRowBridge = current
				currentLocalRowBridge = null
			}
			return
		}
		if (current?.group === group) return
		if (current != null && current.epoch == epoch) previousLocalRowBridge = current
		currentLocalRowBridge = LocalRowBridge(epoch, generation, group)
	}

	private fun publish(epoch: Long, block: () -> Unit) {
		executionOwner.publish(epoch, block)
	}

	internal fun isRenderEpochCurrent(epoch: Long): Boolean =
		searchActive && frame.value.epoch == epoch && executionToken?.let(executionOwner::isCurrent) == true

	@MainThread
	internal fun setNovelScope(novel: Boolean) {
		if (isLocalMore || novel == selectedNovelScope) return
		selectedNovelScope = novel
		savedStateHandle[AppRouter.KEY_CATALOG_NOVEL_SCOPE] = novel
		settings.isGlobalSearchNovelScope = novel
		doSearch(reuseRemote = true)
	}

	@MainThread
	internal fun setSearchActive(active: Boolean) {
		val wasActive = searchActive
		searchActive = active
		if (!active) {
			retireExecution()
			return
		}
		if (!wasActive || executionToken?.let(executionOwner::isCurrent) != true) {
			doSearch(reuseRemote = true, claimOwnership = true)
		}
	}

	private fun retireExecution() {
		executionToken?.let(executionOwner::retire)
		executionToken = null
		searchJob?.cancel()
		projectionJob?.cancel()
		remoteProjectionJob?.cancel()
	}

	@MainThread
	internal fun dispatchCurrentItems(items: Collection<MangaListModel>, action: () -> Unit) {
		val token = executionToken ?: return
		executionOwner.publish(token) { if (items.isNotEmpty() && items.all(::isCurrentActionItem)) action() }
	}

	@MainThread
	internal fun dispatchCurrentGroup(group: SearchResultsListModel, action: () -> Unit) {
		val token = executionToken ?: return
		executionOwner.publish(token) { if (isCurrentActionGroup(group)) action() }
	}

	val hasActiveFilters: StateFlow<Boolean> = combine(
		sourceModeState,
		localOnly,
		hasResultsOnlyState,
		flatViewState,
		hideLibraryState,
	) { mode, local, hasResults, flat, hideLibrary ->
		mode != SearchSourceMode.ALL_SOURCES || local || !hasResults || flat || hideLibrary
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, false)

	// A new generation must emit even when the list is structurally equal to an earlier one.
	internal class RenderSnapshot(
		val epoch: Long,
		val items: List<ListModel>,
		val progress: GlobalSearchProgress,
		val loading: Boolean,
		val isolation: PrivateFavouritesIsolation.SearchRevision,
		val policy: SearchCachePolicy,
		val hideLibrary: Boolean,
		val membership: NormalLibraryMembership?,
		val hiddenCount: Int,
		val frameIdentity: Any,
		val sourceRevision: SourceProjectionRevision,
		val hasResultsOnly: Boolean,
		val flat: Boolean,
	)

	internal data class SourceProjectionRevision(
		val mihon: Long,
		val ln: Long,
		val kotatsu: Long,
		val tsuki: Long,
		val novelIdentity: MihonNovelIdentitySnapshot,
	)

	private fun currentSourceRevision() = SourceProjectionRevision(
		sourcesRepository.mihonSearchRevision.value, sourcesRepository.lnSearchRevision.value,
		sourcesRepository.kotatsuSearchRevision.value, sourcesRepository.tsukiSearchRevision.value,
		MihonExtensionManager.novelIdentityState.value,
	)

	private val sourceRevisions = combine(
		sourcesRepository.mihonSearchRevision, sourcesRepository.lnSearchRevision,
		sourcesRepository.kotatsuSearchRevision, sourcesRepository.tsukiSearchRevision,
		MihonExtensionManager.novelIdentityState,
		::SourceProjectionRevision,
	)

	private data class Presentation(
		val hasResultsOnly: Boolean,
		val flat: Boolean,
		val hide: Boolean,
		val membership: NormalLibraryMembership?,
	)

	private val presentation = combine(hasResultsOnlyState, flatViewState, hideLibraryState, libraryMembership) { hasResults, flat, hide, membership ->
		Presentation(hasResults, flat, !isLocalMore && hide, membership)
	}

	internal val renderSnapshots: StateFlow<RenderSnapshot> = combine(
		frame,
		presentation,
		PrivateFavouritesIsolation.searchRevision,
		searchCache.policies,
		sourceRevisions,
	) { current, ui, isolation, policy, sourceRevision ->
		buildRenderSnapshot(current, ui, isolation, policy, sourceRevision)
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, currentRenderSnapshot())

	internal fun currentRenderSnapshot(): RenderSnapshot = buildRenderSnapshot(
		frame.value, Presentation(hasResultsOnlyState.value, flatViewState.value,
			!isLocalMore && hideLibraryState.value, libraryMembership.value),
		PrivateFavouritesIsolation.searchRevision.value, searchCache.capturePolicy(), currentSourceRevision(),
	)

	internal fun isVisibilitySnapshotCurrent(snapshot: RenderSnapshot): Boolean =
		snapshot.isolation == PrivateFavouritesIsolation.searchRevision.value &&
			searchCache.isCurrent(snapshot.policy) && snapshot.epoch == frame.value.epoch &&
			(isLocalMore || snapshot.sourceRevision == currentSourceRevision()) &&
			snapshot.hideLibrary == (!isLocalMore && hideLibraryState.value) &&
			(!snapshot.hideLibrary || snapshot.membership == libraryMembership.value)

	internal fun currentRenderSnapshot(snapshot: RenderSnapshot): RenderSnapshot =
		if (isVisibilitySnapshotCurrent(snapshot) && snapshot.frameIdentity === frame.value &&
			snapshot.hasResultsOnly == hasResultsOnlyState.value && snapshot.flat == flatViewState.value) snapshot
		else currentRenderSnapshot()

	private fun buildRenderSnapshot(
		current: Frame, ui: Presentation,
		isolation: PrivateFavouritesIsolation.SearchRevision, policy: SearchCachePolicy,
		sourceRevision: SourceProjectionRevision,
	): RenderSnapshot {
		val (hasResultsOnly, flat, hide, membership) = ui
		val projections = visibleProjections(current, isolation, policy, hide, membership)
		val groups = projections.map { it.model }
		val hiddenCount = projections.flatMapTo(HashSet()) { it.hiddenIds }.size
		recordLocalRowBridge(current.epoch, isolation.generation, groups.firstOrNull { it.source == LocalMangaSource })
		val waitingForMembership = hide && (membership == null || membership.revision != isolation || !membership.isCurrent) &&
			current.groups.any { it.remote != null && it.model.list.isNotEmpty() }
		val loading = current.loading || current.progress.completed < current.progress.total || waitingForMembership ||
			groups.any { it.isLoading }
		val visibleGroups = groups
			.filter { group -> !hasResultsOnly || group.list.isNotEmpty() || group.isLoading || group.error != null }
			.sortedBy { it.rank }

		val groupContent: List<ListModel> = if (flat) {
			val manga = visibleGroups
				.flatMap { it.list }
				.distinctBy { item -> item.id to item.manga.title.trim().lowercase() }
			val feedback = visibleGroups.filter { it.error != null || it.isLoading }
			manga + feedback
		} else {
			visibleGroups
		}

		val content = if (isLocalMore) {
			val group = groups.singleOrNull()
			when {
				group?.error != null -> listOf(ErrorState(group.error, R.drawable.ic_empty_common, true, R.string.retry, 0))
				group?.hasMoreLocalTargets == true -> groupContent + ButtonFooter(R.string.more)
				else -> groupContent
			}
		} else if (hiddenCount > 0) listOf(
			ListHeader(textRes = R.plurals.discovery_library_hidden, quantity = hiddenCount,
				buttonTextRes = R.string.show, payload = SHOW_LIBRARY, itemKey = SHOW_LIBRARY),
		) + groupContent else groupContent
		val items = when {
			content.isEmpty() -> listOf(
				when {
					loading -> LoadingState
					else -> EmptyState(
						icon = R.drawable.ic_empty_common,
						textPrimary = R.string.nothing_found,
						textSecondary = R.string.text_search_holder_secondary,
						actionStringRes = 0,
					)
				},
			)
			loading -> content + LoadingFooter()
			else -> content
		}
		return RenderSnapshot(current.epoch, items, current.progress, loading, isolation, policy,
			hide, membership, hiddenCount, current, sourceRevision, hasResultsOnly, flat)
	}

	val list: StateFlow<List<ListModel>> = renderSnapshots.map { it.items }
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState))

	init {
		// A real policy change can require a new query. A provider change only
		// retires that provider's obsolete rows; it never resets the other sources.
		viewModelScope.launch(Dispatchers.Main) {
			searchCache.policies.collect { current ->
				if (current.mutations == 0 && current != frame.value.policy && searchActive &&
					executionToken?.let(executionOwner::isCurrent) == true) {
					doSearch(reuseRemote = true)
				}
			}
		}
		viewModelScope.launch(Dispatchers.Main) {
			sourceRevisions.collect {
				val token = executionToken ?: return@collect
				val snapshot = frame.value
				val obsolete = withContext(Dispatchers.Default) {
					snapshot.groups.mapNotNull { it.remote?.takeUnless { validity -> validity.isCurrent() } }
				}
				if (obsolete.isNotEmpty()) publish(token) {
					// Decoration may replace a Group while this scan is suspended. Retire
					// the invalid executable ticket, not the old presentation object.
					updateFrame(groups = frame.value.groups.filterNot { group ->
						group.remote?.let { validity -> obsolete.any { it.name == validity.name && it.matches(validity) } } == true
					})
				}
			}
		}
		viewModelScope.launch(Dispatchers.Main) {
			val isolation = PrivateFavouritesIsolation.searchRevision
			val additions = LocalMangaIndex.normalDownloadAdditions
			val edits = PrivateFavouritesIsolation.normalEdits
			var previous = Triple(isolation.value, additions.value, edits.value)
			combine(isolation, additions, edits) { revision, downloads, edit -> Triple(revision, downloads, edit) }.collect { next ->
				if (next == previous) return@collect
				val (current, downloads, edit) = next
				if (edit.mutations != 0) return@collect
				val edited = edit != previous.third
				val redecorate = edited || downloads != previous.second
				previous = next
				val token = executionToken ?: return@collect
				if (current.mutations == 0 && searchActive && executionOwner.isCurrent(token)) {
					refreshProjections(token, isNovelScope, edited)
					refreshRemoteProjections(token, current, redecorate)
				}
			}
		}
	}

	fun getItems(ids: LongSet): Set<Manga> {
		if (!isRenderEpochCurrent(frame.value.epoch)) return emptySet()
		val snapshot = visibleGroups()
		val result = ArraySet<Manga>(ids.size)
		snapshot.forEach { group ->
			for (item in group.list) {
				if (item.id in ids) result.add(item.manga)
			}
		}
		return result
	}

	/**
	 * Use the exact bound row and its originating group. Stable manga ID equality cannot identify
	 * a Local physical copy, and an old adapter row must not be resolved to a newer public row.
	 * This is the immediate pre-dispatch snapshot check; it does not grant a policy lease.
	 */
	internal suspend fun authorizeActionItems(items: Collection<MangaListModel>): List<MangaListModel> =
		withContext(Dispatchers.IO) {
			if (items.isEmpty() || !isRenderEpochCurrent(frame.value.epoch)) return@withContext emptyList()
			val snapshot = visibleGroups()
			// A superseded Local row may be re-resolved only when it was rendered
			// in the Local group this search rendered immediately before the
			// current one, under the same private-visibility generation. A
			// republication caused by a visibility change therefore never
			// resurrects rows captured under the old visibility, while a
			// republication at unchanged visibility (a finished download
			// reloading the Local group) still revives the tap.
			val bridgeRows = previousLocalRowBridge?.takeIf {
				it.epoch == frame.value.epoch &&
					it.generation == PrivateFavouritesIsolation.searchRevision.value.generation
			}?.group?.list
			val accepted = ArrayList<Pair<SearchResultsListModel, MangaListModel>>()
			for (group in snapshot) {
				// A bound row can be superseded by an equivalent row when its group is
				// republished (e.g. the decoration pass). Re-resolving it inside a
				// non-Local group is safe: action identity includes source and URL, and
				// the per-group validation below still decides. Local rows keep exact
				// instance semantics because stable identity cannot distinguish
				// physical copies — with one narrow exception: a Local row's URL is
				// its physical file path, so a superseded Local row that was part
				// of the immediately previous rendered Local group (see bridgeRows)
				// may be re-resolved when exactly one current row carries the same
				// id and path. The target revalidation below still decides.
				val localUniqueKeys = if (group.source == LocalMangaSource) {
					group.list.groupingBy { it.manga.id to it.manga.url }.eachCount()
						.filterValues { it == 1 }.keys
				} else {
					emptySet()
				}
				val requested = group.list.filter { row ->
					items.any { tapped ->
						tapped === row || if (group.source == LocalMangaSource) {
							bridgeRows != null && bridgeRows.any { it === tapped } &&
								tapped.manga.id == row.manga.id && tapped.manga.url == row.manga.url &&
								(row.manga.id to row.manga.url) in localUniqueKeys
						} else {
							// A superseded hidden remote hit must not be revived as a different
							// group's intentionally visible Favourites/History representation.
							(!hideLibraryState.value || libraryMembership.value?.let {
								it.isCurrent && tapped.id !in it.ids
							} == true) && tapped.manga.matchesActionIdentity(row.manga)
						}
					}
				}
				if (requested.isEmpty()) continue
				val allowed = runCatchingCancellable {
					when {
						group.source == LocalMangaSource -> {
							val ids = requested.mapTo(HashSet()) { it.id }
							val valid = searchHelperFactory.create(LocalMangaSource).revalidateLocalTargetIds(
								group.localTargets.filter { it.manga.id in ids },
							)
							requested.filter { it.id in valid }
						}
						group.titleResId == R.string.favourites -> {
							val current = favouritesRepository.search(query, kind, Int.MAX_VALUE)
							requested.filter { row -> current.any { it.matchesActionIdentity(row.manga) } }
						}
						group.titleResId == R.string.history -> {
							val current = historyRepository.search(query, kind, Int.MAX_VALUE)
							requested.filter { row -> current.any { it.matchesActionIdentity(row.manga) } }
						}
						else -> if (frame.value.groups.any { it.isProjectedGroup(group) && it.remote?.isCurrent() == true }) {
							requested
						} else {
							emptyList()
						}
					}
				}.getOrDefault(emptyList())
				allowed.forEach { accepted += group to it }
			}
			accepted.filter { (group, row) ->
				visibleGroups().any { it === group } && isCurrentActionItem(row)
			}.map { it.second }
		}

	internal fun isCurrentActionItem(item: MangaListModel): Boolean =
		isRenderEpochCurrent(frame.value.epoch) &&
		visibleGroups().any { group -> group.list.any { it === item } } &&
		(!settings.isNsfwContentDisabled || (!item.manga.isNsfw() && !item.toMangaWithOverride().isNsfw()))

	internal fun isCurrentActionGroup(group: SearchResultsListModel): Boolean =
		isRenderEpochCurrent(frame.value.epoch) && visibleGroups().any { it === group } &&
		(!hideLibraryState.value || !hasResultsOnlyState.value || group.list.isNotEmpty() || group.isLoading || group.error != null) &&
		(!settings.isNsfwContentDisabled || !group.source.isNsfw())

	internal suspend fun authorizeActionGroup(group: SearchResultsListModel): SearchResultsListModel? {
		val current = resolveCurrentActionGroup(group) ?: return null
		return if (current.source == LocalMangaSource) {
			current.takeIf { authorizeActionItems(current.list).isNotEmpty() }
		} else if (current.source === UnknownMangaSource) null else withContext(Dispatchers.IO) {
			current.takeIf {
				val frameGroup = frame.value.groups.firstOrNull {
					it.isProjectedGroup(current)
				}
				// A per-source group that is still loading has no outcome to protect yet:
				// Show all may open the source's own list screen, which runs that source's
				// search itself instead of waiting for its turn in the global search.
				val stillLoading = frameGroup != null && frameGroup.remote == null &&
					current.titleResId == 0 && current.isLoading
				// A completed result can carry a source-specific prepared filter.
				// Do not carry that filter across an executable-source replacement.
				(stillLoading || frameGroup?.remote?.isCurrent() == true) &&
					isCurrentActionGroup(current)
			}
		}
	}

	/**
	 * A group model held by the adapter may have been superseded by a republication with an
	 * equal merge identity (source + title resource). Re-resolve it to the current model so a
	 * tap is not dropped only because the group was republished after the row was bound. All
	 * validations then run against the resolved model. Local keeps exact-instance semantics:
	 * an obsolete Local group must never be resolved to a newer one.
	 */
	private fun resolveCurrentActionGroup(group: SearchResultsListModel): SearchResultsListModel? {
		if (isCurrentActionGroup(group)) return group
		if (group.source == LocalMangaSource) return null
		return visibleGroups().firstOrNull {
			it.source == group.source && it.titleResId == group.titleResId && isCurrentActionGroup(it)
		}
	}

	internal fun findUnambiguousActionItem(manga: Manga): MangaListModel? =
		visibleGroups().flatMap { it.list }.filter { it.manga.matchesActionIdentity(manga) }.singleOrNull()

	private fun Manga.matchesActionIdentity(other: Manga): Boolean =
		id == other.id && source.name == other.source.name && url == other.url &&
			isNovelContent == isNovelScope

	@MainThread
	fun retry() {
		doSearch()
	}

	val isPinnedOnly: Boolean
		get() = sourceModeState.value == SearchSourceMode.PINNED_ONLY

	val isLocalOnly: Boolean
		get() = localOnly.value

	fun setPinnedOnly(value: Boolean) {
		setSourceMode(if (value) SearchSourceMode.PINNED_ONLY else SearchSourceMode.ALL_SOURCES)
	}

	fun setSourceMode(mode: SearchSourceMode) {
		if (isLocalMore) return
		val selected = if (mode == SearchSourceMode.PINNED_ONLY) mode else SearchSourceMode.ALL_SOURCES
		if (sourceModeState.value == selected) return
		searchPreferences.globalMode = selected
		settings.isSearchPinnedOnly = selected == SearchSourceMode.PINNED_ONLY
		sourceModeState.value = selected
		doSearch(reuseRemote = true)
	}

	fun setHasResultsOnly(value: Boolean) {
		if (isLocalMore) return
		if (hasResultsOnlyState.value == value) return
		searchPreferences.globalHasResultsOnly = value
		hasResultsOnlyState.value = value
	}

	fun setFlatView(value: Boolean) {
		if (isLocalMore) return
		if (flatViewState.value == value) return
		searchPreferences.globalFlatView = value
		flatViewState.value = value
	}

	fun setHideLibrary(value: Boolean) {
		if (isLocalMore) return
		if (hideLibraryState.value == value) return
		searchPreferences.globalHideLibrary = value
		hideLibraryState.value = value
		// This is a visibility-only change: pending providers and terminal outcomes keep ownership.
	}

	fun resetFilters() {
		if (isLocalMore) return
		searchPreferences.resetGlobal()
		settings.isSearchPinnedOnly = false
		settings.isSearchLocalOnly = false
		sourceModeState.value = SearchSourceMode.ALL_SOURCES
		hasResultsOnlyState.value = true
		flatViewState.value = false
		hideLibraryState.value = false
		localOnly.value = false
		doSearch(reuseRemote = true)
	}

	fun setLocalOnly(value: Boolean) {
		if (isLocalMore) return
		if (localOnly.value != value) {
			settings.isSearchLocalOnly = value
			localOnly.value = value
			doSearch(reuseRemote = true)
		}
	}

	@MainThread
	private fun doSearch(reuseRemote: Boolean = false, claimOwnership: Boolean = false) {
		if (!searchActive) return
		val novelScope = isNovelScope
		val local = localOnly.value
		val policy = searchCache.capturePolicy()
		val reset = {
			if (!reuseRemote) remoteOutcomes.clearScope(novelScope)
			remoteOutcomes.clearInvalid { it.policy != policy }
			frame.value = Frame(frame.value.epoch + 1, emptyList(), GlobalSearchProgress(), policy, !local, true)
			errorEvent.value = null
			loadingCounter.value = 1
		}
		val epoch = (if (claimOwnership) executionOwner.begin(reset)
			else executionToken?.let { executionOwner.restart(it, reset) }) ?: return
		executionToken = epoch
		searchJob?.cancel()
		projectionJob?.cancel()
		remoteProjectionJob?.cancel()
		// Local work never waits for a cancelled remote provider to drain.
		refreshProjections(epoch, novelScope)
		if (local) return
		searchJob = launchJob(Dispatchers.Default) {
			try {
				coroutineScope {
					// Projection children are outside the remote drain and parser permits.
					val projectionScope = this
					val plan = prepareRemotePlan(novelScope)
					val retained = plan.scopedSources.mapIndexedNotNull { index, source ->
						val validity = remoteValidity(source.name) ?: return@mapIndexedNotNull null
						val outcome = remoteOutcomes.retained(novelScope, source.name, validity) ?: return@mapIndexedNotNull null
						Triple(index, source, validity to outcome)
					}
					val completed = retained.mapTo(HashSet()) { it.first }
					val pending = plan.scopedSources.withIndex().filterNot { it.index in completed }
					publish(epoch) { updateFrame(progress = GlobalSearchProgress(completed.size, plan.scopedSources.size)) }
					// Show retained hits even while the previous provider invocation drains.
					for ((index, source, saved) in retained) {
						val (validity, outcome) = saved
						projectionScope.launch { publishOutcome(epoch, source, index, plan, outcome, validity, 0) }
					}
					val placeholders = pending.map { (index, source) ->
						Group(SearchResultsListModel(0, source, null, null, emptyList(), null, isLoading = true,
							rank = sourceRank(source, index, plan.pinned, plan.popularOrder, null)))
					}
					publish(epoch) { mergeResults(placeholders) }
					executionOwner.run(epoch) {
						val semaphore = Semaphore(MAX_PARALLELISM)
						for ((index, source) in pending) launch {
							val fetched = semaphore.withPermit {
								val validity = remoteValidity(source.name) ?: return@withPermit null
								val outcome = runCatchingCancellable {
									searchHelperFactory.create(source).searchOwned(query, kind, executionOwner, epoch)
								}
								if (!validity.isCurrent() || (outcome.isSuccess && outcome.getOrNull() == null)) null
								else validity to outcome
							}
							if (fetched != null) {
								val (validity, outcome) = fetched
								publish(epoch) { remoteOutcomes.record(novelScope, source.name, validity, outcome) }
								// No database or card decoration holds a parser permit or the drain barrier.
								projectionScope.launch { publishOutcome(epoch, source, index, plan, outcome, validity, 1) }
							} else discardRemote(epoch, source)
						}
					}
				}
			} finally {
				publish(epoch) {
					updateFrame(remoteLoading = false)
				}
			}
		}
		searchJob?.let { executionOwner.attach(epoch, it) }
	}

	private fun refreshProjections(epoch: Long, novelScope: Boolean, edited: Boolean = false) {
		projectionJob?.cancel()
		val revision = PrivateFavouritesIsolation.searchRevision.value
		val edit = PrivateFavouritesIsolation.normalEdits.value
		if (revision.mutations != 0) return
		if (!edited) publish(epoch) { updateFrame(localLoading = true) }
		projectionJob = launchJob(Dispatchers.Default) {
			try {
				// Independent groups publish as they complete. A cold filesystem scan is
				// not a prerequisite for favourites, history or remote search.
				coroutineScope {
					fun project(favourites: Boolean = false, search: suspend () -> SearchResultsListModel?) = launch {
						val model = runCatchingCancellable { search() }.getOrNull()
						if (isActive) publish(epoch) {
							PrivateFavouritesIsolation.publishIfCurrent(revision) {
								if (edit != PrivateFavouritesIsolation.normalEdits.value) return@publishIfCurrent
								if (model != null) mergeResults(listOf(Group(model, isolation = revision)))
								else if (favourites) {
									// The last matching favourite can disappear without an isolation change.
									updateFrame(groups = frame.value.groups.filterNot { it.model.titleResId == R.string.favourites })
								}
							}
						}
					}
					if (isLocalMore) project { searchLocalMore(novelScope) }
					else {
						project(favourites = true) { searchFavorites(novelScope) }
						project { searchHistory(novelScope) }
						project { searchLocal(epoch, novelScope) }
					}
				}
			} finally {
				publish(epoch) {
					if (PrivateFavouritesIsolation.searchRevision.value == revision) updateFrame(localLoading = false)
				}
			}
		}
	}

	private fun discardRemote(epoch: Long, source: MangaSource) {
		publish(epoch) {
			updateFrame(groups = frame.value.groups.filterNot { it.model.source.name == source.name && it.model.titleResId == 0 },
				progress = frame.value.progress.copy(total = (frame.value.progress.total - 1).coerceAtLeast(frame.value.progress.completed)))
		}
	}

	override fun onCleared() {
		retireExecution()
		super.onCleared()
	}

	private data class RemotePlan(
		val scopedSources: List<MangaSource>,
		val pinned: Set<MangaSource>,
		val popularOrder: Map<MangaSource, Int>,
	)

	private suspend fun prepareRemotePlan(novelScope: Boolean): RemotePlan {
		sourcesRepository.ensureExternalSourcesReady()
		val allSources = sourcesRepository.getSearchEnabledSources()
			.filter { it.isNovelContentSource == novelScope }
		val pinned = sourcesRepository.getPinnedSources().toSet()
		val popularOrder = historyRepository.getPopularSources(POPULAR_SOURCE_LIMIT, FavouriteSpace.NORMAL)
			.withIndex().associate { (index, source) -> source to index }

		val scopedSources = allSources
			.filter { sourceModeState.value != SearchSourceMode.PINNED_ONLY || it in pinned }
			.sortedWith(compareBy<MangaSource>({ if (it in pinned) 0 else 1 }, { popularOrder[it] ?: Int.MAX_VALUE }))

		return RemotePlan(scopedSources, pinned, popularOrder)
	}

	private suspend fun publishOutcome(
		epoch: Long, source: MangaSource, index: Int, plan: RemotePlan,
		outcome: Result<SearchResults?>, validity: RemoteValidity, complete: Int,
	) {
		val result = outcome.getOrNull()
		val manga = result?.manga.orEmpty().distinctBy { it.dedupeKey() }
		val rank = sourceRank(source, index, plan.pinned, plan.popularOrder, manga.firstOrNull())
		val raw = SearchResultsListModel(
			titleResId = 0, source = source,
			listFilter = result?.takeIf { it.manga.isNotEmpty() }?.listFilter,
			sortOrder = result?.takeIf { it.manga.isNotEmpty() }?.sortOrder,
			list = manga.map { MangaGridModel(it, null, 0, null, false, false,
				isTitleOverCover = settings.isTitleOverCover, isGridSpacingIncreased = settings.isGridSpacingIncreased) },
			error = outcome.exceptionOrNull(), rank = rank,
		)
		if (!validity.isCurrent()) {
			if (complete != 0) discardRemote(epoch, source)
			return
		}
		// Keep raw results independently of the visibility projection. When rating overrides
		// need a fresh Normal-safe read, publish only a loading header until that read completes.
		val public = if (validity.policy.nsfwDisabled && manga.isNotEmpty()) {
			raw.copy(list = emptyList(), isLoading = true)
		} else raw
		publish(epoch) { mergeResults(listOf(Group(public, public, remote = validity, rawModel = raw)), complete) }
		if (manga.isNotEmpty()) projectRemoteGroup(epoch, raw, validity, PrivateFavouritesIsolation.searchRevision.value)
	}

	private fun refreshRemoteProjections(
		epoch: Long,
		revision: PrivateFavouritesIsolation.SearchRevision,
		redecorate: Boolean,
	) {
		remoteProjectionJob?.cancel()
		if (revision.mutations != 0) return
		val groups = frame.value.groups.filter {
			it.rawModel?.list?.isNotEmpty() == true && (redecorate || it.isolation != revision)
		}
		remoteProjectionJob = launchJob(Dispatchers.Default) {
			// Local membership or Private transitions never re-execute the provider. Limit
			// decoration work independently of the provider execution/drain semaphore.
			coroutineScope {
				val permits = Semaphore(2)
				for (group in groups) launch {
					permits.withPermit {
						val raw = group.rawModel ?: return@withPermit
						val validity = group.remote ?: return@withPermit
						projectRemoteGroup(epoch, raw, validity, revision)
					}
				}
			}
		}
	}

	private suspend fun projectRemoteGroup(
		epoch: Long,
		raw: SearchResultsListModel,
		validity: RemoteValidity,
		revision: PrivateFavouritesIsolation.SearchRevision,
	) {
		if (revision.mutations != 0 || PrivateFavouritesIsolation.searchRevision.value != revision ||
			!executionOwner.isCurrent(epoch) || !validity.isCurrent()) return
		// An in-flight provider decoration can finish after a post-commit badge refresh.
		val downloads = LocalMangaIndex.normalDownloadAdditions.value
		val edit = PrivateFavouritesIsolation.normalEdits.value
		val mapped = runCatchingCancellable { mangaListMapper.toNormalSearchGridModels(raw.list.map { it.manga }) }
		val decorated = mapped.getOrNull()
		if (decorated == null && !validity.policy.nsfwDisabled) return
		val public = if (decorated == null) raw.copy(list = emptyList(), error = mapped.exceptionOrNull())
		else if (validity.policy.nsfwDisabled) {
			raw.copy(list = raw.list.filter { row -> decorated.any { it.manga === row.manga } })
		} else raw
		if (!validity.isCurrent()) return
		publish(epoch) {
			PrivateFavouritesIsolation.publishIfCurrent(revision) {
				if (downloads == LocalMangaIndex.normalDownloadAdditions.value && edit == PrivateFavouritesIsolation.normalEdits.value &&
					validity.isCurrent() && frame.value.groups.any { it.rawModel === raw && it.remote == validity }) {
					mergeResults(listOf(Group(public.copy(list = decorated.orEmpty()), public, revision, validity, raw)))
				}
			}
		}
	}

	private suspend fun searchHistory(novelScope: Boolean): SearchResultsListModel? = runCatchingCancellable {
		historyRepository.search(query, kind, Int.MAX_VALUE)
			.filter { it.isNovelContent == novelScope }
			.distinctBy { it.dedupeKey() }
	}.fold(
		onSuccess = { result ->
			if (result.isEmpty()) null else SearchResultsListModel(
				titleResId = R.string.history,
				source = UnknownMangaSource,
				list = mangaListMapper.toNormalSearchGridModels(manga = result),
				error = null,
				listFilter = null,
				sortOrder = null,
				rank = -200,
			)
		},
		onFailure = { null },
	)

	private suspend fun searchFavorites(novelScope: Boolean): SearchResultsListModel? = runCatchingCancellable {
		favouritesRepository.search(query, kind, Int.MAX_VALUE)
			.filter { it.isNovelContent == novelScope }
			.distinctBy { it.dedupeKey() }
	}.fold(
		onSuccess = { result ->
			if (result.isEmpty()) null else SearchResultsListModel(
				titleResId = R.string.favourites,
				source = UnknownMangaSource,
				list = mangaListMapper.toNormalSearchGridModels(
					manga = result,
					flags = MangaListMapper.NO_FAVORITE,
				),
				error = null,
				listFilter = null,
				sortOrder = null,
				rank = -300,
			)
		},
		onFailure = { null },
	)

	@MainThread
	internal fun loadMoreLocal() {
		if (!isLocalMore || projectionJob?.isActive == true || !isRenderEpochCurrent(frame.value.epoch) ||
			visibleGroups().singleOrNull()?.hasMoreLocalTargets != true || localMorePages == Int.MAX_VALUE) return
		localMorePages++
		savedStateHandle["normal_local_pages"] = localMorePages
		doSearch(reuseRemote = true)
	}

	private suspend fun searchLocalMore(novelScope: Boolean): SearchResultsListModel {
		val helper = searchHelperFactory.create(LocalMangaSource)
		return runCatchingCancellable {
			// Missing/invalid route data must never fall back to an unscoped catalog.
			val filter = requireNotNull(localMoreFilter)
			val (targets, more) = helper.normalLocalPrefix(query, kind, filter, localMoreOrder, novelScope, localMorePages)
			val mapped = mangaListMapper.toNormalSearchGridModels(targets.map { it.manga }, MangaListMapper.NO_SAVED)
			val allowed = helper.revalidateLocalTargetIds(targets)
			SearchResultsListModel(0, LocalMangaSource, filter, localMoreOrder,
				mapped.filter { it.id in allowed }, null, localTargets = targets.filter { it.manga.id in allowed },
				hasMoreLocalTargets = more)
		}.getOrElse { error ->
			SearchResultsListModel(0, LocalMangaSource, localMoreFilter, localMoreOrder, emptyList(), error)
		}
	}

	private suspend fun searchLocal(epoch: Long, novelScope: Boolean): SearchResultsListModel? {
		val helper = searchHelperFactory.create(LocalMangaSource)
		return runCatchingCancellable {
			helper.searchOwned(query, kind, executionOwner, epoch, novelScope)
		}.fold(
			onSuccess = { result ->
				val scoped = result?.manga
					?.asSequence()
					?.filter { it.isNovelContent == novelScope }
					?.distinctBy { it.dedupeKey() }
					?.toList()
					.orEmpty()
				if (result == null || scoped.isEmpty()) return@fold null
				val mapped = mangaListMapper.toNormalSearchGridModels(
					manga = scoped,
					flags = MangaListMapper.NO_SAVED,
				)
				// Mapping suspends for reading/favourite/override metadata. Recheck the original
				// physical provenance afterwards; a snapshot decision is not an action lease.
				val allowed = helper.revalidateLocalResultIds(result, scoped.mapTo(HashSet()) { it.id })
				val eligible = mapped.filter { it.id in allowed }
				if (eligible.isEmpty()) null else SearchResultsListModel(
					titleResId = 0,
					source = LocalMangaSource,
					list = eligible,
					error = null,
					listFilter = result.listFilter,
					sortOrder = result.sortOrder,
					rank = -100,
					localTargets = result.localTargets.filter { it.manga.id in allowed },
				)
			},
			onFailure = { null },
		)
	}

	private fun sourceRank(
		source: MangaSource,
		fallbackIndex: Int,
		pinned: Set<MangaSource>,
		popularOrder: Map<MangaSource, Int>,
		bestMatch: Manga?,
	): Int {
		val pinnedRank = if (source in pinned) 0 else 1
		val relevance = bestMatch?.let {
			val parsedQuery = parseSearchQuery(query).text
			sequenceOf(it.title).plus(it.altTitles.asSequence())
				.minOfOrNull { title -> title.levenshteinDistance(parsedQuery) }
		} ?: 999
		val usageRank = popularOrder[source] ?: POPULAR_SOURCE_LIMIT + fallbackIndex
		return relevance.coerceAtMost(999) * 10_000 + pinnedRank * 1_000 + usageRank.coerceAtMost(999)
	}

	private fun updateFrame(
		groups: List<Group> = frame.value.groups,
		progress: GlobalSearchProgress = frame.value.progress,
		remoteLoading: Boolean = frame.value.remoteLoading,
		localLoading: Boolean = frame.value.localLoading,
	) {
		frame.value = frame.value.copy(groups = groups, progress = progress,
			remoteLoading = remoteLoading, localLoading = localLoading)
		loadingCounter.value = if (frame.value.loading) 1 else 0
	}

	private fun mergeResults(items: List<Group>, complete: Int = 0) {
		if (items.isEmpty()) return
		val next = frame.value.groups.toMutableList()
		for (item in items) {
			val index = next.indexOfFirst { it.model.source == item.model.source && it.model.titleResId == item.model.titleResId }
			if (index == -1) next.add(item) else if (next[index] != item) next[index] = item
		}
		val progress = frame.value.progress
		updateFrame(next, progress.copy(completed = (progress.completed + complete).coerceAtMost(progress.total)))
	}

	private fun Manga.dedupeKey(): Pair<Long, String> = id to title.trim().lowercase()

	internal companion object {
		const val SHOW_LIBRARY = "global_show_library"
	}
}
