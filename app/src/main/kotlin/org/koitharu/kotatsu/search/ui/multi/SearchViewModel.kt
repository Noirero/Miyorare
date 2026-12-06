package org.koitharu.kotatsu.search.ui.multi

import androidx.annotation.MainThread
import androidx.collection.ArraySet
import androidx.collection.LongSet
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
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
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.kotatsu.model.KotatsuMangaSource
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.ErrorState
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.mihon.MihonExtensionManager
import org.koitharu.kotatsu.mihon.MihonNovelIdentitySnapshot
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.search.domain.LANGUAGE_LOCAL
import org.koitharu.kotatsu.search.domain.SearchExecutionOwner
import org.koitharu.kotatsu.search.domain.SearchCachePolicy
import org.koitharu.kotatsu.search.domain.SearchResultCache
import org.koitharu.kotatsu.search.domain.SearchResults
import org.koitharu.kotatsu.search.domain.SearchKind
import org.koitharu.kotatsu.search.domain.SearchSourceMode
import org.koitharu.kotatsu.search.domain.SearchSourcePreferences
import org.koitharu.kotatsu.search.domain.SearchV2Helper
import org.koitharu.kotatsu.search.domain.matchesPreferredLanguage
import org.koitharu.kotatsu.search.domain.parseSearchQuery
import org.koitharu.kotatsu.search.domain.searchLanguageCode
import org.koitharu.kotatsu.tsuki.model.TsukiSourceIdentity
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

private const val MAX_PARALLELISM = 5
private const val POPULAR_SOURCE_LIMIT = 100
private const val ACTIVE_SCOPE_KEY = "global_search_active_scope"

internal data class SearchScrollKey(val source: String, val group: Int = 0, val mangaId: Long? = null)
internal data class SearchScrollAnchor(val key: SearchScrollKey?, val position: Int, val offset: Int)

internal fun ListModel.searchScrollKey(): SearchScrollKey? = when (this) {
	is SearchResultsListModel -> if (isLoading) null else SearchScrollKey(source.name, titleResId)
	is MangaListModel -> SearchScrollKey(source.name, mangaId = id)
	else -> null
}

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
	private val activeScopeState = MutableStateFlow(
		savedStateHandle.get<Boolean>(ACTIVE_SCOPE_KEY)
			?: savedStateHandle.get<Boolean>(AppRouter.KEY_CATALOG_NOVEL_SCOPE)
			?: settings.isGlobalSearchNovelScope,
	)
	internal val activeScope: StateFlow<Boolean> = activeScopeState
	internal val isNovelScope: Boolean get() = activeScopeState.value
	internal val isLocalMore = savedStateHandle.get<Boolean>(AppRouter.KEY_NORMAL_LOCAL_SEARCH) == true
	private val localMoreFilter = savedStateHandle.get<ParcelableMangaListFilter>(AppRouter.KEY_FILTER)?.filter
	private val localMoreOrder = savedStateHandle.get<SortOrder>(AppRouter.KEY_SORT_ORDER)
	private var localMorePages = savedStateHandle.get<Int>("normal_local_pages")?.coerceAtLeast(1) ?: 1

	private val sourceModeState = MutableStateFlow(
		if (settings.isSearchPinnedOnly) SearchSourceMode.PINNED_ONLY else searchPreferences.globalMode,
	)
	val sourceMode: StateFlow<SearchSourceMode> = sourceModeState

	private val preferredLanguagesState = MutableStateFlow(searchPreferences.preferredLanguages)
	val preferredLanguages: StateFlow<Set<String>> = preferredLanguagesState

	private val hasResultsOnlyState = MutableStateFlow(searchPreferences.globalHasResultsOnly)
	val hasResultsOnly: StateFlow<Boolean> = hasResultsOnlyState

	private val flatViewState = MutableStateFlow(isLocalMore || searchPreferences.globalFlatView)
	val flatView: StateFlow<Boolean> = flatViewState

	private val hideLibraryState = MutableStateFlow(searchPreferences.globalHideLibrary)
	val hideLibrary: StateFlow<Boolean> = hideLibraryState

	private val localOnly = MutableStateFlow(isLocalMore || settings.isSearchLocalOnly)
	private val results = MutableStateFlow<List<SearchResultsListModel>>(emptyList())
	private val remotePlanState = MutableStateFlow(GlobalSearchRemotePlanState(GlobalSearchRemoteAvailability.UNKNOWN))
	private val availableLanguagesState = MutableStateFlow<List<String>>(emptyList())
	val availableLanguages: StateFlow<List<String>> = availableLanguagesState

	private val progressState = MutableStateFlow(GlobalSearchProgress())
	val searchProgress: StateFlow<GlobalSearchProgress> = progressState

	private var searchJob: Job? = null
	private val executionOwner = SearchExecutionOwner.globalSearch
	@Volatile private var executionToken: Long? = null
	// Only raw terminal outcomes are retained. Rebuild all Local and derived metadata on resume.
	private val remoteOutcomesByScope = mapOf(
		false to ConcurrentHashMap<String, RemoteOutcome>(),
		true to ConcurrentHashMap<String, RemoteOutcome>(),
	)
	// Scroll anchors are session metadata only. Never save rows or authorization in SavedStateHandle.
	private val scrollAnchors = HashMap<Boolean, SearchScrollAnchor>()

	@MainThread
	internal fun rememberScroll(anchor: SearchScrollAnchor) {
		scrollAnchors[isNovelScope] = anchor
	}

	@MainThread
	internal fun scrollAnchor(): SearchScrollAnchor? = scrollAnchors[isNovelScope]

	private data class RemoteValidity(
		val policy: SearchCachePolicy,
		val sourceTicket: Any,
		val identity: MihonNovelIdentitySnapshot?,
	) {
		fun matches(other: RemoteValidity): Boolean =
			policy == other.policy && sourceTicket === other.sourceTicket && identity === other.identity
	}

	private data class RemoteOutcome(val validity: RemoteValidity, val result: Result<SearchResults?>)

	private data class VisibilityContext(
		val isNovelScope: Boolean,
		val policy: SearchCachePolicy,
		val isolation: PrivateFavouritesIsolation.SearchRevision,
		val identity: MihonNovelIdentitySnapshot,
		val mihonRevision: Long?,
		val lnRevision: Long?,
		val kotatsuRevision: Long?,
		val tsukiRevision: Long?,
	)
	// Remote payload validity is independent of presentation, Local membership and source selection.
	// Aggregate revisions still guard publication, but unaffected source tickets retain raw outcomes.
	private fun VisibilityContext.remoteValidityFor(name: String): RemoteValidity? {
		val mihon = name.startsWith("MIHON_")
		when {
			mihon -> mihonRevision
			name.startsWith("LN_") -> lnRevision
			name.startsWith(KotatsuMangaSource.PREFIX) -> kotatsuRevision
			name.startsWith(TsukiSourceIdentity.PREFIX) -> tsukiRevision
			else -> null
		} ?: return null
		// A failed ticket probe cannot grant reuse. Let the normal helper report execution errors.
		val ticket = runCatchingCancellable { sourcesRepository.captureSearchSourceTicket(name) }.getOrNull() ?: return null
		return RemoteValidity(policy, ticket, identity.takeIf { mihon })
	}

	private fun currentMihonRevision(): Long? =
		if (!localOnly.value) sourcesRepository.captureMihonSearchRevision() else null

	private fun currentLnRevision(isNovelScope: Boolean = this.isNovelScope): Long? =
		if (isNovelScope && !localOnly.value) sourcesRepository.captureLnSearchRevision() else null

	private fun currentKotatsuRevision(isNovelScope: Boolean = this.isNovelScope): Long? =
		if (!isNovelScope && !localOnly.value) sourcesRepository.captureKotatsuSearchRevision() else null

	private fun currentTsukiRevision(isNovelScope: Boolean = this.isNovelScope): Long? =
		if (!isNovelScope && !localOnly.value) sourcesRepository.captureTsukiSearchRevision() else null

	private fun captureVisibility(isNovelScope: Boolean = this.isNovelScope) = VisibilityContext(
		isNovelScope, searchCache.capturePolicy(), PrivateFavouritesIsolation.searchRevision.value,
		MihonExtensionManager.novelIdentityState.value, currentMihonRevision(),
		currentLnRevision(isNovelScope), currentKotatsuRevision(isNovelScope), currentTsukiRevision(isNovelScope),
	)
	@Volatile private var visibilityContext = captureVisibility()
	private val renderEpochState = MutableStateFlow(0L)
	@Volatile private var searchActive = true
	private var refreshOnResume = false
	@Volatile private var restoringRemoteOnResume = false

	private fun hasCurrentVisibility(): Boolean =
		searchActive && executionToken?.let(executionOwner::isCurrent) == true && hasCurrentDependencies()

	private fun hasCurrentDependencies(): Boolean {
		val context = visibilityContext
		return context.isNovelScope == isNovelScope &&
			context.isolation.mutations == 0 &&
			context.isolation == PrivateFavouritesIsolation.searchRevision.value &&
			MihonExtensionManager.publishIfNovelIdentityCurrent(context.identity) {} &&
			context.mihonRevision == currentMihonRevision() &&
			context.lnRevision == currentLnRevision() &&
			context.kotatsuRevision == currentKotatsuRevision() &&
			context.tsukiRevision == currentTsukiRevision() &&
			searchCache.isCurrent(context.policy)
	}

	// Owner -> provider revision -> identity -> cache policy -> isolation revision. Policy owners never acquire the session lock.
	private fun publishVisibility(block: () -> Unit): Boolean {
		val context = visibilityContext
		var published = false
		val guarded = {
			MihonExtensionManager.publishIfNovelIdentityCurrent(context.identity) {
				searchCache.publishIfCurrent(context.policy) {
					PrivateFavouritesIsolation.publishIfCurrent(context.isolation) {
						if (searchActive && visibilityContext == context) {
							block()
							published = true
						}
					}
				}
			}
			Unit
		}
		val providerGuarded = {
			when {
				context.lnRevision != null -> sourcesRepository.publishIfLnSearchRevisionCurrent(context.lnRevision, guarded)
				context.kotatsuRevision != null && context.tsukiRevision != null -> sourcesRepository.publishIfKotatsuSearchRevisionCurrent(context.kotatsuRevision) {
					sourcesRepository.publishIfTsukiSearchRevisionCurrent(context.tsukiRevision, guarded)
				}
				else -> guarded()
			}
			Unit
		}
		if (context.mihonRevision != null) {
			sourcesRepository.publishIfMihonSearchRevisionCurrent(context.mihonRevision, providerGuarded)
		} else providerGuarded()
		return published
	}

	private fun publish(epoch: Long, block: () -> Unit) {
		executionOwner.publish(epoch) { publishVisibility(block) }
	}

	internal fun isRenderEpochCurrent(epoch: Long): Boolean =
		!restoringRemoteOnResume && renderEpochState.value == epoch && hasCurrentVisibility()

	internal fun renderEpochFor(items: List<ListModel>): Long? {
		val epoch = renderEpochState.value
		if (!isRenderEpochCurrent(epoch)) return null
		val current = results.value
		// Combining results and epochs can briefly produce a reset-only snapshot after
		// a valid row has been restored. Do not commit that loading flash on return.
		if (!isLocalMore && current.any { it.list.isNotEmpty() } && items.none {
			it is MangaListModel || (it is SearchResultsListModel && it.list.isNotEmpty())
		}) return null
		// The derived StateFlow can still hold a previous generation while combining flows.
		// Do not relabel those rows with the current generation.
		val liveRows = IdentityHashMap<ListModel, Boolean>()
		val flat = items.any { it is MangaListModel }
		for (group in current) {
			liveRows[group] = true
			if (flat) group.list.forEach { liveRows[it] = true }
		}
		if (items.any { (it is SearchResultsListModel || it is MangaListModel) && !liveRows.containsKey(it) }) return null
		return epoch.takeIf(::isRenderEpochCurrent)
	}

	/** Only an intentional tab selection updates the last manual choice. */
	@MainThread
	internal fun selectScope(novel: Boolean) {
		if (isLocalMore || !searchActive || novel == isNovelScope) return
		doSearch(reuseRemote = true, claimOwnership = true, resume = true, scope = novel)
		if (isNovelScope == novel) {
			savedStateHandle[ACTIVE_SCOPE_KEY] = novel
			settings.isGlobalSearchNovelScope = novel
		}
	}

	@MainThread
	internal fun setSearchActive(active: Boolean) {
		val wasActive = searchActive
		searchActive = active
		if (!active) {
			retireExecution()
			renderEpochState.value += 1
			return
		}
		if (!wasActive || refreshOnResume || !hasCurrentVisibility()) {
			// Retain valid terminal remote outcomes (including empty/error), but never old
			// authorization/ownership metadata. Only unfinished sources issue requests again.
			doSearch(reuseRemote = true, claimOwnership = true, resume = !wasActive)
		}
	}

	private fun retireExecution() {
		executionToken?.let(executionOwner::retire)
		executionToken = null
		searchJob?.cancel()
	}

	@MainThread
	internal fun dispatchCurrentItems(items: Collection<MangaListModel>, action: () -> Unit) {
		val token = executionToken ?: return
		executionOwner.publish(token) {
			publishVisibility {
				if (items.isNotEmpty() && items.all(::isCurrentActionItem)) action()
			}
		}
	}

	@MainThread
	internal fun dispatchCurrentGroup(group: SearchResultsListModel, action: () -> Unit) {
		val token = executionToken ?: return
		executionOwner.publish(token) {
			publishVisibility {
				if (isCurrentActionGroup(group)) action()
			}
		}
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
	internal class RenderSnapshot(val epoch: Long, val items: List<ListModel>, val allRemoteFailed: Boolean = false)

	internal val renderSnapshots: StateFlow<RenderSnapshot> = combine(
		results,
		// A fast search may finish before collection starts. Never require observing a loading pulse.
		combine(loadingCounter, remotePlanState) { count, plan -> count to plan },
		hasResultsOnlyState,
		flatViewState,
		renderEpochState,
	) { groups, loadState, hasResultsOnly, flat, epoch ->
		val (loadingCount, plan) = loadState
		val loading = loadingCount > 0
		val allRemoteFailed = !isLocalMore && plan.allRemoteFailed(loading, groups.count {
			it.source != LocalMangaSource && it.source !== UnknownMangaSource && !it.isLoading && it.error != null
		})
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
		} else groupContent
		val items = when {
			content.isEmpty() -> listOf(
				when {
					loading -> LoadingState
					else -> EmptyState(
						icon = R.drawable.ic_empty_common,
						textPrimary = R.string.nothing_found,
						textSecondary = if (isLocalMore) R.string.text_search_holder_secondary else when (plan.availability) {
							GlobalSearchRemoteAvailability.LOCAL_ONLY -> R.string.global_search_empty_local_only
							GlobalSearchRemoteAvailability.NO_ELIGIBLE_SOURCES -> R.string.global_search_empty_no_eligible
							GlobalSearchRemoteAvailability.FILTERED_OUT -> R.string.global_search_empty_filtered
							GlobalSearchRemoteAvailability.SELECTED -> R.string.text_search_holder_secondary
							GlobalSearchRemoteAvailability.UNKNOWN, GlobalSearchRemoteAvailability.FAILED -> R.string.global_search_empty_incomplete
						},
						actionStringRes = 0,
					)
				},
			)
			loading -> content + LoadingFooter()
			else -> content
		}
		RenderSnapshot(epoch, items, allRemoteFailed)
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, RenderSnapshot(0L, listOf(LoadingState)))

	val list: StateFlow<List<ListModel>> = renderSnapshots.map { it.items }
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState))

	init {
		savedStateHandle[ACTIVE_SCOPE_KEY] = isNovelScope
		doSearch(claimOwnership = true)
		// Always dispatch collection to Main; never call the session owner inline while
		// a policy owner is publishing a revision under its own lock.
		viewModelScope.launch(Dispatchers.Main) {
			combine(combine(searchCache.policies, PrivateFavouritesIsolation.searchRevision, MihonExtensionManager.novelIdentityState) { _, _, _ -> Unit }, sourcesRepository.mihonSearchRevision, sourcesRepository.lnSearchRevision, sourcesRepository.kotatsuSearchRevision, sourcesRepository.tsukiSearchRevision) { _, _, _, _, _ ->
				Unit
			}.collect {
				val current = captureVisibility()
				// The current publication epoch is already invalid during a mutation. Wait for the
				// owning operation to commit/finish before restarting; an index repair may be a
				// child of this search and cancelling it here would repeatedly abort the repair.
				if (current.isolation.mutations != 0 || current.policy.mutations != 0) return@collect
				if (current != visibilityContext || current.identity !== visibilityContext.identity) {
					// A superseded ViewModel cannot reclaim execution on a dependency event.
					val token = executionToken
					if (token != null && !executionOwner.isCurrent(token)) {
						refreshOnResume = true
					} else doSearch(reuseRemote = true)
				}
			}
		}
	}

	fun getItems(ids: LongSet): Set<Manga> {
		if (!hasCurrentVisibility()) return emptySet()
		val snapshot = results.value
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
			if (items.isEmpty() || !hasCurrentVisibility()) return@withContext emptyList()
			val snapshot = results.value
			val accepted = ArrayList<Pair<SearchResultsListModel, MangaListModel>>()
			for (group in snapshot) {
				val requested = group.list.filter { row -> items.any { it === row } }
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
						else -> if (sourcesRepository.getEnabledSources().any { it.name == group.source.name }) {
							requested
						} else {
							emptyList()
						}
					}
				}.getOrDefault(emptyList())
				allowed.forEach { accepted += group to it }
			}
			accepted.filter { (group, row) ->
				results.value.any { it === group } && isCurrentActionItem(row)
			}.map { it.second }
		}

	internal fun isCurrentActionItem(item: MangaListModel): Boolean =
		hasCurrentVisibility() && results.value.any { group -> group.list.any { it === item } } &&
			(!settings.isNsfwContentDisabled || (!item.manga.isNsfw() && !item.toMangaWithOverride().isNsfw()))

	internal fun isCurrentActionGroup(group: SearchResultsListModel): Boolean =
		hasCurrentVisibility() && results.value.any { it === group } &&
			(!settings.isNsfwContentDisabled || !group.source.isNsfw())

	internal suspend fun authorizeActionGroup(group: SearchResultsListModel): Boolean {
		if (!isCurrentActionGroup(group)) return false
		val allowed = if (group.source == LocalMangaSource) {
			authorizeActionItems(group.list).isNotEmpty()
		} else if (group.source === UnknownMangaSource) {
			false
		} else withContext(Dispatchers.IO) {
			runCatchingCancellable {
				sourcesRepository.getEnabledSources().any { it.name == group.source.name }
			}.getOrDefault(false)
		}
		return allowed && isCurrentActionGroup(group)
	}

	internal fun findUnambiguousActionItem(manga: Manga): MangaListModel? =
		results.value.flatMap { it.list }.filter { it.manga.matchesActionIdentity(manga) }.singleOrNull()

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
		if (sourceModeState.value == mode) return
		searchPreferences.globalMode = mode
		settings.isSearchPinnedOnly = mode == SearchSourceMode.PINNED_ONLY
		sourceModeState.value = mode
		doSearch(reuseRemote = true)
	}

	fun setPreferredLanguages(languages: Set<String>) {
		if (isLocalMore) return
		val normalized = languages.ifEmpty { searchPreferences.defaultPreferredLanguages }
		if (preferredLanguagesState.value == normalized) return
		searchPreferences.preferredLanguages = normalized
		preferredLanguagesState.value = normalized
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
		doSearch(reuseRemote = true)
	}

	fun resetFilters() {
		if (isLocalMore) return
		searchPreferences.resetGlobal()
		settings.isSearchPinnedOnly = false
		settings.isSearchLocalOnly = false
		sourceModeState.value = SearchSourceMode.ALL_SOURCES
		preferredLanguagesState.value = searchPreferences.preferredLanguages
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
	private fun doSearch(
		reuseRemote: Boolean = false,
		claimOwnership: Boolean = false,
		resume: Boolean = false,
		scope: Boolean = isNovelScope,
	) {
		val remoteOutcomes = remoteOutcomesByScope.getValue(scope)
		if (!searchActive) {
			refreshOnResume = true
			if (!reuseRemote) remoteOutcomes.clear()
			return
		}
		val switchingScope = scope != isNovelScope
		val context = captureVisibility(scope)
		val mayExecute = searchActive && context.isolation.mutations == 0 && context.policy.mutations == 0
		// Ordinary Details/rotation return: the provider/policy context is unchanged, but
		// derived metadata still needs a fresh projection. This is not a remote execution.
		val restoreBeforeDrain = resume && reuseRemote && mayExecute && !localOnly.value &&
			remoteOutcomes.isNotEmpty() && (switchingScope ||
				(context == visibilityContext && context.identity === visibilityContext.identity))
		val reset = {
			if (!reuseRemote) remoteOutcomes.clear()
			// Inactive sections do not execute. Retire obsolete policy/identity payloads in both
			// sections without probing inactive providers; exact tickets are checked on revisit.
			for (outcomes in remoteOutcomesByScope.values) {
				outcomes.entries.removeAll { (_, retained) ->
					retained.validity.policy != context.policy ||
						(retained.validity.identity != null && retained.validity.identity !== context.identity)
				}
			}
			// Check exact source tickets only on the worker, outside the execution-owner lock.
			// Local-only searches do not initialize providers to validate dormant outcomes.
			// Keep the adapter concealed until the retained payload has been freshly projected.
			// Never relabel the old Local/Private metadata with the new render generation.
			restoringRemoteOnResume = restoreBeforeDrain
			// Retire the render generation before making a new session visible.
			renderEpochState.value += 1
			remotePlanState.value = GlobalSearchRemotePlanState(
				if (localOnly.value) GlobalSearchRemoteAvailability.LOCAL_ONLY else GlobalSearchRemoteAvailability.UNKNOWN,
			)
			results.value = emptyList()
			progressState.value = GlobalSearchProgress()
			availableLanguagesState.value = emptyList()
			errorEvent.value = null
			visibilityContext = context
			activeScopeState.value = scope
			loadingCounter.value = if (mayExecute) 1 else 0
		}
		val epoch = (if (claimOwnership) executionOwner.begin(reset)
			else executionToken?.let { executionOwner.restart(it, reset) }) ?: run {
			refreshOnResume = true
			return
		}
		executionToken = epoch
		refreshOnResume = !mayExecute
		searchJob?.cancel()
		// Keep the reserved ownership token while a mutation prevents execution.
		// Its completion may restart this session, but cannot reclaim a successor.
		if (!mayExecute) return
		searchJob = launchJob(Dispatchers.Default + SkipErrors) {
			try {
				// Rebuild only already-terminal remote outcomes before waiting for cancelled
				// children to drain. No parser request or cache write occurs in this phase.
				val resumed = if (restoreBeforeDrain) {
					val plan = prepareRemotePlan(epoch, scope)
					plan to restoreRemoteResults(epoch, context, plan)
				} else null
				executionOwner.run(epoch) {
					if (resumed != null && !hasCurrentDependencies()) return@run
					if (isLocalMore) {
						upsertResult(epoch, searchLocalMore())
						return@run
					}
					// Local groups are independent. Publish each as soon as it completes instead of making
					// History and Local wait behind a potentially large Favourites query.
					val localJobs = listOf(
						launch { upsertResult(epoch, searchFavorites(scope)) },
						launch { upsertResult(epoch, searchHistory(scope)) },
						launch { upsertResult(epoch, searchLocal(epoch, scope)) },
					)
					if (localOnly.value) {
						localJobs.joinAll()
						return@run
					}

					// Local queries still start before cold external discovery. A resumed plan
					// already projected its valid terminal sources outside the remote drain barrier.
					val plan = resumed?.first ?: prepareRemotePlan(epoch, scope)
					val restored = resumed?.second.orEmpty()
					val pending = plan.scopedSources.withIndex().filterNot { it.index in restored }
					val placeholders = pending.map { (index, source) ->
						SearchResultsListModel(
							titleResId = 0,
							source = source,
							listFilter = null,
							sortOrder = null,
							list = emptyList(),
							error = null,
							isLoading = true,
							rank = sourceRank(source, index, plan.pinned, plan.preferred, plan.popularOrder, null),
						)
					}
					publish(epoch) {
						progressState.value = GlobalSearchProgress(restored.size, plan.scopedSources.size)
						// Publish the placeholder batch once instead of acquiring every revision
						// lock and copying the growing list for each source before starting requests.
						mergeResults(placeholders)
					}

					val semaphore = Semaphore(MAX_PARALLELISM)
					val sourceJobs = pending.map { (index, source) ->
						launch {
							try {
								semaphore.withPermit {
									upsertResult(epoch,
										searchSource(epoch, context, source, index, plan.pinned, plan.preferred, plan.popularOrder, plan.libraryIds),
									)
								}
							} finally {
								if (isActive) publish(epoch) {
									progressState.update { state ->
										state.copy(completed = (state.completed + 1).coerceAtMost(state.total))
									}
								}
							}
						}
					}
					(localJobs + sourceJobs).joinAll()
				}
			} catch (cancelled: CancellationException) {
				throw cancelled
			} catch (error: Exception) {
				publish(epoch) {
					remotePlanState.value = GlobalSearchRemotePlanState(GlobalSearchRemoteAvailability.FAILED)
					error.printStackTraceDebug()
					errorEvent.call(error)
				}
			} finally {
				publish(epoch) {
					finishRemoteRestore()
					loadingCounter.value = 0
				}
			}
		}
		searchJob?.let { executionOwner.attach(epoch, it) }
	}

	override fun onCleared() {
		retireExecution()
		super.onCleared()
	}

	private data class RemotePlan(
		val scopedSources: List<MangaSource>,
		val pinned: Set<MangaSource>,
		val preferred: Set<String>,
		val popularOrder: Map<MangaSource, Int>,
		val libraryIds: Set<Long>,
	)

	private suspend fun prepareRemotePlan(epoch: Long, isNovelScope: Boolean): RemotePlan {
		sourcesRepository.ensureExternalSourcesReady()
		val allSources = sourcesRepository.getEnabledSources()
			.filter { it.isNovelContentSource == isNovelScope }
		refreshAvailableLanguages(epoch, allSources)
		val pinned = sourcesRepository.getPinnedSources().toSet()
		val preferred = preferredLanguagesState.value
		val popularOrder = historyRepository.getPopularSources(POPULAR_SOURCE_LIMIT)
			.withIndex().associate { (index, source) -> source to index }
		val libraryIds = if (hideLibraryState.value) {
			favouritesRepository.getAllManga().mapTo(HashSet()) { it.id }
		} else {
			emptySet()
		}

		val scopedSources = when (sourceModeState.value) {
			SearchSourceMode.PINNED_ONLY -> allSources.filter { it in pinned }
			SearchSourceMode.PREFERRED_LANGUAGES -> allSources.filter {
				it in pinned || it.matchesPreferredLanguage(preferred)
			}
			SearchSourceMode.ALL_SOURCES -> allSources
		}.sortedWith(
			compareBy<MangaSource>(
				{ if (it in pinned) 0 else 1 },
				{ if (it.matchesPreferredLanguage(preferred)) 0 else 1 },
				{ popularOrder[it] ?: Int.MAX_VALUE },
			),
		)

		publish(epoch) {
			remotePlanState.value = GlobalSearchRemotePlanState.fromSources(allSources.size, scopedSources.size)
		}
		return RemotePlan(scopedSources, pinned, preferred, popularOrder, libraryIds)
	}

	private suspend fun restoreRemoteResults(epoch: Long, context: VisibilityContext, plan: RemotePlan): Set<Int> = coroutineScope {
		val semaphore = Semaphore(MAX_PARALLELISM)
		publish(epoch) { progressState.value = GlobalSearchProgress(0, plan.scopedSources.size) }
		val restored = plan.scopedSources.mapIndexedNotNull { index, source ->
			val retained = remoteOutcomesByScope.getValue(context.isNovelScope)[source.name] ?: return@mapIndexedNotNull null
			val validity = context.remoteValidityFor(source.name) ?: return@mapIndexedNotNull null
			if (!retained.validity.matches(validity)) return@mapIndexedNotNull null
			async {
				semaphore.withPermit {
					val group = projectRemoteOutcome(retained.result, source, index, plan.pinned, plan.preferred, plan.popularOrder, plan.libraryIds, context.isNovelScope)
					publish(epoch) {
						mergeResults(listOf(group))
						progressState.update { it.copy(completed = it.completed + 1) }
						// Do not wait for every retained source's metadata before restoring a usable row.
						if (group.list.isNotEmpty()) finishRemoteRestore()
					}
					index
				}
			}
		}.awaitAll()
		publish(epoch) { finishRemoteRestore() }
		restored.toHashSet()
	}

	// Called under the publication guard. Force a new render snapshot even if all retained
	// results are empty or no longer eligible. The old adapter epoch remains rejected.
	private fun finishRemoteRestore() {
		if (restoringRemoteOnResume) {
			restoringRemoteOnResume = false
			renderEpochState.value += 1
		}
	}

	private suspend fun searchSource(
		epoch: Long,
		context: VisibilityContext,
		source: MangaSource,
		index: Int,
		pinned: Set<MangaSource>,
		preferred: Set<String>,
		popularOrder: Map<MangaSource, Int>,
		libraryIds: Set<Long>,
	): SearchResultsListModel {
		val validity = context.remoteValidityFor(source.name)
		val remoteOutcomes = remoteOutcomesByScope.getValue(context.isNovelScope)
		val retained = remoteOutcomes[source.name]?.takeIf {
			validity != null && it.validity.matches(validity)
		}
		if (retained == null) publish(epoch) { remoteOutcomes.remove(source.name) }
		val outcome = retained?.result ?: runCatchingCancellable {
			searchHelperFactory.create(source).searchOwned(query, kind, executionOwner, epoch)
		}.also { fetched ->
			// Never extend the generic cache or mark a stale/cancelled session terminal.
			if (validity != null && kotlinx.coroutines.currentCoroutineContext().isActive && (fetched.isFailure || fetched.getOrNull() != null)) {
				publish(epoch) { remoteOutcomes[source.name] = RemoteOutcome(validity, fetched) }
			}
		}
		return projectRemoteOutcome(outcome, source, index, pinned, preferred, popularOrder, libraryIds, context.isNovelScope)
	}

	private suspend fun projectRemoteOutcome(
		outcome: Result<SearchResults?>,
		source: MangaSource,
		index: Int,
		pinned: Set<MangaSource>,
		preferred: Set<String>,
		popularOrder: Map<MangaSource, Int>,
		libraryIds: Set<Long>,
		isNovelScope: Boolean,
	): SearchResultsListModel = outcome.fold(
		onSuccess = { result ->
			val uniqueManga = result?.manga
				?.asSequence()
				?.filter { it.isNovelContent == isNovelScope }
				?.distinctBy { it.dedupeKey() }
				?.filterNot { it.id in libraryIds }
				?.toList()
				.orEmpty()
			val list = mangaListMapper.toNormalSearchGridModels(manga = uniqueManga)
			SearchResultsListModel(
				titleResId = 0,
				source = source,
				list = list,
				error = null,
				listFilter = result?.takeIf { it.manga.isNotEmpty() }?.listFilter,
				sortOrder = result?.takeIf { it.manga.isNotEmpty() }?.sortOrder,
				isLoading = false,
				rank = sourceRank(source, index, pinned, preferred, popularOrder, uniqueManga.firstOrNull()),
			)
		},
		onFailure = { error ->
			error.printStackTraceDebug()
			SearchResultsListModel(
				titleResId = 0,
				source = source,
				listFilter = null,
				sortOrder = null,
				list = emptyList(),
				error = error,
				isLoading = false,
				rank = sourceRank(source, index, pinned, preferred, popularOrder, null),
			)
		},
	)

	private suspend fun searchHistory(isNovelScope: Boolean): SearchResultsListModel? = runCatchingCancellable {
		historyRepository.search(query, kind, Int.MAX_VALUE)
			.filter { it.isNovelContent == isNovelScope }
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

	private suspend fun searchFavorites(isNovelScope: Boolean): SearchResultsListModel? = runCatchingCancellable {
		favouritesRepository.search(query, kind, Int.MAX_VALUE)
			.filter { it.isNovelContent == isNovelScope }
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
		if (!isLocalMore || loadingCounter.value != 0 || !hasCurrentVisibility() ||
			results.value.singleOrNull()?.hasMoreLocalTargets != true || localMorePages == Int.MAX_VALUE) return
		localMorePages++
		savedStateHandle["normal_local_pages"] = localMorePages
		doSearch(reuseRemote = true)
	}

	private suspend fun searchLocalMore(): SearchResultsListModel {
		val helper = searchHelperFactory.create(LocalMangaSource)
		return runCatchingCancellable {
			// Missing/invalid route data must never fall back to an unscoped catalog.
			val filter = requireNotNull(localMoreFilter)
			val (targets, more) = helper.normalLocalPrefix(query, kind, filter, localMoreOrder, isNovelScope, localMorePages)
			val mapped = mangaListMapper.toNormalSearchGridModels(targets.map { it.manga }, MangaListMapper.NO_SAVED)
			val allowed = helper.revalidateLocalTargetIds(targets)
			SearchResultsListModel(0, LocalMangaSource, filter, localMoreOrder,
				mapped.filter { it.id in allowed }, null, localTargets = targets.filter { it.manga.id in allowed },
				hasMoreLocalTargets = more)
		}.getOrElse { error ->
			SearchResultsListModel(0, LocalMangaSource, localMoreFilter, localMoreOrder, emptyList(), error)
		}
	}

	private suspend fun searchLocal(epoch: Long, isNovelScope: Boolean): SearchResultsListModel? {
		val helper = searchHelperFactory.create(LocalMangaSource)
		return runCatchingCancellable {
			helper.searchOwned(query, kind, executionOwner, epoch)
		}.fold(
			onSuccess = { result ->
				val scoped = result?.manga
					?.asSequence()
					?.filter { it.isNovelContent == isNovelScope }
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
		preferred: Set<String>,
		popularOrder: Map<MangaSource, Int>,
		bestMatch: Manga?,
	): Int {
		val pinnedRank = if (source in pinned) 0 else 1
		val languageRank = if (source.matchesPreferredLanguage(preferred)) 0 else 1
		val relevance = bestMatch?.let {
			val parsedQuery = parseSearchQuery(query).text
			sequenceOf(it.title).plus(it.altTitles.asSequence())
				.minOfOrNull { title -> title.levenshteinDistance(parsedQuery) }
		} ?: 999
		val usageRank = popularOrder[source] ?: POPULAR_SOURCE_LIMIT + fallbackIndex
		return pinnedRank * 10_000_000 + languageRank * 1_000_000 + relevance.coerceAtMost(999) * 1_000 + usageRank.coerceAtMost(999)
	}

	private fun refreshAvailableLanguages(epoch: Long, sources: List<MangaSource>) {
		val languages = sources
			.map { it.searchLanguageCode() }
			.filter { it != LANGUAGE_LOCAL }
			.distinct()
			.sorted()
		publish(epoch) { availableLanguagesState.value = languages }
	}

	private fun upsertResult(epoch: Long, item: SearchResultsListModel?) {
		if (item == null) return
		publish(epoch) { mergeResults(listOf(item)) }
	}

	// Only called within a guarded publication. Preserve the existing source/title identity.
	private fun mergeResults(items: List<SearchResultsListModel>) {
		if (items.isEmpty()) return
		results.update { current ->
			current.toMutableList().also { next ->
				for (item in items) {
					val index = next.indexOfFirst { it.source == item.source && it.titleResId == item.titleResId }
					if (index == -1) next.add(item) else next[index] = item
				}
			}
		}
	}

	private fun Manga.dedupeKey(): Pair<Long, String> = id to title.trim().lowercase()
}
