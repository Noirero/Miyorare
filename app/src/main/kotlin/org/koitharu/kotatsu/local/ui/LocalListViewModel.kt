package org.koitharu.kotatsu.local.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.filter.ui.FilterCoordinator
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.list.ui.model.MangaDetailedListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.SmartLocalPanelModel
import org.koitharu.kotatsu.list.ui.model.SmartLocalSummaryModel
import org.koitharu.kotatsu.list.ui.model.SmartLocalResumeModel
import org.koitharu.kotatsu.list.ui.model.SmartLocalGroupRowModel
import org.koitharu.kotatsu.list.ui.model.SmartLocalCollectionHeaderModel
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.local.library.*
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject

sealed interface LocalLibraryAction {
	data object ContinueAll : LocalLibraryAction
	data object Restore : LocalLibraryAction
	data class GroupCard(val name: String) : LocalLibraryAction
	data object Groups : LocalLibraryAction
	data object ToggleGroups : LocalLibraryAction
	data class Acknowledge(val ids: Set<Long>) : LocalLibraryAction
	data class Diagnosis(val issue: LocalDiagnosis) : LocalLibraryAction
}

@HiltViewModel
class LocalListViewModel @Inject constructor(
	private val savedStateHandle: SavedStateHandle,
	override val filterCoordinator: FilterCoordinator,
	private val settings: AppSettings,
	mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
	private val mangaListMapper: MangaListMapper,
	val library: SmartLocalLibrary,
	val deviceFiles: org.koitharu.kotatsu.local.files.DeviceFiles,
	private val db: MangaDatabase,
	@ApplicationContext private val context: Context,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges), FilterCoordinator.Owner {
	internal val fileEditor = org.koitharu.kotatsu.local.files.FileEditorState(viewModelScope)
	override val content = MutableStateFlow<List<ListModel>>(listOf(LoadingState))
	private val overviewRows = MutableStateFlow<List<ListModel>>(listOf(LoadingState))
	val overview = overviewRows.asStateFlow()
	val onMangaRemoved = MutableEventFlow<Int>()
	val exportedArchives = MutableEventFlow<List<java.io.File>>()
	val exclusions = MutableEventFlow<Map<String, String>>()
	val scanCompleted = MutableEventFlow<Boolean>()
	val coverCacheReport = MutableEventFlow<SmartLocalCoverCacheReport>()
	val coverCacheCleared = MutableEventFlow<Unit>()
	fun requestCoverCacheReport() { launchJob(Dispatchers.IO) { coverCacheReport.call(library.coverCacheReport()) } }
	fun clearCoverCache() { launchJob(Dispatchers.IO) { library.clearCoverCache(); coverCacheCleared.call(Unit) } }
	fun resetCoverDiagnostics() { library.resetCoverDiagnostics(); requestCoverCacheReport() }
	private val showAllReading = MutableStateFlow(savedStateHandle["all_reading"] ?: false)
	private val showAllGroups = MutableStateFlow(savedStateHandle["all_groups"] ?: false)
	private val revision = MutableStateFlow(0)
	private val activeGroup = MutableStateFlow<String?>(null)
	private val localQuery = MutableStateFlow(savedStateHandle["local_query"] ?: "")
	private val contentType = MutableStateFlow(restoreLocalContentSelection(
		hasSavedValue = savedStateHandle.contains("content_type"),
		savedValue = savedStateHandle["content_type"], persisted = library.selectedContentType,
	))

	private var refreshJob: Job? = null
	private var folderJob: Job? = null

	init {
		launchJob(Dispatchers.IO) {
			contentType.collect { type -> library.setContentType(type) }
		}
		launchLoadingJob(Dispatchers.IO) {
			library.initialize()
			if (library.state.value.roots.isNotEmpty() && library.state.value.books.isEmpty()) library.scan()
		}
		launchJob(Dispatchers.Default) {
			PrivateFavouritesIsolation.searchRevision.collectLatest { generation ->
				overviewRows.value = listOf(LoadingState)
				content.value = listOf(LoadingState)
				if (generation.mutations != 0) return@collectLatest
				try {
					library.initialize()
				} catch (e: IllegalStateException) {
					if (generation != PrivateFavouritesIsolation.searchRevision.value) return@collectLatest
					throw e
				}
				combine(library.state, observeListModeWithTriggers(), localQuery, contentType, revision) { snapshot, mode, query, type, _ ->
					CollectionState(snapshot, mode, query, type)
				}.collect { state ->
					val pages = buildContent(state.snapshot, state.mode, state.query, state.type)
					PrivateFavouritesIsolation.publishIfCurrent(generation) {
						overviewRows.value = pages.overview
						content.value = pages.collection
					}
				}
			}
		}
		launchJob(Dispatchers.Default) {
			db.getHistoryDao().observeAll().collect { revision.value++ }
		}
	}

	override fun onRefresh() {
		if (refreshJob?.isActive == true || folderJob?.isActive == true) return
		refreshJob = launchLoadingJob(Dispatchers.IO) {
			library.scan()
			revision.value++
			scanCompleted.call(library.state.value.diagnoses.isEmpty())
		}
	}

	fun refreshSelected(ids: Set<Long>) {
		if (ids.isEmpty() || refreshJob?.isActive == true || folderJob?.isActive == true) return
		refreshJob = launchLoadingJob(Dispatchers.IO) {
			library.refreshSelected(ids)
			revision.value++
			scanCompleted.call(library.state.value.diagnoses.isEmpty())
		}
	}

	override fun onRetry() = onRefresh()
	fun setLocalQuery(query: String) {
		localQuery.value = query
		savedStateHandle["local_query"] = query
	}
	fun setContentType(type: LocalContentType?) {
		contentType.value = type
		savedStateHandle["content_type"] = type?.name
	}
	fun showAllContinueReading() {
		showAllReading.value = !showAllReading.value
		savedStateHandle["all_reading"] = showAllReading.value
		revision.value++
	}
	fun setLocalListMode(mode: ListMode) { settings.listMode = mode }
	fun resume(manga: Manga) {
		launchJob(Dispatchers.IO) {
			val history = db.getHistoryDao().find(manga.id, FavouriteSpace.NORMAL.dbValue) ?: return@launchJob
			val book = library.book(manga.id) ?: return@launchJob
			// A removed chapter must go through Reader's existing recovery, never a guessed file route.
			val state = history.takeIf { h -> book.chapters.any { it.id == h.chapterId } }
				?.let { ReaderState(it.chapterId, it.page, it.scroll.toInt()) }
			resumeIntent.call(ReaderIntent.Builder(context).manga(manga).state(state).build())
		}
	}
	val resumeIntent = MutableEventFlow<ReaderIntent>()
	fun importPdf(uri: Uri) {
		launchLoadingJob(Dispatchers.IO) { library.importPdf(uri) }
	}

	fun addFolder(uri: Uri) {
		if (folderJob?.isActive == true || refreshJob?.isActive == true) return
		folderJob = launchLoadingJob(Dispatchers.IO) { library.addRoot(uri); scanCompleted.call(library.state.value.diagnoses.isEmpty()) }
	}
	fun removeFolder(uri: String) {
		if (folderJob?.isActive == true || refreshJob?.isActive == true) return
		folderJob = launchLoadingJob(Dispatchers.IO) { library.removeRoot(uri) }
	}
	fun confirmFolder(issue: LocalDiagnosis, node: LocalTreeScanner.Node) {
		launchLoadingJob(Dispatchers.IO) { library.confirmManga(issue.rootUri, node) }
	}
	var pdfOnly = false
        private set

    fun filterPdf(enabled: Boolean) {
        pdfOnly = enabled
        revision.value++
    }

    fun updateOptions(extensions: Boolean, filter: LocalReadingFilter, order: LocalLibrarySort) {
		launchLoadingJob(Dispatchers.IO) { library.setDisplayOptions(extensions, filter, order); revision.value++ }
	}
	fun requestExclusions() { launchJob(Dispatchers.IO) { exclusions.call(library.excluded()) } }
	fun restore(key: String) { launchLoadingJob(Dispatchers.IO) { library.restore(key) } }
	fun acknowledgeDiscoveries(ids: Set<Long>) { launchJob(Dispatchers.IO) { library.acknowledgeDiscoveries(ids) } }

	fun toggleGroups() {
		showAllGroups.value = !showAllGroups.value
		savedStateHandle["all_groups"] = showAllGroups.value
		revision.value++
	}
	fun setGroupFilter(name: String?) { activeGroup.value = name; revision.value++ }
	fun createGroup(name: String, ids: Set<Long>) { launchLoadingJob(Dispatchers.IO) { library.createGroup(name, ids); revision.value++ } }
	fun addToGroup(name: String, ids: Set<Long>) { launchLoadingJob(Dispatchers.IO) { library.addToGroup(name, ids); revision.value++ } }
	fun ungroup(ids: Set<Long>) { launchLoadingJob(Dispatchers.IO) { library.ungroup(ids); revision.value++ } }
	fun renameGroup(oldName: String, newName: String) { launchLoadingJob(Dispatchers.IO) { library.renameGroup(oldName, newName); if (activeGroup.value == oldName) activeGroup.value = newName.trim(); revision.value++ } }
	fun deleteGroup(name: String) { launchLoadingJob(Dispatchers.IO) { library.deleteGroup(name); if (activeGroup.value == name) activeGroup.value = null; revision.value++ } }

	val moveResults = MutableEventFlow<Int>()
	fun moveSelected(ids: Set<Long>, destination: Uri) {
		if (ids.isEmpty()) return
		launchLoadingJob(Dispatchers.IO) {
			val count = library.moveSelectedFiles(ids, destination)
			revision.value++
			moveResults.call(count)
		}
	}

	fun exportSelected(ids: Set<Long>) {
		if (ids.isEmpty()) return
		launchLoadingJob(Dispatchers.IO) { exportedArchives.call(library.exportSelected(ids)) }
	}

	fun resetTextMetadata(ids: Set<Long>) {
		if (ids.isEmpty()) return
		launchLoadingJob(Dispatchers.IO) {
			library.clearTextMetadata(ids)
			revision.value++
		}
	}

	fun updateTextMetadata(ids: Set<Long>, title: String?, description: String?) {
		if (ids.isEmpty() || (title == null && description == null)) return
		launchLoadingJob(Dispatchers.IO) {
			library.setTextMetadata(ids, title, description)
			revision.value++
		}
	}

	fun updateAuthors(ids: Set<Long>, input: String) {
		if (ids.isEmpty()) return
		val authors = input.split(',').map { it.trim() }.filterTo(LinkedHashSet()) { it.isNotEmpty() }
		launchLoadingJob(Dispatchers.IO) {
			library.setAuthors(ids, authors)
			revision.value++
		}
	}

	data class BulkDeleteResult(val requested: Int, val succeeded: Int, val failed: Int)
	val bulkDeleteResults = MutableEventFlow<BulkDeleteResult>()

	fun delete(ids: Set<Long>, fromDevice: Boolean) {
		if (ids.isEmpty()) return
		launchLoadingJob(Dispatchers.IO) {
			val managed = library.state.value.books.filter { it.id in ids }.mapTo(HashSet()) { it.id }
			if (managed.isEmpty()) {
				bulkDeleteResults.call(BulkDeleteResult(ids.size, 0, ids.size))
				return@launchLoadingJob
			}
			var failure: Exception? = null
			try {
				if (fromDevice) library.deleteFromDevice(managed) else library.hide(managed)
			} catch (error: Exception) {
				failure = error
			}
			// Count only entries actually removed from the published index. A failed
			// physical operation must never be reported as a successful whole batch.
			val remaining = library.state.value.books.mapTo(HashSet()) { it.id }
			val succeeded = managed.count { it !in remaining }
			revision.value++
			bulkDeleteResults.call(BulkDeleteResult(ids.size, succeeded, ids.size - succeeded))
			if (failure != null) throw failure
		}
	}

	private suspend fun buildContent(snapshot: LocalLibrarySnapshot, mode: ListMode, query: String?, type: LocalContentType?): LocalPages {
		val ids = snapshot.books.map { it.id }
		val histories = ids.chunked(500).flatMap { db.getHistoryDao().findByIds(it, FavouriteSpace.NORMAL.dbValue) }.associateBy { it.mangaId }
		val summary = ArrayList<ListModel>()
		summary += SmartLocalSummaryModel(
			folderCount = snapshot.roots.size,
			titleCount = snapshot.books.size,
			chapterCount = snapshot.books.sumOf { it.chapters.size },
		)
		if (snapshot.excludedCount > 0) summary += ListHeader(context.resources.getQuantityString(R.plurals.smart_local_hidden_titles, snapshot.excludedCount, snapshot.excludedCount),
			R.string.smart_local_restore, LocalLibraryAction.Restore)
		if (snapshot.diagnoses.isNotEmpty()) summary += ListHeader(context.resources.getQuantityString(R.plurals.smart_local_attention_items, snapshot.diagnoses.size, snapshot.diagnoses.size),
			R.string.smart_local_inspect, snapshot.diagnoses)
		if (query.isNullOrBlank()) {
			val discovered = snapshot.books.filter { (type == null || it.contentType == type) && it.newChapters > 0 }
			val count = discovered.sumOf { it.newChapters }
			if (count > 0) summary += ListHeader(context.resources.getQuantityString(R.plurals.smart_local_discovered_chapters, count, count),
				R.string.smart_local_mark_seen, LocalLibraryAction.Acknowledge(discovered.mapTo(HashSet()) { it.id }), buttonStyle = ListHeader.ButtonStyle.NOTICE)
			val reading = snapshot.books.filter { book ->
				(type == null || book.contentType == type) && histories[book.id]?.let { !book.isCompleted(it) } == true
			}.sortedByDescending { histories[it.id]?.updatedAt }
			if (reading.isNotEmpty()) {
				summary += ListHeader(R.string.smart_local_continue,
					if (reading.size > 3) (if (showAllReading.value) R.string.smart_local_show_less else R.string.smart_local_see_all) else 0,
					LocalLibraryAction.ContinueAll)
				for (book in if (showAllReading.value) reading else reading.take(3)) {
					val history = histories.getValue(book.id)
					val chapter = book.chapters.firstOrNull { it.id == history.chapterId }
					val label = chapter?.metadataTitle ?: chapter?.node?.name?.let {
						LocalTreeScanner.displayName(it, library.showExtensions, chapter.node.directory)
					}.orEmpty()
					val progress = (history.percent.coerceIn(0f, 1f) * 100).toInt()
					val subtitle = if (chapter == null) context.getString(R.string.chapter_is_missing)
						else if (book.isNovel) context.getString(R.string.smart_local_resume_novel, label, progress)
						else context.getString(R.string.smart_local_resume_manga, label, history.page + 1)
					val manga = book.toManga(library.showExtensions)
					summary += SmartLocalResumeModel(manga, subtitle, progress, book.displayBookTitle(manga.title))
				}
			}
		}
		val groups = library.groups()
		if (groups.isNotEmpty()) {
			summary += ListHeader(context.getString(R.string.smart_local_groups_count, groups.size),
				R.string.smart_local_manage_groups, LocalLibraryAction.Groups)
			val available = snapshot.books.mapTo(HashSet()) { it.node.key }
			val cards = groups.keys.sorted().map { name ->
				SmartLocalGroupRowModel.Group(name, LocalGroupVisibility.count(groups, name, available))
			}
			summary += SmartLocalGroupRowModel.rows(cards, showAllGroups.value)
			if (cards.size > SmartLocalGroupRowModel.COLLAPSED_LIMIT) {
				summary += ListHeader(
					if (showAllGroups.value) context.getString(R.string.smart_local_groups_count, cards.size)
					else context.getString(R.string.smart_local_groups_remaining, cards.size - SmartLocalGroupRowModel.COLLAPSED_LIMIT),
					if (showAllGroups.value) R.string.smart_local_show_less else R.string.smart_local_see_all,
					LocalLibraryAction.ToggleGroups,
				)
			}
		}

		val result = ArrayList<ListModel>()
		result += SmartLocalPanelModel(
			query = query.orEmpty(),
			contentType = type,
			sort = library.sort,
			readingFilter = library.readingFilter,
		)
		result += SmartLocalCollectionHeaderModel(mode)
		// A deleted/renamed active group must not silently expose every title.
		val selectedGroup = activeGroup.value
		val booksByKey = snapshot.books.associateBy { it.id }
		val manga = library.list(query, type).filter { item ->
			if (pdfOnly && booksByKey[item.id]?.hasPdf != true) return@filter false
			selectedGroup == null || booksByKey[item.id]?.let { book ->
				LocalGroupVisibility.visible(selectedGroup, groups, book.node.key)
			} == true
		}.skipNsfwIfNeeded()
		val models = mangaListMapper.toListModelList(manga, mode, MangaListMapper.NO_SAVED)
		val booksById = snapshot.books.associateBy { it.id }
		for (model in models) {
			val book = booksById[model.id] ?: continue
			val history = histories[model.id]
			val unread = if (history == null) book.chapters.size else {
				val index = book.chapters.indexOfFirst { it.id == history.chapterId }
				if (index < 0) book.chapters.size else (book.chapters.size - index - 1).coerceAtLeast(0)
			}
			val status = context.getString(R.string.smart_local_book_counts_localized,
				context.resources.getQuantityString(R.plurals.smart_local_chapters, book.chapters.size, book.chapters.size),
				context.resources.getQuantityString(R.plurals.smart_local_unread_chapters, unread, unread),
			)
			val displayTitle = book.displayBookTitle(model.title).takeIf { it != model.title }
			result += when (model) {
				is MangaCompactListModel -> model.copy(localDisplayTitle = displayTitle, subtitle = status, counter = book.chapters.size, isSaved = true)
				is MangaDetailedListModel -> model.copy(localDisplayTitle = displayTitle, subtitle = status, counter = book.chapters.size, isSaved = true)
				is MangaGridModel -> model.copy(localDisplayTitle = displayTitle, counter = book.chapters.size, isSaved = true)
				else -> model
			}
		}
		if (manga.isEmpty() && snapshot.initialized) {
			val reason = localCollectionEmptyReason(snapshot.roots.size,
				snapshot.books.mapTo(HashSet()) { it.contentType }, snapshot.diagnoses, query, type)
			val message = when (reason) {
				LocalCollectionEmptyReason.NO_FOLDERS -> R.string.smart_local_empty
				LocalCollectionEmptyReason.ACCESS -> R.string.smart_local_access_empty
				LocalCollectionEmptyReason.SEARCH -> R.string.smart_local_search_empty
				LocalCollectionEmptyReason.MANGA -> R.string.smart_local_manga_empty
				LocalCollectionEmptyReason.NOVEL -> R.string.smart_local_novel_empty
				LocalCollectionEmptyReason.NO_CONTENT -> R.string.smart_local_content_empty
				LocalCollectionEmptyReason.FILTER -> R.string.smart_local_filter_empty
			}

			result += EmptyState(R.drawable.ic_empty_local, R.string.smart_local_collection, message,
				if (snapshot.roots.isEmpty()) R.string.smart_local_add_folder else 0)
		}
		return LocalPages(summary, result)
	}

	private data class LocalPages(val overview: List<ListModel>, val collection: List<ListModel>)

	private data class CollectionState(
		val snapshot: LocalLibrarySnapshot,
		val mode: ListMode,
		val query: String,
		val type: LocalContentType?,
	)
}

