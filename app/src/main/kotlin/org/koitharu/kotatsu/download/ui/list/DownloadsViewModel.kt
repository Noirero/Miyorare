package org.koitharu.kotatsu.download.ui.list

import androidx.collection.ArrayMap
import androidx.collection.LongSet
import androidx.collection.LongSparseArray
import androidx.collection.getOrElse
import androidx.collection.set
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.Data
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.util.storage.DiskUtil
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.MangaNovelSection
import org.koitharu.kotatsu.core.model.matchesMangaNovelSection
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.model.DateTimeAgo
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.calculateTimeAgo
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.isEmpty
import org.koitharu.kotatsu.core.util.ext.WorkSpecInput
import org.koitharu.kotatsu.download.domain.DownloadObservation
import org.koitharu.kotatsu.download.domain.DownloadState
import org.koitharu.kotatsu.local.data.ExhentaiDownloadedCopy
import org.koitharu.kotatsu.download.ui.worker.EXHENTAI_COMMITTED_PATH
import java.io.File
import org.koitharu.kotatsu.download.ui.list.chapters.DownloadChapter
import org.koitharu.kotatsu.download.ui.list.chapters.DownloadChaptersState
import org.koitharu.kotatsu.download.ui.worker.DownloadPerformanceSettings
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.findSavedMangaInRoot
import org.koitharu.kotatsu.local.domain.DeleteLocalMangaUseCase
import org.koitharu.kotatsu.local.domain.UnverifiedDownloadRemovalException
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.util.LinkedList
import java.util.UUID
import javax.inject.Inject

private const val EMPTY_STATE_GRACE_MS = 80L
private const val UI_ACTION_TTL_MS = 5000L
private const val ACTIVE_WORK_HYDRATION_RETRIES = 3
private const val ACTIVE_WORK_HYDRATION_RETRY_DELAY_MS = 20L

@HiltViewModel
class DownloadsViewModel @Inject constructor(
	private val savedStateHandle: SavedStateHandle,
	private val workScheduler: DownloadWorker.Scheduler,
	private val mangaDataRepository: MangaDataRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	@LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
	private val localMangaRepository: LocalMangaRepository,
	private val deleteLocalManga: DeleteLocalMangaUseCase,
	private val favouritesRepository: FavouritesRepository,
	private val downloadSizeResolver: DownloadSizeResolver,
	private val performanceSettings: DownloadPerformanceSettings,
) : BaseViewModel() {

	private val favouriteSpace = FavouriteSpace.fromArgument(
		savedStateHandle[EXTRA_FAVOURITE_SPACE] ?: FavouriteSpace.NORMAL.dbValue,
	)
	private val selectedSectionState = MutableStateFlow(
		MangaNovelSection.fromSaved(savedStateHandle[KEY_DOWNLOADS_SECTION]),
	)
	val selectedSection: StateFlow<MangaNovelSection> = selectedSectionState

	fun selectSection(section: MangaNovelSection) {
		if (selectedSectionState.value == section) return
		savedStateHandle[KEY_DOWNLOADS_SECTION] = section.name
		selectedSectionState.value = section
	}
	private fun DownloadItemModel.isInActiveSection(): Boolean =
		manga?.matchesMangaNovelSection(selectedSectionState.value) == true

	private fun currentSectionRows(): List<DownloadItemModel> =
		visibleWorks.value.orEmpty().filter { it.isInActiveSection() }

	private val mangaCache = LongSparseArray<Manga>()
	private val cacheMutex = Mutex()
	private val expanded = MutableStateFlow(emptySet<Long>())
	private val chaptersCache = ArrayMap<Long, ChaptersCacheEntry>()
	private val emptyChapters = MutableStateFlow<DownloadChaptersState>(DownloadChaptersState.Loading)
	private val chaptersRetryNonce = MutableStateFlow(0)
	private val pendingUiActions = MutableStateFlow<Map<UUID, DownloadUiAction>>(emptyMap())
	private val downloadSizes = DownloadSizeHydration<SizeRequest, DownloadSizeResult>(
		viewModelScope + Dispatchers.IO,
	) { workId, request ->
		runCatchingCancellable {
			// Only when the strict resolver cannot identify the size artifact (e.g. the task
			// record is gone) may the size come from the manga's own indexed local copy.
			val artifact = downloadSizeResolver.findSizeArtifact(
				workId, request.manga, request.task, request.committedPath, favouriteSpace,
			) ?: downloadSizeResolver.findFallbackSizeArtifact(request.manga, favouriteSpace)
			DownloadSizeResult(
				sizeBytes = artifact?.let { file -> DiskUtil.getDirectorySize(file) }?.coerceAtLeast(0L) ?: 0L,
				presence = downloadSizeResolver.filePresence(request.manga, request.task, favouriteSpace),
			)
		}.getOrDefault(DownloadSizeResult(0L, DownloadFilePresence.UNKNOWN))
	}

	/**
	 * Downloads can be opened either as the public/Normal queue or as an authenticated Private queue.
	 * Build both membership sets once per invalidation and let the active FavouriteSpace decide which
	 * WorkManager rows may be rendered. Normal keeps non-favourite downloads plus Normal memberships,
	 * while hiding Private-only manga. Private shows only manga that actually belong to the vault.
	 *
	 * New work is additionally scoped by DownloadTask.favouriteSpace, so when the same manga belongs
	 * to both spaces its Normal and Private jobs remain distinct. Retained legacy jobs deserialize as
	 * Normal and therefore keep their historical public-queue behaviour.
	 *
	 * Keep this as a cold Flow instead of giving it an empty initial StateFlow value. `combine` below
	 * then waits for the first real membership snapshot before emitting any WorkManager rows, which
	 * prevents a Private download from flashing on the public queue during cold start.
	 */
	private val membershipVisibility = combine(
		favouritesRepository.observeFavouritesChanges(FavouriteSpace.PRIVATE),
		favouritesRepository.observeFavouritesChanges(FavouriteSpace.NORMAL),
	) { _, _ ->
		coroutineScope {
			val privateDeferred = async {
				favouritesRepository.getMemberships(FavouriteSpace.PRIVATE)
					.mapTo(HashSet()) { it.mangaId }
			}
			val normalDeferred = async {
				favouritesRepository.getMemberships(FavouriteSpace.NORMAL)
					.mapTo(HashSet()) { it.mangaId }
			}
			DownloadMembershipVisibility(
				privateIds = privateDeferred.await(),
				normalIds = normalDeferred.await(),
			)
		}
	}

	private val baseWorks = combine(
		workScheduler.observeWorks(),
		membershipVisibility,
	) { list, visibility ->
		if (DownloadObservation.enabled) {
			for (work in list) {
				if (!DownloadObservation.tracks(work.id)) continue
				val payload = if (work.state.isFinished) work.outputData else work.progress
				DownloadObservation.record(work.id,
					"work_observed state=${work.state} phase=${DownloadState.getPhase(payload)} progress=${DownloadState.getProgress(payload)}/${DownloadState.getMax(payload)}")
			}
		}
		list.toDownloadsList(visibility)
	}.withErrorHandling()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	/**
	 * WorkManager remains the source of truth, but controls should feel immediate. A short-lived UI
	 * action masks the round-trip through BroadcastReceiver/Worker/WorkManager until the worker state
	 * catches up. As soon as the real state reflects the request, the optimistic layer disappears.
	 */
	private val rawWorks = combine(baseWorks, pendingUiActions, downloadSizes.sizes) { list, actions, sizes ->
		list?.map { item ->
			val hydrated = if (
				item.workState == WorkInfo.State.SUCCEEDED ||
				(item.workState == WorkInfo.State.RUNNING && item.isPaused)
			) {
				sizes[item.id]
			} else {
				null
			}
			item.copy(
				downloadSizeBytes = hydrated?.sizeBytes ?: 0L,
				filePresence = if (item.workState == WorkInfo.State.SUCCEEDED) {
					hydrated?.presence ?: DownloadFilePresence.UNKNOWN
				} else {
					DownloadFilePresence.UNKNOWN
				},
			)
				.applyUiAction(actions[item.id])
		}
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	/**
	 * One visible row represents one manga from one source. Chapter-specific jobs stay preserved in
	 * workIds so controls and history remain exact while duplicate cards collapse into one group.
	 */
	private val works = combine(rawWorks, expanded, chaptersRetryNonce) { list, expandedIds, _ ->
		list?.groupForDisplay(expandedIds)
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	private val visibleWorks = combine(works, selectedSectionState) { rows, section ->
		rows?.filter { row -> row.manga?.matchesMangaNovelSection(section) == true }
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	val onActionDone = MutableEventFlow<ReversibleAction>()
	internal val onRemovalDone = MutableEventFlow<DownloadRemovalFeedback>()

	init {
		viewModelScope.launch(Dispatchers.Default) {
			localStorageChanges.collect { downloadSizes.invalidate() }
		}
	}

	/**
	 * Keep only a tiny grace period for the enqueue-to-WorkManager publication race. The old 300 ms
	 * delay made an empty/new queue feel visibly sluggish every time Downloads was opened.
	 */
	val items = visibleWorks.transformLatest { current ->
		when {
			current == null -> emit(listOf(LoadingState))
			current.isEmpty() -> {
				emit(listOf(LoadingState))
				delay(EMPTY_STATE_GRACE_MS)
				emit(emptyStateList())
			}
			else -> {
				traceDownloadRows("model_emit", current)
				emit(current.toUiList())
			}
		}
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState))

	val hasPausedWorks = combine(rawWorks, selectedSectionState) { rows, section ->
		rows?.any { it.manga?.matchesMangaNovelSection(section) == true && it.canResume } == true
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(5000), false)

	val hasActiveWorks = combine(rawWorks, selectedSectionState) { rows, section ->
		rows?.any { it.manga?.matchesMangaNovelSection(section) == true && it.canPause } == true
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(5000), false)

	val hasCancellableWorks = combine(rawWorks, selectedSectionState) { rows, section ->
		rows?.any { it.manga?.matchesMangaNovelSection(section) == true && it.canCancel } == true
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(5000), false)

	fun cancel(id: UUID) {
		markUiAction(listOf(id), DownloadUiAction.CANCELLING)
		workScheduler.pause(id)
		launchJob(Dispatchers.Default) {
			workScheduler.cancel(id)
		}
	}

	fun cancel(item: DownloadItemModel) {
		val targets = rawWorks.value.orEmpty()
			.filter { it.id in item.workIds && it.canCancel }
			.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.CANCELLING)
		targets.forEach(workScheduler::pause)
		launchJob(Dispatchers.Default) {
			for (id in targets) workScheduler.cancel(id)
		}
	}

	fun cancel(ids: Set<Long>) {
		val selected = selectedWorkIds(ids)
		val targets = rawWorks.value.orEmpty()
			.filter { it.id in selected && it.canCancel }
			.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.CANCELLING)
		targets.forEach(workScheduler::pause)
		launchJob(Dispatchers.Default) {
			for (id in targets) workScheduler.cancel(id)
			onActionDone.call(ReversibleAction(R.string.downloads_cancelled, null))
		}
	}

	fun cancelAll() {
		val targets = rawWorks.value.orEmpty()
			.filter { it.isInActiveSection() && it.canCancel }
			.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.CANCELLING)
		targets.forEach(workScheduler::pause)
		launchJob(Dispatchers.Default) {
			for (id in targets) workScheduler.cancel(id)
			onActionDone.call(ReversibleAction(R.string.downloads_cancelled, null))
		}
	}

	fun pause(id: UUID) {
		val target = rawWorks.value.orEmpty().firstOrNull { it.id == id && it.canPause } ?: return
		markUiAction(listOf(target.id), DownloadUiAction.PAUSING)
		workScheduler.pause(target.id)
	}

	fun pause(item: DownloadItemModel) {
		val targets = rawWorks.value.orEmpty()
			.filter { it.id in item.workIds && it.canPause }
			.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.PAUSING)
		targets.forEach(workScheduler::pause)
	}

	fun pause(ids: Set<Long>) {
		val selected = selectedWorkIds(ids)
		val targets = rawWorks.value.orEmpty()
			.filter { it.id in selected && it.canPause }
			.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.PAUSING)
		targets.forEach(workScheduler::pause)
		onActionDone.call(ReversibleAction(R.string.downloads_paused, null))
	}

	fun pauseAll() {
		val targets = rawWorks.value.orEmpty().filter { it.isInActiveSection() && it.canPause }.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.PAUSING)
		targets.forEach(workScheduler::pause)
		onActionDone.call(ReversibleAction(R.string.downloads_paused, null))
	}

	fun resume(id: UUID) {
		val target = rawWorks.value.orEmpty().firstOrNull { it.id == id && it.canResume } ?: return
		markUiAction(listOf(target.id), DownloadUiAction.RESUMING)
		workScheduler.resume(target.id)
	}

	fun resume(item: DownloadItemModel) {
		val targets = rawWorks.value.orEmpty()
			.filter { it.id in item.workIds && it.canResume }
			.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.RESUMING)
		targets.forEach(workScheduler::resume)
	}

	fun retry(item: DownloadItemModel, allowMetered: Boolean) {
		if (item.manga == null) return
		val targets = rawWorks.value.orEmpty()
			.filter {
				it.id in item.workIds &&
					(it.workState == WorkInfo.State.FAILED || it.workState == WorkInfo.State.CANCELLED)
			}
		if (targets.isEmpty()) return
		launchJob(Dispatchers.IO) {
			val tasks = ArrayList<Pair<Manga, DownloadTask>>(targets.size)
			val rescheduledIds = ArrayList<UUID>(targets.size)
			for (target in targets) {
				val manga = target.manga ?: continue
				val task = workScheduler.getTask(target.id) ?: continue
				// Only restart a task that provably belongs to this row's manga and space.
				if (task.mangaId != manga.id || task.favouriteSpace != favouriteSpace) continue
				tasks += manga to task.forRetry(allowMetered)
				rescheduledIds += target.id
			}
			if (tasks.isEmpty()) return@launchJob
			// Schedule first, then remove the finished records: the fresh work reuses the
			// same unique work name, and deleting the old ids afterwards keeps the failed
			// cards from lingering next to the new attempt.
			workScheduler.schedule(tasks)
			workScheduler.delete(rescheduledIds)
		}
	}

	fun resumeAll() {
		val targets = rawWorks.value.orEmpty().filter { it.isInActiveSection() && it.canResume }.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.RESUMING)
		targets.forEach(workScheduler::resume)
		onActionDone.call(ReversibleAction(R.string.downloads_resumed, null))
	}

	fun resume(ids: Set<Long>) {
		val selected = selectedWorkIds(ids)
		val targets = rawWorks.value.orEmpty()
			.filter { it.id in selected && it.canResume }
			.map { it.id }
		if (targets.isEmpty()) return
		markUiAction(targets, DownloadUiAction.RESUMING)
		targets.forEach(workScheduler::resume)
		onActionDone.call(ReversibleAction(R.string.downloads_resumed, null))
	}

	fun remove(ids: Set<Long>, deleteFiles: Boolean = false) {
		// Snapshot finished jobs before the asynchronous confirmation result can race a new job.
		if (ids.isEmpty()) return
		val selection = planDownloadRemoval(ids, currentSectionRows())
		val selected = selection.eligible
		val workIds = selected.flatMapTo(LinkedHashSet()) { it.workIds }
		val feedback = DownloadRemovalFeedback(0, selection.active, selection.unavailable, deleteFiles)
		if (workIds.isEmpty()) {
			onRemovalDone.call(feedback.copy(removed = 0))
			return
		}
		launchJob(Dispatchers.IO) {
			if (!deleteFiles) {
				// List-only removal never touches downloaded physical containers.
				workScheduler.delete(workIds)
				onRemovalDone.call(feedback.copy(removed = selected.size))
				return@launchJob
			}
			// WorkManager also sees active jobs outside the current tab and space.
			val works = workScheduler.observeWorks().first()
			val activeMangaIds = HashSet<Long>()
			for (work in works) {
				if (work.state.isFinished) continue
				val task = workScheduler.getTask(work.id)
				if (task == null) {
					// Unknown active work could belong to any of the selected groups.
					onRemovalDone.call(feedback.copy(ambiguous = selected.size))
					return@launchJob
				}
				activeMangaIds += task.mangaId
			}
			val completed = works.filter { it.state == WorkInfo.State.SUCCEEDED }.associateBy { it.id }
			val result = processDownloadRemoval(selected, feedback) { row ->
				val manga = verifiedRemovalValue(row.manga)
				if (manga.id in activeMangaIds || rawWorks.value.orEmpty().any {
						it.manga?.id == manga.id && !it.workState.isFinished
					}) {
					return@processDownloadRemoval DownloadRemovalOutcome.ACTIVE
				}
				val groupWorkIds = row.workIds
				val tasks = groupWorkIds.map { workId -> verifiedRemovalValue(workScheduler.getTask(workId)) }
				if (!tasks.all { it.mangaId == manga.id && it.favouriteSpace == favouriteSpace }) {
					throw UnverifiedDownloadRemovalException()
				}
				val roots = tasks.map { verifiedRemovalValue(it.destination).canonicalFile }.distinct()
				val root = verifiedRemovalValue(roots.singleOrNull())
				if (ExhentaiDownloadedCopy.isOfficial(manga)) {
					val id = verifiedRemovalValue(groupWorkIds.singleOrNull())
					val path = verifiedRemovalValue(completed[id]?.outputData?.getString(EXHENTAI_COMMITTED_PATH))
					deleteLocalManga.deleteOwnedDownloadAtRoot(manga, root, favouriteSpace, File(path), id)
				} else {
					deleteLocalManga.deleteOwnedDownloadAtRoot(manga, root, favouriteSpace)
				}
				// Prune only this group's history, and only after the file/index operation.
				workScheduler.delete(groupWorkIds)
				DownloadRemovalOutcome.REMOVED
			}
			onRemovalDone.call(result)
		}
	}

	fun removeCompleted() {
		val targets = rawWorks.value.orEmpty()
			.filterTo(LinkedHashSet()) { it.isInActiveSection() && it.workState.isFinished && it.uiAction == null }
			.mapTo(LinkedHashSet()) { it.id }
		if (targets.isEmpty()) return
		launchJob(Dispatchers.Default) {
			workScheduler.delete(targets)
			onActionDone.call(ReversibleAction(R.string.downloads_removed, null))
		}
	}

	fun snapshot(ids: LongSet): Collection<DownloadItemModel> {
		return currentSectionRows().filterTo(ArrayList(ids.size)) { x -> x.selectionId in ids }
	}

	fun allIds(): Set<Long> = currentSectionRows().mapToSet {
		it.selectionId
	}

	/** Drop the cached chapter flow so the expanded area reloads its metadata from scratch. */
	fun retryChapters(item: DownloadItemModel) {
		val mangaId = item.manga?.id ?: return
		synchronized(chaptersCache) { chaptersCache.remove(mangaId) }
		chaptersRetryNonce.update { it + 1 }
	}

	fun expandCollapse(item: DownloadItemModel) {
		expanded.update {
			if (item.selectionId in it) {
				it - item.selectionId
			} else {
				it + item.selectionId
			}
		}
	}

	private fun selectedWorkIds(selectionIds: Set<Long>): Set<UUID> = currentSectionRows()
		.filter { it.selectionId in selectionIds }
		.flatMapTo(LinkedHashSet()) { it.workIds }

	private fun markUiAction(ids: Collection<UUID>, action: DownloadUiAction) {
		if (ids.isEmpty()) return
		val targets = ids.toSet()
		pendingUiActions.update { current -> current + targets.associateWith { action } }
		viewModelScope.launch(Dispatchers.Default) {
			delay(UI_ACTION_TTL_MS)
			pendingUiActions.update { current ->
				current.toMutableMap().apply {
					for (id in targets) {
						if (this[id] == action) remove(id)
					}
				}
		}
		}
	}

	private fun DownloadItemModel.applyUiAction(action: DownloadUiAction?): DownloadItemModel = when (action) {
		DownloadUiAction.PAUSING -> if (isPaused || workState.isFinished) {
			this
		} else {
			copy(isPaused = true, eta = -1L, isStuck = false, uiAction = action)
		}
		DownloadUiAction.RESUMING -> if (!isPaused || workState.isFinished) {
			this
		} else {
			copy(isPaused = false, uiAction = action)
		}
		DownloadUiAction.CANCELLING -> if (workState.isFinished) {
			this
		} else {
			copy(isPaused = true, eta = -1L, isStuck = false, uiAction = action)
		}
		null -> this
	}

	private suspend fun List<WorkInfo>.toDownloadsList(
		visibility: DownloadMembershipVisibility,
	): List<DownloadItemModel> {
		val inputs = workScheduler.readModelInputs(map { it.id })
		val rows = coroutineScope {
			map { work ->
				async { work.toUiModel(visibility, inputs[work.id]) }
			}.awaitAll().filterNotNull()
		}
		downloadSizes.replaceRequests(buildMap {
			for ((row, request) in rows) if (request != null) put(row.id, request)
		})
		val runningCount = rows.count { it.first.workState == WorkInfo.State.RUNNING }
		val slotLimit = performanceSettings.parallelSourceLimit
		return rows.map { it.first.withQueueReason(runningCount, slotLimit) }
			.sortedByDescending { it.timestamp }
	}

	/**
	 * Explain a queued row only as far as its work data proves: a BLOCKED work whose task
	 * forbids metered connections is waiting for an unmetered (Wi-Fi) network, and a queued
	 * row behind a full set of running jobs is waiting for a free parallel slot. Anything
	 * else stays UNKNOWN so the UI never invents a cause.
	 */
	private fun DownloadItemModel.withQueueReason(
		runningCount: Int,
		slotLimit: Int,
	): DownloadItemModel {
		val reason = when {
			workState != WorkInfo.State.ENQUEUED && workState != WorkInfo.State.BLOCKED ->
				DownloadQueueReason.NONE
			workState == WorkInfo.State.BLOCKED && !allowMeteredNetwork ->
				DownloadQueueReason.WAITING_FOR_WIFI
			runningCount >= slotLimit -> DownloadQueueReason.WAITING_FOR_SLOT
			else -> DownloadQueueReason.UNKNOWN
		}
		return if (reason == queueReason) this else copy(queueReason = reason)
	}

	private fun List<DownloadItemModel>.groupForDisplay(
		expandedIds: Set<Long>,
	): List<DownloadItemModel> {
		if (isEmpty()) return emptyList()

		val groups = LinkedHashMap<DownloadGroupKey, MutableList<DownloadItemModel>>()
		for (item in this) {
			val manga = item.manga ?: continue
			val key = DownloadGroupKey(manga.id, manga.source.name)
			groups.getOrPut(key) { ArrayList() }.add(item)
		}

		return groups.values.mapTo(ArrayList(groups.size)) { members ->
			val state = members.aggregateWorkState()
			val stateMembers = members.filter { it.workState == state }.ifEmpty { members }
			val representative = stateMembers.maxBy { it.timestamp }
			val workIds = members.mapTo(LinkedHashSet(members.size)) { it.id }
			val manga = representative.manga!!
			// Group progress represents the whole batch, including members that already finished.
			// Dropping completed members made progress jump backwards while sibling work was still active.
			val progressMembers = members.filter { it.max > 0 }.ifEmpty { stateMembers }
			val aggregateMax = if (progressMembers.size > 1) {
				progressMembers.sumOf { it.max.coerceAtLeast(0) }
			} else {
				representative.max
			}
			val aggregateProgress = if (progressMembers.size > 1) {
				progressMembers.sumOf { it.progress.coerceAtLeast(0) }
					.coerceAtMost(aggregateMax.coerceAtLeast(0))
			} else {
				representative.progress
			}
			val groupedChapterCount = members.sumOf { it.chaptersDownloaded.coerceAtLeast(0) }
			val latestTimestamp = members.maxOf { it.timestamp }

			representative.copy(
				workState = state,
				phase = representative.phase,
				phaseChapter = representative.phaseChapter,
				requestedChapters = representative.requestedChapters,
				isPaused = state == WorkInfo.State.RUNNING &&
					stateMembers.isNotEmpty() &&
					stateMembers.all { it.isPaused },
				error = stateMembers.firstNotNullOfOrNull { it.error },
				max = aggregateMax,
				progress = aggregateProgress,
				timestamp = latestTimestamp,
				chaptersDownloaded = groupedChapterCount,
				// Size must come from the members that own the visible state. In particular, an
				// active row must not borrow the directory size of an older completed sibling.
				downloadSizeBytes = stateMembers.maxOfOrNull { it.downloadSizeBytes } ?: 0L,
				filePresence = when {
					stateMembers.any { it.filePresence == DownloadFilePresence.PRESENT } ->
						DownloadFilePresence.PRESENT
					stateMembers.isNotEmpty() &&
						stateMembers.all { it.filePresence == DownloadFilePresence.MISSING_OR_MOVED } ->
						DownloadFilePresence.MISSING_OR_MOVED
					else -> DownloadFilePresence.UNKNOWN
				},
				queueReason = when {
					stateMembers.any { it.queueReason == DownloadQueueReason.WAITING_FOR_WIFI } ->
						DownloadQueueReason.WAITING_FOR_WIFI
					stateMembers.any { it.queueReason == DownloadQueueReason.WAITING_FOR_SLOT } ->
						DownloadQueueReason.WAITING_FOR_SLOT
					else -> representative.queueReason
				},
				isExpanded = representative.selectionId in expandedIds,
				chapters = groupedChaptersFlow(manga, workIds),
				uiAction = stateMembers.firstNotNullOfOrNull { it.uiAction },
				workIds = workIds,
			).withGroupRuntimeState(stateMembers, members)
		}.sortedByDescending { it.timestamp }
	}

	private fun List<DownloadItemModel>.aggregateWorkState(): WorkInfo.State {
		if (any { it.workState == WorkInfo.State.RUNNING }) return WorkInfo.State.RUNNING
		if (any { it.workState == WorkInfo.State.BLOCKED }) return WorkInfo.State.BLOCKED
		if (any { it.workState == WorkInfo.State.ENQUEUED }) return WorkInfo.State.ENQUEUED
		// Once no work is active, the newest attempt owns the visible status. An old failure must not
		// poison a later successful re-download (and vice versa).
		return maxBy { it.timestamp }.workState
	}

	private fun groupedChaptersFlow(
		manga: Manga,
		workIds: Set<UUID>,
	): StateFlow<DownloadChaptersState> = synchronized(chaptersCache) {
		val cached = chaptersCache[manga.id]
		if (cached != null && cached.workIds == workIds) {
			cached.flow
		} else {
			observeChapters(manga, workIds).also { flow ->
				chaptersCache[manga.id] = ChaptersCacheEntry(workIds, flow)
			}
		}
	}

	private fun List<DownloadItemModel>.toUiList(): List<ListModel> {
		if (isEmpty()) {
			return emptyStateList()
		}
		val inProgress = LinkedList<ListModel>()
		val finishedByDate = LinkedHashMap<DateTimeAgo?, MutableList<DownloadItemModel>>()
		for (item in this) {
			when (item.workState) {
				WorkInfo.State.RUNNING,
				WorkInfo.State.BLOCKED,
				WorkInfo.State.ENQUEUED -> inProgress += item
				else -> {
					val date = calculateTimeAgo(item.timestamp)
					finishedByDate.getOrPut(date) { ArrayList() } += item
				}
			}
		}

		val destination = ArrayDeque<ListModel>((size * 1.5).toInt())
		if (inProgress.isNotEmpty()) {
			destination += ListHeader(R.string.in_progress, payload = inProgress.size)
			destination.addAll(inProgress)
		}
		for ((date, itemsForDate) in finishedByDate) {
			destination += if (date != null) {
				ListHeader(date, payload = itemsForDate.size)
			} else {
				ListHeader(R.string.unknown, payload = itemsForDate.size)
			}
			destination.addAll(itemsForDate)
		}
		return destination
	}

	private suspend fun WorkInfo.toUiModel(
		visibility: DownloadMembershipVisibility,
		input: WorkSpecInput?,
	): Pair<DownloadItemModel, SizeRequest?>? {
		val workData = outputData.takeUnless { it.isEmpty }
			?: progress.takeUnless { it.isEmpty }
			?: input?.let {
				Data.Builder().putAll(it.data)
					.putLong(DownloadState.DATA_TIMESTAMP, it.scheduleRequestedAt).build()
			}
			?: return null
		val task = input?.let { DownloadTask(it.data) }
		if (task != null && task.favouriteSpace != favouriteSpace) return null
		val mangaId = DownloadState.getMangaId(workData)
		if (mangaId == 0L || !visibility.isVisible(mangaId, favouriteSpace)) return null
		val manga = getManga(mangaId) ?: return null
		val paused = DownloadState.isPaused(workData)
		val sizeRequest = if (state == WorkInfo.State.SUCCEEDED || (state == WorkInfo.State.RUNNING && paused)) {
			SizeRequest(manga, task, outputData.getString(EXHENTAI_COMMITTED_PATH))
		} else null
		return DownloadItemModel(
			id = id,
			workState = state,
			manga = manga,
			error = DownloadState.getError(workData),
			isIndeterminate = DownloadState.isIndeterminate(workData),
			isPaused = paused,
			isFinalizing = DownloadState.isFinalizing(workData),
			phase = DownloadState.getPhase(workData),
			phaseChapter = DownloadState.getPhaseChapter(workData),
			requestedChapters = DownloadState.getRequestedChapters(workData),
			retryAttempt = DownloadState.getRetryAttempt(workData),
			max = DownloadState.getMax(workData),
			progress = DownloadState.getProgress(workData),
			eta = DownloadState.getEta(workData),
			isStuck = DownloadState.isStuck(workData),
			timestamp = DownloadState.getTimestamp(workData),
			chaptersDownloaded = DownloadState.getDownloadedChapters(workData),
			allowMeteredNetwork = task?.allowMeteredNetwork ?: true,
			downloadSizeBytes = 0L,
			isExpanded = false,
			chapters = emptyChapters,
			workIds = setOf(id),
		) to sizeRequest
	}

	private data class SizeRequest(val manga: Manga, val task: DownloadTask?, val committedPath: String?)

private data class DownloadSizeResult(val sizeBytes: Long, val presence: DownloadFilePresence)

	private fun emptyStateList() = listOf(
		EmptyState(
			icon = R.drawable.ic_empty_common,
			textPrimary = R.string.text_downloads_list_holder,
			textSecondary = 0,
			actionStringRes = 0,
		),
	)

	private suspend fun getManga(mangaId: Long): Manga? {
		mangaCache[mangaId]?.let { return it }

		var resolved: Manga? = null
		for (attempt in 0 until ACTIVE_WORK_HYDRATION_RETRIES) {
			// The queue row needs only title/cover/source metadata. Chapters are loaded lazily by
			// observeChapters when the row is expanded, avoiding a heavy relation query on screen open.
			resolved = mangaDataRepository.findMangaById(mangaId, withChapters = false)
			if (resolved != null) break
			if (attempt + 1 < ACTIVE_WORK_HYDRATION_RETRIES) {
				delay(ACTIVE_WORK_HYDRATION_RETRY_DELAY_MS)
			}
		}
		val manga = resolved ?: return null
		return cacheMutex.withLock {
			mangaCache[mangaId] ?: manga.also { mangaCache[mangaId] = it }
		}
	}

	private fun observeChapters(
		manga: Manga,
		workIds: Set<UUID>,
	): StateFlow<DownloadChaptersState> = flow {
		val tasks = workIds.mapNotNull { workScheduler.getTask(it) }
		val chapterIds: Set<Long>? = when {
			tasks.isEmpty() || tasks.any { it.chaptersIds == null } -> null
			else -> buildSet {
				for (task in tasks) {
					for (chapterId in task.chaptersIds ?: LongArray(0)) add(chapterId)
				}
			}
		}
		val roots = tasks.mapNotNull { it.destination }.distinctBy { root ->
			runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
		}

		suspend fun loadChapters(): DownloadChaptersState {
			// Resolve chapter metadata for the whole manga/source group. A null result is a
			// real load failure (nothing stored and the remote source unreachable): surface it
			// as an explicit state instead of never emitting and leaving the area blank.
			val chapters = resolveDownloadChapterMetadata(
				manga = manga,
				requestedIds = chapterIds,
				findStored = { mangaDataRepository.findMangaById(it, withChapters = true) },
				loadRemote = ::tryLoad,
			) ?: return DownloadChaptersState.Failed
			// The existing compatibility matcher needs these chapters before comparing remote ids.
			val chapterManga = manga.copy(chapters = chapters)
			val localChapterIds = LinkedHashSet<Long>()
			if (roots.isEmpty()) {
				localMangaRepository.findSavedMangaIndexed(chapterManga, favouriteSpace)?.manga?.chapters
					?.mapTo(localChapterIds) { it.id }
			} else {
				for (root in roots) {
					localMangaRepository.findSavedMangaInRoot(chapterManga, root, space = favouriteSpace)?.manga?.chapters
						?.mapTo(localChapterIds) { it.id }
				}
			}
			val size = chapterIds?.size ?: chapters.size
			val mapped = chapters.mapNotNullTo(ArrayList<DownloadChapter>(size)) {
				if (chapterIds == null || it.id in chapterIds) {
					DownloadChapter(
						number = it.numberString(),
						name = it.title.orEmpty(),
						isDownloaded = it.id in localChapterIds,
					)
				} else {
					null
				}
			}
			return DownloadChaptersState.Loaded(mapped)
		}
		observeDownloadChapterInvalidations(localStorageChanges, manga.id, roots).collect {
			emit(loadChapters())
		}
	}.stateIn(
		viewModelScope + Dispatchers.Default,
		SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000L),
		DownloadChaptersState.Loading,
	)

	private suspend fun tryLoad(manga: Manga) = runCatchingCancellable {
		mangaRepositoryFactory.create(manga.source).getDetails(manga)
	}.getOrNull()

	private data class DownloadGroupKey(
		val mangaId: Long,
		val sourceName: String,
	)

	private data class ChaptersCacheEntry(
		val workIds: Set<UUID>,
		val flow: StateFlow<DownloadChaptersState>,
	)

	private data class DownloadMembershipVisibility(
		val privateIds: Set<Long>,
		val normalIds: Set<Long>,
	) {
		fun isVisible(mangaId: Long, space: FavouriteSpace): Boolean = when (space) {
			FavouriteSpace.PRIVATE -> mangaId in privateIds
			FavouriteSpace.NORMAL -> mangaId !in privateIds || mangaId in normalIds
		}
	}
}

private const val KEY_DOWNLOADS_SECTION = "downloads_manga_novel_section"

/** A grouped row reports both the traced request and the representative WorkSpec. */
internal fun traceDownloadRows(stage: String, rows: List<ListModel>) {
	if (!DownloadObservation.enabled) return
	for (row in rows) {
		if (row !is DownloadItemModel) continue
		for (id in row.workIds) {
			if (DownloadObservation.tracks(id)) {
				DownloadObservation.record(id,
					"$stage representative=${row.id} state=${row.workState} phase=${row.phase} progress=${row.progress}/${row.max}")
			}
		}
	}
}
