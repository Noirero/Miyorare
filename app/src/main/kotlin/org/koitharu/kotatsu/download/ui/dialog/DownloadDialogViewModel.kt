package org.koitharu.kotatsu.download.ui.dialog

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.parcelable.ParcelableManga
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.DownloadFormat
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.isWriteable
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.require
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.favourites.data.EXTRA_FAVOURITE_SPACE
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.parsers.util.suspendlazy.suspendLazy
import org.koitharu.kotatsu.settings.storage.DirectoryModel
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import java.io.File
import javax.inject.Inject

@HiltViewModel
class DownloadDialogViewModel @Inject constructor(
	private val savedStateHandle: SavedStateHandle,
	private val scheduler: DownloadWorker.Scheduler,
	private val localStorageManager: LocalStorageManager,
	private val localMangaRepository: LocalMangaRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val historyRepository: HistoryRepository,
	private val settings: AppSettings,
	private val destinationStore: DownloadDestinationStore,
	private val favouritesRepository: FavouritesRepository,
) : BaseViewModel() {

	val manga = savedStateHandle.require<Array<ParcelableManga>>(AppRouter.KEY_MANGA).map {
		it.manga
	}
	private val officialGallery = manga.singleOrNull()?.takeIf {
		EhentaiSourceFamily.isOfficialSource(it.source.name)
	}
	val supportsSeparateExhentaiCopy = officialGallery != null
	val supportsExhentaiFilenameId = officialGallery?.let {
		(EhentaiSourceFamily.galleryId(it.publicUrl, it.url) ?: 0L) > 0L
	} == true

	private val explicitSpace = savedStateHandle.get<Int>(EXTRA_FAVOURITE_SPACE)?.let {
		FavouriteSpace.fromArgument(it)
	}
	private val dialogSpace = suspendLazy { resolveFavouriteSpace() }
	private val mangaDetails = suspendLazy {
		coroutineScope {
			manga.map { m ->
				async { m.getDetails() }
			}.awaitAll()
		}
	}
	val onScheduled = MutableEventFlow<Boolean>()
	val onNoMatchingChapters = MutableEventFlow<Unit>()
	val defaultFormat = MutableStateFlow<DownloadFormat?>(null)
	val availableDestinations = MutableStateFlow(listOf(defaultDestination()))
	val chaptersSelectOptions = MutableStateFlow(
		ChapterSelectOptions(
			wholeManga = ChaptersSelectMacro.WholeManga(0),
			wholeBranch = null,
			firstChapters = null,
			unreadChapters = null,
		),
	)
	val isOptionsLoading = MutableStateFlow(true)

	init {
		launchJob(Dispatchers.Default) {
			defaultFormat.value = settings.preferredDownloadFormat
		}
		launchJob(Dispatchers.Default) {
			try {
				chaptersSelectOptions.value = historyRepository.downloadOptions(mangaDetails.get(), dialogSpace.get())
			} finally {
				isOptionsLoading.value = false
			}
		}
		loadAvailableDestinations()
	}

	fun confirm(
		startNow: Boolean,
		chaptersMacro: ChaptersSelectMacro,
		format: DownloadFormat?,
		destination: DirectoryModel?,
		allowMetered: Boolean,
		appendGalleryId: Boolean = false,
		separateCopy: Boolean = false,
	) {
		val allowDiagnosticExport = !settings.isIncognitoModeEnabled
		launchLoadingJob(Dispatchers.Default) {
			val selection = if (officialGallery != null && separateCopy) {
				chaptersSelectOptions.value.wholeManga
			} else {
				chaptersMacro
			}
			val selected = selection.selectForDownload(mangaDetails.get())
			if (selected.isEmpty()) {
				onNoMatchingChapters.call(Unit)
				return@launchLoadingJob
			}
			val space = dialogSpace.get()
			if (space != resolveFavouriteSpace()) {
				onNoMatchingChapters.call(Unit)
				return@launchLoadingJob
			}
			val configuredRoot = destinationStore.effectiveRoot(space)
			val selectedRoot = destination?.file ?: configuredRoot
			if (selectedRoot != null && !selectedRoot.isWriteable()) {
				throw kotlin.io.AccessDeniedException(selectedRoot)
			}
			val tasks = selected.map { (m, chapterIds) ->
				val isOfficialExhentai = officialGallery != null && EhentaiSourceFamily.isOfficialSource(m.source.name)
				val selectedFormat = if (isOfficialExhentai) format ?: settings.preferredDownloadFormat else format
				val separate = isOfficialExhentai && separateCopy
				m to DownloadTask(
					mangaId = m.id,
					isPaused = !startNow,
					isSilent = false,
					chaptersIds = chapterIds?.toLongArray(),
					destination = selectedRoot,
					format = if (m.isNovelContent) null else selectedFormat,
					allowMeteredNetwork = allowMetered,
					favouriteSpace = space,
					appendGalleryIdToChapterFile = isOfficialExhentai && appendGalleryId &&
						supportsExhentaiFilenameId && selectedFormat != DownloadFormat.SINGLE_CBZ,
					downloadSeparateCopy = separate,
					allowDiagnosticExport = allowDiagnosticExport,
				)
			}
			scheduler.schedule(tasks)
			onScheduled.call(startNow)
		}
	}

	fun setSelectedBranch(branch: String?) {
		val snapshot = chaptersSelectOptions.value
		chaptersSelectOptions.value = snapshot.copy(
			wholeBranch = snapshot.wholeBranch?.copy(branch),
		)
	}

	fun setFirstChaptersCount(count: Int) {
		val snapshot = chaptersSelectOptions.value
		chaptersSelectOptions.value = snapshot.copy(
			firstChapters = snapshot.firstChapters?.copy(count),
		)
	}

	fun setUnreadChaptersCount(count: Int) {
		val snapshot = chaptersSelectOptions.value
		chaptersSelectOptions.value = snapshot.copy(
			unreadChapters = snapshot.unreadChapters?.copy(count),
		)
	}

	private fun defaultDestination() = DirectoryModel(
		title = null,
		titleRes = R.string.system_default,
		file = null,
		isRemovable = false,
		isChecked = true,
		isAvailable = true,
	)

	private fun loadAvailableDestinations() = launchJob(Dispatchers.Default) {
		val space = dialogSpace.get()
		val configuredRoot = destinationStore.effectiveRoot(space)
		val defaultDir = if (space == FavouriteSpace.PRIVATE && destinationStore.privateUsesOwnRoot()) {
			configuredRoot
		} else {
			manga.mapToSet {
				localMangaRepository.getOutputDir(it, configuredRoot)
			}.singleOrNull() ?: configuredRoot
		}
		val dirs = localStorageManager.getWriteableDirs()
		availableDestinations.value = buildList(dirs.size + 1) {
			if (defaultDir == null) {
				add(defaultDestination())
			} else if (defaultDir !in dirs) {
				add(
					DirectoryModel(
						title = localStorageManager.getDirectoryDisplayName(defaultDir, isFullPath = false),
						titleRes = 0,
						file = defaultDir,
						isChecked = true,
						isAvailable = runCatching { defaultDir.isWriteable() }.getOrDefault(false),
						isRemovable = false,
					),
				)
			}
			dirs.mapTo(this) { dir ->
				DirectoryModel(
					title = localStorageManager.getDirectoryDisplayName(dir, isFullPath = false),
					titleRes = 0,
					file = dir,
					isChecked = dir == defaultDir,
					isAvailable = true,
					isRemovable = false,
				)
			}
		}
	}

	private suspend fun resolveFavouriteSpace(): FavouriteSpace {
		explicitSpace?.let { return it }
		if (manga.isEmpty()) return FavouriteSpace.NORMAL
		val allPrivateOnly = manga.all { item ->
			val privateMember = favouritesRepository.isFavorite(item.id, FavouriteSpace.PRIVATE)
			val normalMember = favouritesRepository.isFavorite(item.id, FavouriteSpace.NORMAL)
			privateMember && !normalMember
		}
		return if (allPrivateOnly) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
	}

	private suspend fun Manga.getDetails(): Manga = runCatchingCancellable {
		mangaRepositoryFactory.create(source).getDetails(this)
	}.onFailure { e ->
		e.printStackTraceDebug()
	}.getOrDefault(this)

}
