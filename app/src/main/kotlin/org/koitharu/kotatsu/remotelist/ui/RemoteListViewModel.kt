package org.koitharu.kotatsu.remotelist.ui

import org.koitharu.kotatsu.core.diagnostics.ExtensionObservation
import org.koitharu.kotatsu.core.diagnostics.ExtensionStep
import org.koitharu.kotatsu.core.diagnostics.PerformanceDiagnostics
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.NormalLibraryMembership
import org.koitharu.kotatsu.list.ui.model.DiscoveryVisibilityList
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaSource
import org.koitharu.kotatsu.core.model.distinctById
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.getCauseUrl
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.explore.domain.ExploreRepository
import org.koitharu.kotatsu.filter.ui.FilterCoordinator
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.ButtonFooter
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.toErrorFooter
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.mihon.MihonFilterMapper
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.tsuki.TsukiPluginManager
import org.jsoup.HttpStatusException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import javax.inject.Inject

private const val FILTER_MIN_INTERVAL = 250L

@HiltViewModel
open class RemoteListViewModel @Inject constructor(
	private val savedStateHandle: SavedStateHandle,
	mangaRepositoryFactory: MangaRepository.Factory,
	final override val filterCoordinator: FilterCoordinator,
	private val settings: AppSettings,
	protected val mangaListMapper: MangaListMapper,
	private val exploreRepository: ExploreRepository,
	sourcesRepository: MangaSourcesRepository,
	mangaDataRepository: MangaDataRepository,
	favouritesRepository: FavouritesRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges), FilterCoordinator.Owner {

	val source = if (savedStateHandle.get<Boolean>(RemoteListFragment.ARG_DIAGNOSTIC) == true) {
		// One-off diagnostic open of a broken Tsuki source: resolve it with the broken gate
		// lifted for this screen only. Any other name keeps the normal resolution.
		savedStateHandle.get<String>(RemoteListFragment.ARG_SOURCE)
			?.let { TsukiPluginManager.getDiagnosticByName(it) }
			?: MangaSource(savedStateHandle[RemoteListFragment.ARG_SOURCE])
	} else {
		MangaSource(savedStateHandle[RemoteListFragment.ARG_SOURCE])
	}
	val isRandomLoading = MutableStateFlow(false)
	val onOpenManga = MutableEventFlow<Manga>()
	val onBrokenSortFallback = MutableEventFlow<Unit>()

	protected val repository = mangaRepositoryFactory.create(source)
	private val normalCatalogue = savedStateHandle.get<Boolean>(RemoteListFragment.ARG_DISCOVERY_CATALOG) == true
	internal val discoveryEnabled = savedStateHandle.get<Boolean>(RemoteListFragment.ARG_DISCOVERY_CATALOG) != false &&
		savedStateHandle.get<Boolean>(RemoteListFragment.ARG_DIAGNOSTIC) != true

	private data class Visibility(val hide: Boolean, val generation: Long = 0)
	private val visibility = MutableStateFlow(Visibility(
		discoveryEnabled && savedStateHandle.get<Boolean>(RemoteListFragment.ARG_HIDE_LIBRARY) == true,
	))
	internal val hideLibraryEnabled: Boolean get() = visibility.value.hide
	internal val hideLibrary: StateFlow<Boolean> = visibility
		.map { it.hide }
		.stateIn(viewModelScope, SharingStarted.Eagerly, hideLibraryEnabled)

	private val libraryMembership: StateFlow<NormalLibraryMembership?> =
		(if (discoveryEnabled) favouritesRepository.observeNormalLibraryMembership() else flowOf(null))
			.withErrorHandling()
			.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	/** Raw accumulated results own provider offsets and continuation, never the displayed subset. */
	private data class CatalogFrame(
		val filter: FilterCoordinator.Snapshot,
		val raw: List<Manga>? = null,
		// Providers count returned entries, including duplicates suppressed in the grid.
		val nextOffset: Int = 0,
		val hasNext: Boolean = false,
		val error: Throwable? = null,
		val loading: Boolean = false,
		val listingGeneration: Long = 0,
		val visibilityGeneration: Long = 0,
		val membershipAtPublication: NormalLibraryMembership? = null,
	)

	private val page = MutableStateFlow(CatalogFrame(filterCoordinator.snapshot()))

	// Only the projection of the current accumulated page may initiate continuation.
	// Keeping this guard separate from row validity preserves already displayed rows
	// while an ordinary append is being mapped.
	private data class PaginationProjection(val frame: CatalogFrame, val rows: DiscoveryVisibilityList)
	@Volatile private var paginationProjection: PaginationProjection? = null
	private var requestGeneration = 0L
	private var loadingJob: Job? = null
	private var randomJob: Job? = null

	internal fun setHideLibrary(value: Boolean) {
		if (!discoveryEnabled || value == visibility.value.hide) return
		savedStateHandle[RemoteListFragment.ARG_HIDE_LIBRARY] = value
		visibility.value = Visibility(value, visibility.value.generation + 1)
	}

	override val content: StateFlow<List<ListModel>> = combine(
		page,
		observeListModeWithTriggers(normalDiscovery = discoveryEnabled),
		visibility,
		libraryMembership,
		settings.observeAsFlow(AppSettings.KEY_DISABLE_NSFW) { isNsfwContentDisabled },
	) { current, mode, filter, membership, nsfwDisabled ->
		if (current.filter != filterCoordinator.snapshot()) return@combine listOf(LoadingState)
		val list = current.raw?.let { raw -> if (nsfwDisabled) raw.filterNot { it.isNsfw() } else raw }
		if (!discoveryEnabled) {
			// Preserve diagnostic and non-Normal catalog rendering.
			return@combine buildList<ListModel> {
				when {
					list.isNullOrEmpty() && current.error != null -> add(current.error.toErrorState(
						canRetry = true,
						secondaryAction = if (current.error.getCauseUrl().isNullOrEmpty()) 0 else R.string.open_in_browser,
					))
					list == null -> add(LoadingState)
					list.isEmpty() -> add(createEmptyState(filterCoordinator.isFilterApplied))
					else -> {
						mapMangaList(this, list, mode)
						when {
							current.error != null -> add(current.error.toErrorFooter())
							current.hasNext -> add(LoadingFooter())
							else -> getFooter()?.let(::add)
						}
					}
				}
				onBuildList(this)
			}
		}
		if (membership == null || !membership.isCurrent) return@combine listOf(LoadingState)
		val eligible = mangaListMapper.toNormalDiscoveryModels(list.orEmpty(), mode)
		val visible = if (filter.hide) eligible.filterNot { it.id in membership.ids } else eligible
		val hidden = eligible.size - visible.size
		// A visibility-only update must not cause a new page request just because a shorter
		// RecyclerView now reaches the scroll threshold. Offer a manual continuation instead.
		val loadedMembershipChanged = filter.hide && list.orEmpty().any { manga ->
			(manga.id in membership.ids) != (current.membershipAtPublication?.ids?.contains(manga.id) == true)
		}
		val manualContinuation = current.hasNext && (
			(hidden > 0 && visible.isEmpty()) ||
			current.visibilityGeneration != filter.generation ||
			loadedMembershipChanged
		)
		val items = buildList<ListModel> {
			if (filter.hide) add(
				if (hidden > 0) ListHeader(textRes = R.plurals.discovery_library_hidden, quantity = hidden,
					buttonTextRes = R.string.show, payload = SHOW_LIBRARY, itemKey = SHOW_LIBRARY)
				else ListHeader(R.string.discovery_hide_library_on, R.string.discovery_hide_library_turn_off,
					SHOW_LIBRARY, itemKey = SHOW_LIBRARY),
			)
			when {
				eligible.isEmpty() && current.error != null -> add(current.error.toErrorState(
					canRetry = true,
					secondaryAction = if (current.error.getCauseUrl().isNullOrEmpty()) 0 else R.string.open_in_browser,
				))
				list == null -> add(LoadingState)
				eligible.isEmpty() -> add(createEmptyState(filterCoordinator.isFilterApplied))
				else -> {
					addAll(visible)
					when {
						current.error != null -> add(current.error.toErrorFooter())
						current.loading -> add(LoadingFooter())
						manualContinuation -> add(ButtonFooter(R.string.discovery_load_more))
						current.hasNext -> add(LoadingFooter())
						visible.isNotEmpty() -> getFooter()?.let(::add)
					}
				}
			}
			onBuildList(this)
		}
		val snapshot = DiscoveryVisibilityList(
			membership.revision, items, current.listingGeneration, membership.edit, filter.hide,
			membershipCurrent = { libraryMembership.value == membership },
		) {
			current.filter == filterCoordinator.snapshot() &&
				current.listingGeneration == page.value.listingGeneration &&
				visibility.value == filter && settings.isNsfwContentDisabled == nsfwDisabled
		}
		// A newer Normal edit will remap this page. Never publish a stale mapping or a spinner for it.
		if (!snapshot.visibilityValid) return@combine listOf(LoadingState)
		if (!snapshot.isCurrent) return@combine null
		// Storage and the committed index can both remap the same page. Keep the exact
		// published snapshot (including its action and pagination identity) if nothing changed.
		val previous = paginationProjection
		if (previous != null && previous.frame === current && previous.rows.isCurrent && items == previous.rows) {
			return@combine previous.rows
		}
		paginationProjection = PaginationProjection(current, snapshot)
		snapshot
	}.filterNotNull().stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Lazily, listOf(LoadingState))

	init {
		filterCoordinator.observe()
			.distinctUntilChanged()
			.onEach { filterState ->
				// Retire the obsolete listing before debounce, including an A -> B -> A change.
				if (page.value.filter != filterState) {
					requestGeneration++
					loadingJob?.cancel()
					page.value = CatalogFrame(filterState, listingGeneration = requestGeneration)
				}
			}
			.debounce(FILTER_MIN_INTERVAL)
			.onEach { filterState ->
				loadingJob?.cancelAndJoin()
				loadingJob = null
				if (filterState == filterCoordinator.snapshot()) loadList(filterState, false)
			}.catch { error ->
				page.value = page.value.copy(error = error, loading = false)
			}.launchIn(viewModelScope)

		launchJob(Dispatchers.Default) {
			sourcesRepository.trackUsage(source)
		}

	}

	override fun onRefresh() {
		loadList(filterCoordinator.snapshot(), append = false)
	}

	override fun onRetry() {
		loadList(filterCoordinator.snapshot(), append = !page.value.raw.isNullOrEmpty())
	}

	private fun currentPaginationRows(current: CatalogFrame): DiscoveryVisibilityList? {
		val projection = paginationProjection ?: return null
		return projection.rows.takeIf { projection.frame === current && content.value === it && it.isCurrent }
	}

	fun loadNextPage(userDriven: Boolean = false, manual: Boolean = false) {
		val current = page.value
		if (!current.hasNext || current.error != null || current.loading ||
			current.filter != filterCoordinator.snapshot()) return
		if (discoveryEnabled) {
			val snapshot = currentPaginationRows(current) ?: return
			val manualAvailable = ButtonFooter(R.string.discovery_load_more) in snapshot
			if (manual) {
				if (!manualAvailable) return
			} else {
				if (snapshot.none { it is MangaListModel }) return
				if (!userDriven && manualAvailable) return
			}
		}
		loadList(current.filter, append = true)
	}

	/**
	 * The catalogue request belongs to the Remote list screen, not to the Details destination.
	 * Cancel it synchronously at navigation handoff so Source Pack parser/network work cannot keep
	 * competing with the foreground Details request. Published list state is intentionally retained.
	 */
	fun pauseListWorkForDetailsHandoff() {
		loadingJob?.cancel()
		loadingJob = null
	}

	protected fun loadList(filterState: FilterCoordinator.Snapshot, append: Boolean): Job {
		loadingJob?.let { if (it.isActive) return it }
		val previous = page.value.takeIf { it.filter == filterState }
			?: CatalogFrame(filterState, listingGeneration = requestGeneration)
		val token = ++requestGeneration
		page.value = previous.copy(error = null, loading = true)
		val job = launchLoadingJob(Dispatchers.Main.immediate, start = CoroutineStart.LAZY) {
			val observation = if (PerformanceDiagnostics.enabled && !settings.isIncognitoModeEnabled) {
				ExtensionObservation.catalogue(source, normalCatalogue && discoveryEnabled)
			} else null
			try {
				val list = withContext(Dispatchers.Default) {
					repository.getList(
						offset = if (append) previous.nextOffset else 0,
						order = filterState.sortOrder,
						filter = filterState.listFilter,
					)
				}
				ensureActive()
				if (observation != null && !settings.isIncognitoModeEnabled) observation.report(ExtensionStep.list)
				if (token != requestGeneration || filterState != filterCoordinator.snapshot()) return@launchLoadingJob
				val prevList = previous.raw.orEmpty()
				val next = if (append) (prevList + list).distinctById() else list.distinctById()
				page.value = CatalogFrame(
					filter = filterState,
					raw = next,
					nextOffset = (if (append) previous.nextOffset else 0) + list.size,
					hasNext = if (append) next.size > prevList.size else next.isNotEmpty(),
					listingGeneration = if (append) previous.listingGeneration else token,
					visibilityGeneration = visibility.value.generation,
					membershipAtPublication = libraryMembership.value,
				)
			} catch (failure: Throwable) {
				// A provider's own timeout leaves this job active. Navigation and filter changes cancel it.
				ensureActive()
				if (token != requestGeneration || filterState != filterCoordinator.snapshot()) return@launchLoadingJob
				val e = if (failure is TimeoutCancellationException) SocketTimeoutException().initCause(failure) else failure
				if (observation != null && !settings.isIncognitoModeEnabled) observation.report(ExtensionStep.list, e)
				e.printStackTraceDebug()
				if (filterState.hasSourceSort() && e.isNotFound()) {
					page.value = previous.copy(hasNext = false, loading = false)
					filterCoordinator.resetSourceSort()
					onBrokenSortFallback.call(Unit)
					return@launchLoadingJob
				}
				page.value = previous.copy(error = e, hasNext = false, loading = false)
				if (!previous.raw.isNullOrEmpty()) errorEvent.call(e)
			} finally {
				if (token == requestGeneration && page.value.loading) page.value = previous
			}
		}
		loadingJob = job
		job.start()
		return job
	}

	internal companion object {
		const val SHOW_LIBRARY = "catalog_show_library"
	}

	protected open fun createEmptyState(canResetFilter: Boolean) = EmptyState(
		icon = R.drawable.ic_empty_common,
		textPrimary = R.string.nothing_found,
		textSecondary = 0,
		actionStringRes = if (canResetFilter) R.string.reset_filter else 0,
	)

	protected open suspend fun onBuildList(list: MutableList<ListModel>) = Unit

	protected open suspend fun mapMangaList(
		destination: MutableCollection<in ListModel>,
		manga: Collection<Manga>,
		mode: ListMode
	) = mangaListMapper.toListModelList(destination, manga, mode,
		space = FavouriteSpace.fromArgument(savedStateHandle.get<Int>(EXTRA_FAVOURITE_SPACE) ?: FavouriteSpace.NORMAL.dbValue))

	protected open fun getFooter(): ButtonFooter? {
		val filter = filterCoordinator.snapshot().listFilter
		val hasQuery = !filter.query.isNullOrEmpty()
		val hasAuthor = !filter.author.isNullOrEmpty()
		val isOneTag = filter.tags.size == 1
		return if ((hasQuery xor isOneTag xor hasAuthor) && !(hasQuery && isOneTag && hasAuthor)) {
			ButtonFooter(R.string.global_search)
		} else {
			null
		}
	}

	fun openRandom() {
		if (randomJob?.isActive == true) {
			return
		}
		randomJob = launchLoadingJob(Dispatchers.Default) {
			isRandomLoading.value = true
			val manga = exploreRepository.findRandomManga(source, 16)
			onOpenManga.call(manga)
			isRandomLoading.value = false
		}
	}

	private fun FilterCoordinator.Snapshot.hasSourceSort(): Boolean =
		listFilter.tags.any { it.key.startsWith(MihonFilterMapper.SORT_KEY_PREFIX) }

	private fun Throwable.isNotFound(): Boolean = when (this) {
		is HttpException -> code == HttpURLConnection.HTTP_NOT_FOUND
		is HttpStatusException -> statusCode == HttpURLConnection.HTTP_NOT_FOUND
		else -> cause?.isNotFound() == true
	}
}
