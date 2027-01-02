package org.koitharu.kotatsu.scrobbling.common.ui.selector

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.RecyclerView.NO_ID
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.require
import org.koitharu.kotatsu.core.util.ext.requireValue
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingFooter
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.parsers.util.ifZero
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerManga
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerMangaType
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblingStatus
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.common.ui.selector.model.ScrobblerHint
import org.koitharu.kotatsu.scrobbling.mangaupdates.domain.MangaUpdatesScrobbler
import javax.inject.Inject

@HiltViewModel
class ScrobblingSelectorViewModel internal constructor(
	savedStateHandle: SavedStateHandle,
	scrobblers: Set<@JvmSuppressWildcards Scrobbler>,
	private val readHistory: suspend (Manga) -> MangaHistory?,
	private val database: MangaDatabase,
) : BaseViewModel() {
	@Inject constructor(savedStateHandle: SavedStateHandle, scrobblers: Set<@JvmSuppressWildcards Scrobbler>, historyRepository: HistoryRepository, database: MangaDatabase) :
		this(savedStateHandle, scrobblers, { historyRepository.getOne(it, FavouriteSpace.NORMAL) }, database)

	val manga = savedStateHandle.require<ParcelableManga>(AppRouter.KEY_MANGA).manga
	private val ratingSpace = org.koitharu.kotatsu.core.nav.RatingRoute.read(savedStateHandle)

	val availableScrobblers = scrobblers.filter { it.isEnabled }

	// null means the Room observation is not ready; Snapshot(null) means no association.
	internal data class AssociationSnapshot(val targetId: Long?)
	internal val mangaUpdatesAssociation: StateFlow<AssociationSnapshot?> = (if (availableScrobblers.any { it.scrobblerService == ScrobblerService.MANGAUPDATES }) {
		database.getScrobblingDao().observe(ScrobblerService.MANGAUPDATES.id, manga.id)
			.map { AssociationSnapshot(it?.targetId) }
	} else flowOf(null)).stateIn(viewModelScope, SharingStarted.Eagerly, null)

	private val serviceIndex = MutableStateFlow(0)
	val selectedScrobblerIndex = serviceIndex.asStateFlow()

	/** Linking a novel should not open on a page of comics, including Local EPUB books. */
	val selectedTypeIndex = MutableStateFlow(
		if (manga.isNovelContent) ScrobblerMangaType.NOVEL.ordinal else ScrobblerMangaType.MANGA.ordinal,
	)

	private data class Page(
		val items: List<ScrobblerManga> = emptyList(),
		val hasNext: Boolean = true,
		val error: Throwable? = null,
	)

	private val page = MutableStateFlow(Page())
	private var loadingJob: Job? = null
	private var doneJob: Job? = null

	private val currentScrobbler: Scrobbler
		get() = availableScrobblers[selectedScrobblerIndex.requireValue()]

	private val currentType: ScrobblerMangaType
		get() = ScrobblerMangaType.entries[selectedTypeIndex.requireValue()]

	val content: StateFlow<List<ListModel>> = page.map { (items, hasNext, error) ->
		when {
			error != null -> items + errorHint(error)
			hasNext -> items + LoadingFooter()
			items.isEmpty() -> listOf(emptyResultsHint())
			else -> items
		}
	}.stateIn(viewModelScope, SharingStarted.Eagerly, listOf(LoadingState))

	private val selection = MutableStateFlow(NO_ID)
	val selectedItemId = selection.asStateFlow()
	val onClose = MutableEventFlow<Unit>()
	private var searchQuery = manga.title

	val isEmpty: Boolean
		get() = page.value.items.isEmpty()

	init {
		initialize()
	}

	fun search(query: String) {
		if (doneJob?.isActive == true) return
		searchQuery = query
		initialize(restoreLink = false)
	}

	fun selectItem(item: ScrobblerManga) {
		if (doneJob?.isActive == true || item !in page.value.items) return
		selection.value = item.id
	}

	fun loadNextPage() {
		if (!isEmpty && page.value.hasNext) loadList()
	}

	fun retry(error: Throwable) {
		if (page.value.error === error) loadList()
	}

	private fun initialize(restoreLink: Boolean = true) {
		loadingJob?.cancel()
		selection.value = NO_ID
		page.value = Page()
		loadList(restoreLink)
	}

	private fun loadList(restoreLink: Boolean = false) {
		if (loadingJob?.isActive == true || availableScrobblers.isEmpty()) return
		val service = currentScrobbler
		val type = currentType
		val query = searchQuery
		val items = page.value.items
		page.value = Page(items)
		// Publish on Main. Cancelling this one job also cancels any pending association lookup.
		loadingJob = launchJob {
			if (isPrivateOnly()) {
				if (restoreLink) selection.value = service.getLocalScrobblingInfoOrNull(manga.id)?.targetId ?: NO_ID
				page.value = Page(hasNext = false)
				return@launchJob
			}
			if (restoreLink) {
				selection.value = runCatchingCancellable {
					withContext(Dispatchers.Default) { service.getScrobblingInfoOrNull(manga.id)?.targetId }
				}.onFailure { it.printStackTraceDebug() }.getOrNull() ?: NO_ID
			}
			val result = runCatchingCancellable {
				withContext(Dispatchers.Default) {
					if (isPrivateOnly()) null else service.findManga(query, items.size, type)
				}
			}
			if (isPrivateOnly()) {
				page.value = Page(hasNext = false)
				return@launchJob
			}
			page.value = result.fold({ list ->
				if (list == null) return@fold Page(hasNext = false)
				val merged = (items + list).distinctBy { it.id }
				Page(merged, hasNext = merged.size > items.size)
			}, { error ->
				error.printStackTraceDebug()
				Page(items, hasNext = false, error = error)
			})
		}
	}

	fun onDoneClick() {
		if (doneJob?.isActive == true) {
			return
		}
		val targetId = selectedItemId.value
		if (targetId == NO_ID) {
			onClose.call(Unit)
			return
		}
		val service = currentScrobbler
		val mangaUpdates = service as? MangaUpdatesScrobbler
		val association = if (mangaUpdates != null) mangaUpdatesAssociation.value ?: return else null
		val edit = mangaUpdates?.captureEdit(manga.id, targetId)
		if (mangaUpdates != null && edit == null) return
		doneJob = launchLoadingJob(Dispatchers.Default) {
			if (ratingSpace != FavouriteSpace.NORMAL || isPrivateOnly()) {
				onClose.call(Unit)
				return@launchLoadingJob
			}
			val dao = database.getMangaDao()
			val history = if (dao.blocksPersonalData(manga.id)) null else {
				readHistory(manga)?.takeUnless { dao.blocksPersonalData(manga.id) }
			}
			if (isPrivateOnly()) {
				onClose.call(Unit)
				return@launchLoadingJob
			}
			val fallbackStatus = when {
				history == null -> ScrobblingStatus.PLANNED
				ReadingProgress.isCompleted(history.percent) -> ScrobblingStatus.COMPLETED
				else -> ScrobblingStatus.READING
			}
			val canPushProgress = if (mangaUpdates != null && edit != null) {
				mangaUpdates.linkManga(edit, fallbackStatus, checkNotNull(association).targetId)
			} else {
				service.linkManga(manga.id, targetId, fallbackStatus)
			}
			// A tracker that is already ahead of local history keeps its count; progress sync pulls it
			// back into the app instead of the app pushing it backwards.
			if (history != null && canPushProgress && !dao.blocksPersonalData(manga.id)) {
				if (mangaUpdates != null && edit != null) {
					mangaUpdates.scrobble(edit, manga, history.chapterId)
				} else service.scrobble(
					manga = manga,
					chapterId = history.chapterId,
				)
			}
			onClose.call(Unit)
		}
	}

	fun setScrobblerIndex(index: Int) {
		if (index == selectedScrobblerIndex.value || index !in availableScrobblers.indices) return
		if (doneJob?.isActive == true) return
		serviceIndex.value = index
		initialize()
	}

	fun setTypeIndex(index: Int) {
		if (index == selectedTypeIndex.value || index !in ScrobblerMangaType.entries.indices) return
		if (doneJob?.isActive == true) return
		selectedTypeIndex.value = index
		initialize()
	}

	private suspend fun isPrivateOnly(): Boolean {
		return database.getPrivateFavouritesDao().isPrivateOnly(manga.id)
	}

	private fun emptyResultsHint() = ScrobblerHint(
		icon = R.drawable.ic_empty_history,
		textPrimary = R.string.nothing_found,
		textSecondary = R.string.text_search_holder_secondary,
		error = null,
		actionStringRes = R.string.search,
	)

	private fun errorHint(e: Throwable): ScrobblerHint {
		val resolveAction = ExceptionResolver.getResolveStringId(e)
		return ScrobblerHint(
			icon = R.drawable.ic_error_large,
			textPrimary = R.string.error_occurred,
			error = e,
			textSecondary = if (resolveAction == 0) 0 else R.string.try_again,
			actionStringRes = resolveAction.ifZero { R.string.try_again },
		)
	}
}
