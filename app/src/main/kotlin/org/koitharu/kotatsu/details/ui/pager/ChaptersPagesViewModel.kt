package org.koitharu.kotatsu.details.ui.pager

import android.app.Activity
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.plus
import okio.FileNotFoundException
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.bookmarks.domain.BookmarksRepository
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.bookmarks.domain.SwipeBookmarkWriteResult
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty
import org.koitharu.kotatsu.core.exceptions.NoDataReceivedException
import java.time.Instant
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.toChipModel
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.TriStateOption
import org.koitharu.kotatsu.core.prefs.chapterReadKey
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.LocaleStringComparator
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.combine
import org.koitharu.kotatsu.core.util.ext.requireValue
import org.koitharu.kotatsu.core.util.ext.sortedWithSafe
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.domain.DetailsInteractor
import org.koitharu.kotatsu.details.ui.DetailsExpressiveActivity
import org.koitharu.kotatsu.details.ui.DetailsViewModel
import org.koitharu.kotatsu.details.ui.mapChapters
import org.koitharu.kotatsu.details.ui.ChapterListPresentation
import org.koitharu.kotatsu.details.ui.groupChapterRanges
import org.koitharu.kotatsu.details.ui.model.ChapterListItem
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.LocalRoutingMangaRepository
import org.koitharu.kotatsu.local.data.isEpub
import org.koitharu.kotatsu.local.library.LOCAL_LIBRARY_SCHEME
import org.koitharu.kotatsu.local.library.LocalContentReader
import org.koitharu.kotatsu.local.library.ReaderBackingLeaseContext
import org.koitharu.kotatsu.local.data.ExhentaiDownloadedCopy
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import org.koitharu.kotatsu.local.domain.DeleteLocalMangaUseCase
import org.koitharu.kotatsu.local.domain.ExhentaiDeletionApproval
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.ui.ReaderActivity
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.reader.ui.ReaderViewModel
import java.io.File
import tachiyomi.core.common.util.lang.compareToWithCollator
import org.koitharu.kotatsu.details.data.ChapterPersonalMetadata
import org.koitharu.kotatsu.details.data.ChapterPersonalRepository
import org.koitharu.kotatsu.details.data.ChapterProgressRepository

abstract class ChaptersPagesViewModel(
	@JvmField protected val settings: AppSettings,
	@JvmField protected val interactor: DetailsInteractor,
	private val bookmarksRepository: BookmarksRepository,
	private val historyRepository: HistoryRepository,
	private val downloadScheduler: DownloadWorker.Scheduler,
	private val downloadDestinationStore: DownloadDestinationStore,
	val favouriteSpace: FavouriteSpace,
	private val deleteLocalMangaUseCase: DeleteLocalMangaUseCase,
	private val localStorageChanges: SharedFlow<LocalManga?>,
	private val mangaDataRepository: MangaDataRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val chapterPersonalRepository: ChapterPersonalRepository,
	protected val chapterProgressRepository: ChapterProgressRepository,
    private val localContentReader: LocalContentReader,
	private val chapterListOptionsStore: ChapterListOptionsStore? = null,
	val chapterNotesAllowed: Boolean = true,
	ratingRouteSpace: FavouriteSpace? = null,
) : BaseViewModel() {

	val bookmarkAccess = bookmarksRepository.access(favouriteSpace)
	val ratingSpace = ratingRouteSpace?.takeIf { it == favouriteSpace }
	val chapterRatingsAllowed get() = ratingSpace != null && bookmarkAccess.validForRating()
	val mangaDetails = MutableStateFlow<MangaDetails?>(null)

	val chapterPersonalEditor = MutableStateFlow<ChapterListItem?>(null)
	val isSavingChapterPersonal = MutableStateFlow(false)

	private var chapterPersonalLoadJob: Job? = null
	private var chapterPersonalMangaId: Long? = null

	init {
		if (favouriteSpace == FavouriteSpace.PRIVATE) launchJob {
			bookmarkAccess.observe(flowOf(true), false).first { !it }
			chapterPersonalLoadJob?.cancel()
			chapterPersonalEditor.value = null
			chapterPersonalMangaId = null
		}
		if (ratingSpace == FavouriteSpace.PRIVATE) launchJob {
			bookmarkAccess.observeRatings(flowOf(true), false).first { !it }
			chapterPersonalLoadJob?.cancel()
			chapterPersonalEditor.value = null
			chapterPersonalMangaId = null
		}
	}

	fun editChapterPersonal(item: ChapterListItem) {
		if (!chapterNotesAllowed && !chapterRatingsAllowed) return
		if (isSavingChapterPersonal.value || item.personalKey.source.isBlank() || item.personalKey.url.isBlank()) return
		val mangaId = mangaDetails.value?.id ?: return
		val canRate = chapterRatingsAllowed
		chapterPersonalLoadJob?.cancel()
		chapterPersonalLoadJob = launchJob {
			val metadata = chapterPersonalRepository.get(
				mangaId, item.personalKey, bookmarkAccess, chapterNotesAllowed, canRate,
			)
			if (mangaDetails.value?.id != mangaId || (canRate && !chapterRatingsAllowed)) return@launchJob
			chapterPersonalMangaId = mangaId
			chapterPersonalEditor.value = item.copy(personalMetadata = metadata, ratingsAllowed = canRate)
		}
	}

	fun dismissChapterPersonalEditor() {
		if (!isSavingChapterPersonal.value) {
			chapterPersonalLoadJob?.cancel()
			chapterPersonalEditor.value = null
			chapterPersonalMangaId = null
		}
	}

	fun saveChapterPersonal(rating: Int?, note: String?) {
		val item = chapterPersonalEditor.value ?: return
		val manga = mangaDetails.value?.sourceManga?.takeIf { it.id == chapterPersonalMangaId } ?: return
		if (isSavingChapterPersonal.value) return
		chapterPersonalLoadJob?.cancel()
		isSavingChapterPersonal.value = true
		launchJob {
			try {
				chapterPersonalRepository.set(
					manga, item.personalKey, rating, note, bookmarkAccess,
					ratingChanged = rating != item.personalMetadata.rating,
					notesAllowed = chapterNotesAllowed,
					ratingsAllowed = item.ratingsAllowed,
					noteChanged = note?.trim()?.takeIf(String::isNotEmpty) != item.personalMetadata.note,
				)
				chapterPersonalEditor.value = null
				chapterPersonalMangaId = null
			} finally {
				isSavingChapterPersonal.value = false
			}
		}
	}

	val isSmartLocal: Boolean
		get() = getMangaOrNull()?.let { org.koitharu.kotatsu.local.library.isSmartLocalUri(it.url) } == true

	private fun smartLocalRepository() = mangaRepositoryFactory.create(LocalMangaSource) as LocalRoutingMangaRepository

	val indexedLocalBook = mangaDetails.mapLatest { details ->
		if (details?.toManga()?.url?.toUri()?.scheme == LOCAL_LIBRARY_SCHEME) {
			smartLocalRepository().getIndexedBook(details.id)
		} else null
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(5000), null)

	fun hideSmartLocal() {
		if (!isSmartLocal) return
		val manga = requireManga()
		launchLoadingJob(Dispatchers.IO) {
			smartLocalRepository().hideIndexedBook(manga.id)
			onMangaRemoved.call(manga)
		}
	}

	fun deleteSmartLocalChapters(ids: Set<Long>) {
		if (!isSmartLocal || ids.isEmpty()) return
		val manga = requireManga()
		launchLoadingJob(Dispatchers.IO) {
			smartLocalRepository().deleteIndexedChapters(manga.id, ids)
			if (smartLocalRepository().getIndexedBook(manga.id) == null) onMangaRemoved.call(manga)
		}
	}

	val readingState = MutableStateFlow<ReaderState?>(null)

	val onActionDone = MutableEventFlow<ReversibleAction>()
	val onDownloadStarted = MutableEventFlow<Unit>()

	/** Fired when a download tap was deduplicated because the chapters are already being downloaded. */
	val onDownloadAlreadyActive = MutableEventFlow<Unit>()
	val onMangaRemoved = MutableEventFlow<Manga>()
	val onOpenChapterInBrowser = MutableEventFlow<String>()

	val chaptersQuery = MutableStateFlow("")
	// Transient, explicit search mode. It does not overwrite normal chapter search or list options.
	val chapterNotesQuery = MutableStateFlow<String?>(null)
	val selectedBranch = MutableStateFlow<String?>(null)
	val selectedScanlator = MutableStateFlow<String?>(null)

	val manga = mangaDetails.map { x -> x?.toManga() }
		.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	val coverUrl = mangaDetails.map { x -> x?.coverUrl(preferLarge = !settings.isBackdropEnabled) }
		.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	val backdropUrl = mangaDetails.map { x -> x?.backdropUrl }
		.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	val chapterListOptions = MutableStateFlow(
		ChapterListOptions(
			descending = settings.isChaptersReverse,
			grid = settings.isChaptersGridView,
		),
	)
	private val chapterReadOverrides = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    private val swipeBookmarkRequests = HashSet<Pair<Long, Long>>()
    val onSwipeBookmarkMessage = MutableEventFlow<Int>()

	// Rich descriptions, cover enrichment and other presentation-only MangaDetails emissions should
	// not remap a list with hundreds/thousands of chapters. Referential chapter-list identity is enough
	// here: any real source/local chapter replacement produces a new list and therefore a new snapshot.
	private val chapterMappingDetails = mangaDetails
		.map { it }
		.distinctUntilChanged { old, new ->
			old?.id == new?.id &&
				old?.isLocal == new?.isLocal &&
				old?.sourceManga?.chapters === new?.sourceManga?.chapters &&
				old?.local?.manga?.chapters === new?.local?.manga?.chapters
		}

	val chapterBranchOptions = chapterMappingDetails
		.map { details ->
			details?.chapters?.keys
				?.filterNotNull()
				?.sortedWith(LocaleStringComparator())
				.orEmpty()
				.takeIf { (details?.chapters?.size ?: 0) > 1 }
				.orEmpty()
		}
		.distinctUntilChanged()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

	val hasAllChapterBranch = chapterMappingDetails
		.map { details -> (details?.chapters?.size ?: 0) > 1 && details?.chapters?.containsKey(null) == true }
		.distinctUntilChanged()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, false)

	val chapterScanlatorOptions = combine(chapterMappingDetails, selectedBranch) { details, branch ->
		details?.chapters?.get(branch)
			?.mapNotNull { it.scanlator?.trim()?.takeIf(String::isNotEmpty) }
			?.distinct()
			?.sortedWith(LocaleStringComparator())
			.orEmpty()
			.takeIf { it.size > 1 }
			.orEmpty()
	}
		.distinctUntilChanged()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

	private val defaultChapterBranch = chapterMappingDetails
		.map { details ->
			val keys = details?.chapters?.keys.orEmpty()
			if (null in keys) null else keys.firstOrNull()
		}
		.distinctUntilChanged()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	val isDownloadedFilterAvailable = chapterMappingDetails
		.map { details -> details != null && !details.isLocal }
		.distinctUntilChanged()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, false)

	val isChapterFilterActive = combine(
		chapterListOptions,
		selectedBranch.combine(selectedScanlator) { branch, scanlator -> branch to scanlator },
		defaultChapterBranch,
		chaptersQuery,
	) { options, branchAndScanlator, defaultBranch, query ->
		val (branch, scanlator) = branchAndScanlator
		options.hasStatusFilter || branch != defaultBranch || scanlator != null || query.isNotBlank()
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, false)

	val newChaptersCount = mangaDetails
		.map { details -> details?.let { it.id to it.isLocal } }
		.distinctUntilChanged()
		.flatMapLatest { key ->
			if (key != null && !key.second) {
				interactor.observeNewChapters(key.first, favouriteSpace)
			} else {
				flowOf(0)
			}
		}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, 0)

	val emptyReason: StateFlow<EmptyMangaReason?> = combine(
		mangaDetails,
		isLoading,
		onError.onStart { emit(null) },
	) { details, loading, error ->
		when {
			details == null || loading -> null
			details.chapters.isNotEmpty() -> null
			details.toManga().state == MangaState.RESTRICTED -> EmptyMangaReason.RESTRICTED
			error != null -> EmptyMangaReason.LOADING_ERROR
			else -> EmptyMangaReason.NO_CHAPTERS
		}
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(), null)

	// Bookmark rows are keyed by manga id. Keep the observer alive across presentation-only Details
	// updates; a genuine source-manga metadata/chapter replacement still restarts it naturally.
	val bookmarks = mangaDetails
		.map { it?.sourceManga }
		.distinctUntilChanged()
		.flatMapLatest { sourceManga ->
			if (sourceManga != null) {
				bookmarksRepository.observeBookmarks(sourceManga, bookmarkAccess).withErrorHandling()
			} else {
				flowOf(emptyList())
			}
		}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Lazily, emptyList())

	private val activeChapterDownloads = combine(
		mangaDetails.map { it?.id }.distinctUntilChanged(),
		downloadScheduler.observeWorks(),
	) { mangaId, works -> mangaId to works }
		.mapLatest { (mangaId, works) ->
			if (mangaId == null) {
				return@mapLatest ActiveChapterDownloads()
			}
			var isAll = false
			val ids = mutableSetOf<Long>()
			for (work in works) {
				if (work.state.isFinished) continue
				val task = downloadScheduler.getTask(work.id) ?: continue
				if (task.mangaId != mangaId || task.favouriteSpace != favouriteSpace) continue
				val chapterIds = task.chaptersIds
				if (chapterIds == null) {
					isAll = true
				} else {
					chapterIds.forEach(ids::add)
				}
			}
			ActiveChapterDownloads(isAll = isAll, chapterIds = ids)
		}
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, ActiveChapterDownloads())

	private val chapterPersonalMetadata = mangaDetails.map { it?.id }.distinctUntilChanged()
		.flatMapLatest { id ->
			if (id != null) chapterPersonalRepository.observe(id, bookmarkAccess, chapterNotesAllowed, ratingSpace != null)
			else flowOf(emptyMap())
		}.withErrorHandling()

	private val chapterSavedProgress = mangaDetails.map { it?.id }.distinctUntilChanged()
		.flatMapLatest { id ->
			if (id != null) chapterProgressRepository.observe(id, favouriteSpace)
			else flowOf(emptyMap())
		}.combine(chapterProgressRepository.resetRevisions) { progress, _ -> progress }
		.withErrorHandling()

	internal val chapterPresentation = combine(
		combine(
			combine(chapterMappingDetails, chapterReadOverrides, chapterSavedProgress) { manga, overrides, progress ->
				Triple(manga, overrides, progress)
			},
			readingState,
			selectedBranch.combine(selectedScanlator) { branch, scanlator -> branch to scanlator },
			newChaptersCount,
			bookmarks,
			chapterListOptions,
		) { mangaWithOverrides, currentState, branchAndScanlator, news, bookmarks, options ->
			val (manga, overrides, progress) = mangaWithOverrides
			val (branch, scanlator) = branchAndScanlator
			manga?.mapChapters(
				currentChapterId = currentState?.chapterId ?: 0L,
				newCount = news,
				branch = branch,
				bookmarks = bookmarks,
				isGrid = options.grid && manga.toManga().isEpub.not(),
				// Always map the complete Room/local snapshot. Status filters below are in-memory only.
				isDownloadedOnly = false,
				readOverrides = overrides,
				progressByKey = progress,
				currentPage = currentState?.page,
                pageResetPending = { chapterId ->
                    settings.getChapterPageResetStamp(manga.id, chapterId, favouriteSpace.dbValue) < 0
                },
			).orEmpty()
				.filter { item -> scanlator == null || item.chapter.scanlator?.trim() == scanlator }
				.map { item -> item.withTitleMode(options.titleMode) } to (currentState != null)
		},
		chapterListOptions,
		chaptersQuery.combine(chapterNotesQuery) { chapterQuery, notesQuery -> chapterQuery to notesQuery },
		activeChapterDownloads,
		chapterPersonalMetadata,
	) { mapped, options, query, activeDownloads, personalMetadata ->
		val (list, hasReadingPosition) = mapped
		val canRate = chapterRatingsAllowed
		val collection = list.map { item ->
			val metadata = personalMetadata[item.personalKey] ?: ChapterPersonalMetadata()
			if (item.personalMetadata == metadata && item.ratingsAllowed == canRate && item.notesAllowed == chapterNotesAllowed) {
				item
			} else {
				item.copy(personalMetadata = metadata, ratingsAllowed = canRate, notesAllowed = chapterNotesAllowed)
			}
		}
			.applyChapterOptions(options)
		val filtered = collection.filterChapterSearch(query.first, query.second)
		val presented = if (activeDownloads.isEmpty) {
			filtered
		} else {
			filtered.map { item ->
				item.withDownloading(!item.isDownloaded && activeDownloads.contains(item.chapter.id))
			}
		}
		// Navigation is derived after the existing search/download pipeline. The pre-search bounds
		// keep Automatic and range keys stable while either independent search mode is active.
		ChapterListPresentation(
			chapters = presented,
			ranges = if (chapterListOptionsStore != null) groupChapterRanges(collection, options.groupingMode, presented) else emptyList(),
			options = options,
			searchActive = query.second?.isNotBlank() ?: query.first.isNotEmpty(),
			hasReadingPosition = hasReadingPosition,
		)
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, ChapterListPresentation())

	val chapters = chapterPresentation.map { it.chapters }
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, emptyList())

	val quickFilter = combine(
		chapterMappingDetails,
		selectedBranch,
	) { details, branch ->
		val branches = details?.chapters?.toList()?.sortedWithSafe(
			compareBy(LocaleStringComparator()) { x -> x.first },
		).orEmpty()
		if (branches.size > 1) {
			branches.map {
				val option = ListFilterOption.Branch(titleText = it.first, chaptersCount = it.second.size)
				option.toChipModel(isChecked = it.first == branch)
			}
		} else {
			emptyList()
		}
	}

	val isScanlatorsMerged = MutableStateFlow(false)

	init {
		chapterListOptionsStore?.let { store ->
			launchJob(Dispatchers.Default) {
				mangaDetails
					.map { details -> details?.toManga()?.let { manga -> manga.id to manga.isNovelContent } }
					.distinctUntilChanged()
					.filterNotNull()
					.collect { (_, isNovel) ->
						chapterListOptions.value = store.getDefault(favouriteSpace, isNovel)
					}
			}
		}
		launchJob(Dispatchers.Default) {
			mangaDetails.map { it?.id }.distinctUntilChanged().filterNotNull()
				.flatMapLatest { mangaId ->
					// Other screens can acknowledge a manual-unread chapter while this Details VM
					// stays alive. Observe that preference instead of capturing a one-time snapshot.
					settings.observe(chapterReadKey(mangaId, favouriteSpace))
                        .onStart { emit(null) } // Restore stored overrides before observing later changes.
                        .map {
						mangaId to settings.getChapterReadOverrides(mangaId, favouriteSpace)
					}
				}
				.collect { (id, overrides) ->
					if (mangaDetails.value?.id == id) chapterReadOverrides.value = overrides
				}
		}
		launchJob(Dispatchers.Default) {
			localStorageChanges
				.collect { onDownloadComplete(it) }
		}
		launchJob(Dispatchers.Default) {
			interactor.exhentaiDownloads.collect { event ->
				if (this@ChaptersPagesViewModel is ReaderViewModel &&
					(this@ChaptersPagesViewModel.hasExhentaiSessionChoice ||
						this@ChaptersPagesViewModel.hasPinnedExhentaiVersion)) return@collect
				if (event.space != favouriteSpace || isSmartLocal || !event.local.file.exists()) return@collect
				mangaDetails.update { current ->
					if (current == null || current.id != event.mangaId || !current.isOfficialExhentai) {
						current
					} else {
						val details = current.copy(localManga = event.local)
						if (isScanlatorsMerged.value) details.withMergedBranches() else details
					}
				}
			}
		}
		launchJob(Dispatchers.Default) {
			LocalMangaIndex.rebuildEvents.collect {
				if (!isSmartLocal) onLocalIndexRebuilt()
			}
		}
		launchJob(Dispatchers.Default) {
			val repository = mangaRepositoryFactory.create(LocalMangaSource) as? LocalRoutingMangaRepository
				?: return@launchJob
			repository.smartLocalChanges.collect {
				if (mangaDetails.value?.toManga()?.url?.toUri()?.scheme == LOCAL_LIBRARY_SCHEME) {
					onLocalIndexRebuilt()
				}
			}
		}
		launchJob(Dispatchers.Default) {
			val id = mangaDetails.filterNotNull().first().id
			isScanlatorsMerged.value = mangaDataRepository.isScanlatorsMerged(id)
		}
	}

	abstract fun reload()

	fun setScanlatorsMerged(isMerged: Boolean) {
		launchJob(Dispatchers.Default) {
			val manga = mangaDetails.requireValue().sourceManga
			mangaDataRepository.setScanlatorsMerged(manga, isMerged)
			isScanlatorsMerged.value = isMerged
			selectedBranch.value = null
			selectedScanlator.value = null
			reload()
		}
	}

	fun setSelectedBranch(branch: String?) {
		selectedBranch.value = branch
		selectedScanlator.value = null
	}

	fun setSelectedScanlator(scanlator: String?) {
		selectedScanlator.value = scanlator
	}

	fun setDownloadedOnly(value: Boolean) = updateChapterOptions { copy(downloadedOnly = value) }

	fun setUnreadOnly(value: Boolean) = updateChapterOptions { copy(unreadOnly = value) }

	fun setBookmarkedOnly(value: Boolean) = updateChapterOptions { copy(bookmarkedOnly = value) }

	fun setNewOnly(value: Boolean) = updateChapterOptions { copy(newOnly = value) }

	fun setChapterSortMode(mode: ChapterSortMode) {
		val previous = chapterListOptions.getAndUpdate { current ->
			if (current.sortMode == mode) current.copy(descending = !current.descending) else current.copy(sortMode = mode)
		}
		if (previous.sortMode == mode) {
			settings.isChaptersReverse = !previous.descending
		}
	}

	fun toggleChapterSortDirection() {
		val options = chapterListOptions.updateAndGet { it.copy(descending = !it.descending) }
		settings.isChaptersReverse = options.descending
	}

	fun setChapterTitleMode(mode: ChapterTitleMode) = updateChapterOptions { copy(titleMode = mode) }

	fun setChaptersGridView(value: Boolean) = updateChapterOptions { copy(grid = value) }

	fun setChapterGroupingMode(mode: ChapterGroupingMode) {
		val store = chapterListOptionsStore ?: return
		val manga = getMangaOrNull() ?: return
		store.setGroupingMode(favouriteSpace, manga.isNovelContent, mode)
		updateChapterOptions { copy(groupingMode = mode) }
	}

	fun saveChapterOptionsAsDefault() {
		val store = chapterListOptionsStore ?: return
		val manga = getMangaOrNull() ?: return
		store.setDefault(favouriteSpace, manga.isNovelContent, chapterListOptions.value)
	}

	fun resetChapterOptions() {
		val manga = getMangaOrNull() ?: return
		chapterListOptions.value = chapterListOptionsStore?.getDefault(favouriteSpace, manga.isNovelContent)
			?: ChapterListOptions(
				descending = settings.isChaptersReverse,
				grid = settings.isChaptersGridView,
			)
		selectedBranch.value = defaultChapterBranch.value
		selectedScanlator.value = null
		chaptersQuery.value = ""
	}

	private inline fun updateChapterOptions(transform: ChapterListOptions.() -> ChapterListOptions) {
		chapterListOptions.update { current -> current.transform() }
	}

	fun performChapterSearch(query: String?) {
		if (query != null) chapterNotesQuery.value = null
		chaptersQuery.value = query?.trim().orEmpty()
	}

	fun performChapterNoteSearch(query: String) {
		chapterNotesQuery.value = query
	}

	fun exitChapterNoteSearch() {
		chapterNotesQuery.value = null
	}

	fun getMangaOrNull(): Manga? = mangaDetails.value?.toManga()

	fun getSourceMangaOrNull(): Manga? = mangaDetails.value?.sourceManga


	fun requireManga() = mangaDetails.requireValue().toManga()

	/** Chapter taps reuse their own saved position; the legacy global cursor remains authoritative. */
	suspend fun getChapterResumeState(item: ChapterListItem): ReaderState {
		val mangaId = mangaDetails.value?.id
		if (mangaId != null && getMangaOrNull()?.isNovelContent != true &&
			settings.shouldResetChapterPage(mangaId, item.chapter.id, favouriteSpace)
		) return ReaderState(item.chapter.id, 0, 0)
		val current = readingState.value
		if (item.isCurrent && current?.chapterId == item.chapter.id) return current
		val position = if (mangaId != null && getMangaOrNull()?.isNovelContent != true) {
			chapterProgressRepository.get(mangaId, favouriteSpace, item.personalKey, item.chapter.id)
		} else null
		return if (position != null) {
			ReaderState(item.chapter.id, position.page, position.scroll)
		} else ReaderState(item.chapter.id, 0, 0)
	}

	/** A new normal-reader visit supersedes a previous manual-unread action on that chapter only. */
	protected fun acknowledgeChapterVisit(mangaId: Long, chapterId: Long) {
		if (settings.getChapterReadOverrides(mangaId, favouriteSpace)[chapterId] != false) return
		settings.setChapterReadOverride(mangaId, chapterId, true, favouriteSpace)
		if (mangaDetails.value?.id == mangaId) {
			chapterReadOverrides.update { it + (chapterId to true) }
		}
	}


	open suspend fun getChapterOpenMode(chapterId: Long): ChapterOpenMode {
		if (!settings.isChapterJumpDialogEnabled) {
			return ChapterOpenMode.NORMAL
		}
		val details = mangaDetails.value ?: return ChapterOpenMode.NORMAL
		val manga = details.toManga()
		val history = runCatchingCancellable {
			historyRepository.getOne(manga, favouriteSpace)
		}.getOrNull() ?: return ChapterOpenMode.NORMAL
		if (chapterId == history.chapterId) {
			return ChapterOpenMode.NORMAL
		}
		if (interactor.observeIncognitoMode(flowOf(manga)).first() == TriStateOption.ENABLED) {
			return ChapterOpenMode.NORMAL
		}
		val chapters = details.chapters.values.firstOrNull { list -> list.any { it.id == chapterId } }
			?: return ChapterOpenMode.NORMAL
		val currentIndex = chapters.indexOfFirst { it.id == history.chapterId }
		val targetIndex = chapters.indexOfFirst { it.id == chapterId }
		return if (currentIndex >= 0 && targetIndex == currentIndex + 1) {
			ChapterOpenMode.NORMAL
		} else {
			ChapterOpenMode.ASK
		}
	}

	fun disableChapterJumpDialog() {
		settings.isChapterJumpDialogEnabled = false
	}

	fun setChapterReadState(chapterId: Long, isRead: Boolean) {
		setChaptersReadState(setOf(chapterId), isRead)
	}

	/** Apply only effective changes; one preference write covers the entire selection. */
	fun setChaptersReadState(chapterIds: Set<Long>, isRead: Boolean) {
		if (chapterIds.isEmpty()) return
		val mangaId = mangaDetails.value?.id ?: return
		// The current presentation is the authority for which chapters are selectable and
		// whether an operation is a no-op (including the novel's legacy read-order logic).
		val changed = chapters.value.filter { it.chapter.id in chapterIds && it.isUnread == isRead }
		if (changed.isEmpty()) return
		val updates = changed.associate { it.chapter.id to isRead }
		settings.setChapterReadOverrides(mangaId, settings.getChapterReadOverrides(mangaId, favouriteSpace) + updates, favouriteSpace)
		chapterReadOverrides.update { it + updates }
		if (!isRead && getMangaOrNull()?.isNovelContent != true) {
			chapterProgressRepository.requestManualUnreadResets(
				mangaId, favouriteSpace, changed.map { it.chapter.id to it.personalKey },
			)
		}
	}

	fun toggleChapterReadState(chapterId: Long) {
		val item = chapters.value.firstOrNull { it.chapter.id == chapterId } ?: return
		setChapterReadState(chapterId, item.isUnread)
	}

    /**
     * Chapter-level gesture bookmarks point to a real Reader page, never a synthetic chapter flag.
     * Per-chapter in-flight gating stops repeated gestures from racing a slow source fetch.
     */
    fun toggleChapterSwipeBookmark(item: ChapterListItem) {
        val details = mangaDetails.value ?: return
        val manga = details.toManga()
        if (manga.isNovelContent) return
        val scope = manga.id to item.chapter.id
        synchronized(swipeBookmarkRequests) {
            if (!swipeBookmarkRequests.add(scope)) return
        }
        launchJob(Dispatchers.IO) {
            val leaseToken = Any()
            try {
                if (bookmarksRepository.removeSwipeBookmark(manga.id, item.chapter.id, bookmarkAccess)) {
                    onSwipeBookmarkMessage.call(R.string.bookmark_removed)
                    return@launchJob
                }
                val chapter = item.chapter
                // Smart Local may materialize an archive while enumerating pages. The Reader's
                // backing-lease protocol must also cover this Details-only enumeration.
                val pages = withContext(ReaderBackingLeaseContext(leaseToken)) {
                    val primaryPages = runCatchingCancellable {
                        mangaRepositoryFactory.create(chapter.source).getPages(chapter)
                    }.getOrNull()
                    primaryPages?.takeIf { it.isNotEmpty() } ?: run {
                        val sourceChapter = details.sourceManga.chapters.orEmpty()
                            .singleOrNull { it.id == chapter.id && it.source != chapter.source }
                        if (sourceChapter != null) {
                            mangaRepositoryFactory.create(sourceChapter.source).getPages(sourceChapter)
                        } else primaryPages.orEmpty()
                    }
                }
                if (pages.isEmpty()) throw NoDataReceivedException(chapter.url)
                // Read the latest position after metadata loading; a concurrent manual-unread may reset it.
                val state = getChapterResumeState(item)
                val pageIndex = state.page.coerceIn(0, pages.lastIndex)
                val page = pages[pageIndex]
                val chapterList = details.chapters[chapter.branch].orEmpty()
                val chapterIndex = chapterList.indexOfFirst { it.id == chapter.id }
                val percent = ReadingProgress.calculatePercent(
                    chapterIndex, chapterList.size,
                    if (chapterList.size == 1) pageIndex else 0,
                    if (chapterList.size == 1) pages.size else 0,
                )
                val bookmark = Bookmark(
                    access = bookmarkAccess,
                    manga = manga,
                    pageId = details.local?.exhentaiContentVersion?.pageId(chapter.id, page.id) ?: page.id,
                    chapterId = chapter.id,
                    page = pageIndex,
                    scroll = if (pageIndex == state.page) state.scroll else 0,
                    imageUrl = page.preview.ifNullOrEmpty { page.url },
                    createdAt = Instant.now(),
                    percent = percent,
                )
                when (bookmarksRepository.addSwipeBookmark(bookmark)) {
                    SwipeBookmarkWriteResult.ADDED,
                    SwipeBookmarkWriteResult.ALREADY_SWIPED -> onSwipeBookmarkMessage.call(R.string.bookmark_added)
                    SwipeBookmarkWriteResult.PAGE_ALREADY_BOOKMARKED ->
                        onSwipeBookmarkMessage.call(R.string.chapter_swipe_page_already_bookmarked)
                }
            } finally {
                try {
                    withContext(NonCancellable) { localContentReader.releaseReaderLease(leaseToken) }
                } finally {
                    synchronized(swipeBookmarkRequests) { swipeBookmarkRequests.remove(scope) }
                }
            }
        }
    }

	fun markChapterAsCurrent(chapterId: Long) {
		launchJob(Dispatchers.Default) {
			val manga = mangaDetails.requireValue()
			val chapters = checkNotNull(manga.chapters[selectedBranch.value])
			val chapterIndex = chapters.indexOfFirst { it.id == chapterId }
			check(chapterIndex in chapters.indices) { "Chapter not found" }
			val percent = (chapterIndex + 1) / chapters.size.toFloat()
			historyRepository.addOrUpdate(
				manga = manga.toManga(),
				chapterId = chapterId,
				page = 0,
				scroll = 0,
				percent = percent,
				force = true,
				space = favouriteSpace,
				manualMark = true,
			)
		}
	}

	fun openChapterInBrowser(chapterId: Long) {
		if (getMangaOrNull()?.source == LocalMangaSource) return
		val chapter = chapters.value.firstOrNull { it.chapter.id == chapterId }?.chapter ?: return
		launchJob(Dispatchers.Default) {
			val url = mangaRepositoryFactory.create(requireManga().source).getChapterUrl(chapter)
			if (!url.isNullOrEmpty()) {
				onOpenChapterInBrowser.call(url)
			}
		}
	}

	protected open fun allowsDownloadDiagnosticExport(): Boolean = !settings.isIncognitoModeEnabled

	fun download(chaptersIds: Set<Long>?, allowMeteredNetwork: Boolean) {
		if (getMangaOrNull()?.source == LocalMangaSource) return
		val allowDiagnosticExport = allowsDownloadDiagnosticExport()
		launchJob(Dispatchers.Default) {
			// The scheduler persists this chapter list to Room. Never feed Local URLs back as source chapters.
			val manga = mangaDetails.requireValue().screenSnapshot().toManga()
			val active = activeChapterDownloads.value
			val effectiveChapterIds = when {
				chaptersIds == null && active.isAll -> {
					// Everything is already downloading: keep the dedupe guard, but do not let the
					// tap vanish silently.
					onDownloadAlreadyActive.call(Unit)
					return@launchJob
				}
				chaptersIds == null -> null
				else -> chaptersIds.filterNot(active::contains).toSet().takeIf { it.isNotEmpty() }
					?: run {
						onDownloadAlreadyActive.call(Unit)
						return@launchJob
					}
			}
			val task = DownloadTask(
				mangaId = manga.id,
				isPaused = false,
				isSilent = false,
				chaptersIds = effectiveChapterIds?.toLongArray(),
				destination = downloadDestinationStore.effectiveRoot(favouriteSpace),
				format = null,
				allowMeteredNetwork = allowMeteredNetwork,
				favouriteSpace = favouriteSpace,
				allowDiagnosticExport = allowDiagnosticExport,
			)
			downloadScheduler.schedule(setOf(manga to task))
			onDownloadStarted.call(Unit)
		}
	}

	/** Read-only target list; corrupt/manual files do not need a LocalManga mapping. */
	suspend fun listExhentaiPhysicalDeletionTargets(): List<File> {
		val details = mangaDetails.value ?: return emptyList()
		if (this is ReaderViewModel) return listOfNotNull(details.local?.file)
		val files = deleteLocalMangaUseCase.listExhentaiPhysicalDeletionTargets(details.sourceManga, favouriteSpace)
		return (files + listOfNotNull(details.local?.file)).distinct()
	}

	suspend fun previewExhentaiPhysicalDeletion(file: File): ExhentaiDeletionApproval? {
		val details = mangaDetails.value ?: return null
		return deleteLocalMangaUseCase.previewExhentaiPhysicalDeletion(details.sourceManga, favouriteSpace, file)
	}

	fun deleteLocal() = deleteLocal(approvedExhentaiFile = null)

	fun deleteLocal(approvedExhentaiFile: ExhentaiDeletionApproval?) {
		if (isSmartLocal) {
			val manga = requireManga()
			launchLoadingJob(Dispatchers.IO) {
				smartLocalRepository().deleteIndexedBook(manga.id)
				onMangaRemoved.call(manga)
			}
			return
		}
		val details = mangaDetails.value
		val remote = details?.sourceManga
		if (approvedExhentaiFile != null) {
			if (remote == null) {
				errorEvent.call(FileNotFoundException())
				return
			}
			launchLoadingJob(Dispatchers.IO) {
				check(deleteLocalMangaUseCase.deleteConfirmedExhentaiPhysicalFile(
					remote, favouriteSpace, approvedExhentaiFile,
				)) { "Confirmed ExHentai file could not be removed" }
				onMangaRemoved.call(remote)
			}
			return
		}
		// Scoped ExHentai UI deletes must never fall back to a generic unconfirmed removal.
		if (remote != null && (remote.source.name == EhentaiSourceFamily.OFFICIAL_SOURCE_NAME ||
				remote.source.name == "TSUKI:GEKKOUSHI:gekkoushi:EXHENTAI")) {
			errorEvent.call(FileNotFoundException("Explicit CBZ confirmation is required"))
			return
		}
		val local = details?.local
		val m = local?.manga
		if (m == null) {
			errorEvent.call(FileNotFoundException())
			return
		}
		launchLoadingJob(Dispatchers.Default) {
			val remote = details?.sourceManga
			if (remote != null && ExhentaiDownloadedCopy.isOfficial(remote)) {
				check(deleteLocalMangaUseCase.deleteExhentaiCopy(remote, favouriteSpace, local.file)) {
					"Downloaded ExHentai gallery is unavailable"
				}
			} else {
				if (remote != null && EhentaiSourceFamily.supportsTitleMatchedDownloads(remote.source.name)) {
					deleteLocalMangaUseCase.requireSourceOwnedExhentaiDeletion(remote, favouriteSpace, local.file)
				}
				deleteLocalMangaUseCase(m)
			}
			onMangaRemoved.call(m)
		}
	}

	private fun List<ChapterListItem>.applyChapterOptions(options: ChapterListOptions): List<ChapterListItem> {
		if (isEmpty()) return this
		val filtered = if (options.hasStatusFilter) {
			filter { item ->
				(!options.downloadedOnly || item.isDownloaded) &&
					(!options.unreadOnly || item.isUnread) &&
					(!options.bookmarkedOnly || item.isBookmarked) &&
					(!options.newOnly || item.isNew)
			}
		} else {
			this
		}
		if (filtered.size < 2) return filtered
		if (options.sortMode == ChapterSortMode.SOURCE) {
			return if (options.descending) filtered.asReversed() else filtered
		}

		val indexed = filtered.withIndex()
		val sorted = indexed.sortedWith { left, right ->
			val chapterCompare = when (options.sortMode) {
				ChapterSortMode.SOURCE -> 0
				ChapterSortMode.NUMBER -> compareKnown(
					left.value.chapter.number.takeIf { it > 0f },
					right.value.chapter.number.takeIf { it > 0f },
					options.descending,
				)
				ChapterSortMode.UPLOAD_DATE -> compareKnown(
					left.value.chapter.uploadDate.takeIf { it > 0L },
					right.value.chapter.uploadDate.takeIf { it > 0L },
					options.descending,
				)
				ChapterSortMode.ALPHABETICAL -> compareKnownText(
					left.value.chapter.title?.trim()?.takeIf { it.isNotEmpty() },
					right.value.chapter.title?.trim()?.takeIf { it.isNotEmpty() },
					options.descending,
				)
			}
			if (chapterCompare != 0) chapterCompare else left.index.compareTo(right.index)
		}
		return sorted.map { it.value }
	}

	private fun <T : Comparable<T>> compareKnown(left: T?, right: T?, descending: Boolean): Int = when {
		left == null && right == null -> 0
		left == null -> 1
		right == null -> -1
		else -> if (descending) right.compareTo(left) else left.compareTo(right)
	}

	private fun compareKnownText(
		left: String?,
		right: String?,
		descending: Boolean,
	): Int = when {
		left == null && right == null -> 0
		left == null -> 1
		right == null -> -1
		else -> {
			val result = left.compareToWithCollator(right)
			if (descending) -result else result
		}
	}

	private suspend fun onLocalIndexRebuilt() {
		val current = mangaDetails.value ?: return
		if (!current.isLocal) {
			return
		}
		if (this is ReaderViewModel) {
			getCurrentState()?.let(::saveCurrentState)
			readingState.value = null
		}
		reload()
	}

	private suspend fun onDownloadComplete(downloadedManga: LocalManga?) {
		if (isSmartLocal) return
		// A versioned Reader owns its displayed CBZ until an explicit reload or close.
		// Publication/removal signals must not silently replace that projection.
		if (this is ReaderViewModel && hasPinnedExhentaiVersion) return
		if (downloadedManga != null && this is ReaderViewModel && hasExhentaiSessionChoice) return
		val current = mangaDetails.value ?: return
		// Official ExHentai publications carry an explicit space; the generic signal is for Local.
		if (downloadedManga != null && current.isOfficialExhentai) return
		val sourceName = current.sourceManga.source.name
		val activeExhentai = sourceName == EhentaiSourceFamily.OFFICIAL_SOURCE_NAME ||
			sourceName == "TSUKI:GEKKOUSHI:gekkoushi:EXHENTAI"
		val expectedRoots = if (activeExhentai) {
			downloadDestinationStore.activeExhentaiRoots(favouriteSpace)
		} else downloadDestinationStore.readableRoots(favouriteSpace)
		if (downloadedManga != null &&
			activeExhentai &&
			!downloadDestinationStore.isVisibleInActiveExhentaiDestination(favouriteSpace, downloadedManga.file)
		) return
		if (downloadedManga != null) {
			if (!activeExhentai && !current.isLocal &&
				!interactor.acceptsDownload(current.sourceManga, favouriteSpace, downloadedManga.file)
			) return
			val matchingRoot = expectedRoots.filter { downloadedManga.file.isInside(it) }
				.maxByOrNull { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath).length } ?: return
			val otherSpace = if (favouriteSpace == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
			val otherRoot = downloadDestinationStore.effectiveRoot(otherSpace)
			// A dedicated destination nested under this space's root owns its subtree. Equal/shared
			// roots and this space's more specific legacy roots retain their existing semantics.
			if (otherRoot != null && downloadedManga.file.isInside(otherRoot) &&
				otherRoot.isInside(matchingRoot) && !matchingRoot.isInside(otherRoot)
			) return
		}
		if (downloadedManga == null) {
			val local = current.local ?: return
			// Null storage changes are emitted after a whole local container is removed. Partial chapter
			// removals publish the updated LocalManga instead, so scanning every chapter file here adds
			// O(N) filesystem stats without improving correctness. Root existence covers manga folders,
			// single EPUB novels, and multi-EPUB novel directories uniformly.
			if (local.file.exists() && when {
					activeExhentai -> downloadDestinationStore.isVisibleInActiveExhentaiDestination(favouriteSpace, local.file)
					current.isLocal -> true
					else -> interactor.acceptsDownload(current.sourceManga, favouriteSpace, local.file)
				}) {
				return
			}
			// Online chapters survive removal. Versioned galleries may need another physical copy.
			if (!current.isLocal && (this is ReaderViewModel || !activeExhentai)) {
				mangaDetails.update { latest ->
					if (latest?.id == current.id && latest.local === local) latest.copy(localManga = null) else latest
				}
				return
			}
			if (this is ReaderViewModel) {
				getCurrentState()?.let(::saveCurrentState)
				readingState.value = null
			}
			reload()
			return
		}

		// Space/root validation belongs here; direct/indexed manga identity belongs to the interactor.
		// Do not pre-filter by Local id: sidecar-free downloads can have a different physical Local id.
		val updated = interactor.updateLocal(current, downloadedManga) ?: return
		if (updated === current) return
		val resolved = if (isScanlatorsMerged.value) updated.withMergedBranches() else updated
		mangaDetails.update { latest ->
			when {
				latest === current -> resolved
				latest?.id == current.id && !current.isLocal && !latest.isLocal && latest.local === current.local ->
					latest.copy(localManga = resolved.local)
				else -> latest
			}
		}
		// A normal download only enriches a remote title with an on-device copy. Updating Details is
		// enough; reloading Reader would blank the current content and refetch the chapter. Local-source
		// file changes still reload because their chapter/page URLs can genuinely have changed.
		if (this is ReaderViewModel && current.isLocal) {
			getCurrentState()?.let(::saveCurrentState)
			readingState.value = null
			reload()
		}
	}

	private fun File.isInside(root: File): Boolean {
		val normalizedRoot = runCatching { root.canonicalFile }.getOrDefault(root.absoluteFile)
		val normalizedFile = runCatching { canonicalFile }.getOrDefault(absoluteFile)
		return normalizedFile == normalizedRoot ||
			normalizedFile.path.startsWith(normalizedRoot.path + File.separator)
	}

	class ActivityVMLazy(
		private val fragment: Fragment,
	) : Lazy<ChaptersPagesViewModel> {
		private var cached: ChaptersPagesViewModel? = null

		override val value: ChaptersPagesViewModel
		get() {
				val viewModel = cached
				return if (viewModel == null) {
					val activity = fragment.requireActivity()
					val vmClass = getViewModelClass(activity)
					ViewModelProvider.create(
						store = activity.viewModelStore,
						factory = activity.defaultViewModelProviderFactory,
						extras = activity.defaultViewModelCreationExtras,
					)[vmClass].also { cached = it }
				} else {
					viewModel
				}
			}

		override fun isInitialized(): Boolean = cached != null

		private fun getViewModelClass(activity: Activity) = when (activity) {
			is ReaderActivity -> ReaderViewModel::class.java
			is DetailsExpressiveActivity -> DetailsViewModel::class.java
			else -> error("Wrong activity ${activity.javaClass.simpleName} for ${ChaptersPagesViewModel::class.java.simpleName}")
		}
	}

	enum class ChapterOpenMode {
		NORMAL, ASK
	}
}

private data class ActiveChapterDownloads(
	val isAll: Boolean = false,
	val chapterIds: Set<Long> = emptySet(),
) {
	val isEmpty: Boolean
		get() = !isAll && chapterIds.isEmpty()

	fun contains(chapterId: Long): Boolean = isAll || chapterId in chapterIds
}
