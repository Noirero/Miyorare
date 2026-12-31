package org.koitharu.kotatsu.favourites.domain

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.getPreferredBranch
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.withMergedBranches
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.parser.FreshMangaDetailsRepository
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.categoryPresence
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.data.output.MaintenanceDirectoryIndex
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.tracker.domain.TrackingRepository
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import org.koitharu.kotatsu.tracker.work.NewChapterDownload
import org.koitharu.kotatsu.tracker.work.ChapterCheckLimits
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class RefreshCategoryTitles @Inject constructor(
	@ApplicationContext private val context: Context,
	private val favourites: FavouritesRepository,
	private val data: MangaDataRepository,
	private val sources: MangaRepository.Factory,
	private val tracking: TrackingRepository,
	private val database: MangaDatabase,
	private val autoDownload: NewChapterDownload,
	private val settings: AppSettings,
	private val network: NetworkState,
	private val downloads: LegacyFavouriteDownloadReconciler,
	private val destinations: DownloadDestinationStore,
	private val mangaLock: MangaLock,
) {
	private fun offline() = network.isOfflineOrRestricted() || (settings.isTrackerWifiOnly && network.isMetered())

	suspend fun normalLibraryIds() = database.getFavouritesDao().findMemberships().mapTo(linkedSetOf()) { it.mangaId }

	private suspend fun eligible(id: Long, space: FavouriteSpace, category: Long?, setId: Long?) = when {
		category == null -> space == FavouriteSpace.NORMAL && favourites.isFavorite(id, space)
		category == LOCAL_FAVOURITES_CATEGORY_ID -> false // Imports have no remote source or download owner.
		category == DOWNLOADED_FAVOURITES_CATEGORY_ID -> favourites.getDownloadedEntries(
			space, setOf(ListFilterOption.SqlCondition("manga.manga_id = $id", ListFilterOption.Downloaded)),
		).any { it.mangaId == id }
		category > 0 -> category in favourites.getCategoriesIds(id, space)
		// All belongs to the set that was visible when the user confirmed the refresh.
		category == 0L -> setId != null && favourites.getCategoriesIds(id, space).any {
			database.getFavouriteCategorySetsDao().getAssignment(it)?.setId == setId
		}
		else -> favourites.isFavorite(id, space)
	}

	suspend fun run(
		ids: Set<Long>,
		space: FavouriteSpace,
		category: Long?,
		mode: RefreshMode,
		authorized: () -> Boolean,
		setId: Long? = null,
		scanMode: DownloadScanMode = DownloadScanMode.BALANCED,
		fetch: suspend (Manga) -> Manga = ::fetchDetails,
		progress: (RefreshCounts) -> Unit,
	) {
		require(category != null || (space == FavouriteSpace.NORMAL && mode == RefreshMode.DOWNLOADS && scanMode == DownloadScanMode.FAST))
		val root = if (mode.downloads) destinations.effectiveRoot(space) else null
		val index = MaintenanceDirectoryIndex(root?.let { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) })
		val presence = if (root != null && scanMode != DownloadScanMode.THOROUGH && authorized()) {
			CategoryDownloadScan(database, destinations, space, root, context.noBackupFilesDir, scanMode)
		} else null
		// Both uses the metadata already loaded by the preceding chapter step.
		var currentTitle: Manga? = null
		val batches = if (presence != null && !mode.chapters) ids.chunked(500).iterator() else null
		var batch = emptyMap<Long, Manga>()
		var position = 0
		val priorHints = if (root != null && scanMode == DownloadScanMode.THOROUGH && authorized()) {
			database.getExhentaiPresenceDao().findForSpace(space.categoryPresence).mapTo(hashSetOf()) { it.mangaId }
		} else emptySet()
		val unavailable = mutableSetOf<String>()
		runCategoryRefresh(ids, mode, chapters = check@{ id ->
			currentTitle = null
			val manga = data.findMangaById(id, withChapters = false)?.takeUnless { it.isLocal }
				?: return@check RefreshResult.SKIPPED
			currentTitle = manga
			val source = manga.source.name
			if (source in unavailable) return@check RefreshResult.SKIPPED
			ChapterCheckLimits.withSource(source) {
				if (offline()) throw RefreshOffline()
				try {
					var fetched: Manga? = null
					val result = checkTitle(manga, space, checkNotNull(category), authorized, {
						fetch(it).also { details -> fetched = details }
					}, setId = setId)
					if (result == RefreshResult.UPDATED || result == RefreshResult.CHECKED) currentTitle = fetched
					result
				} catch (_: java.net.UnknownHostException) {
					unavailable.add(source)
					RefreshResult.FAILED
				}
			}
		}, downloads = { id ->
			if (batches != null && position++ % 500 == 0 && authorized()) {
				batch = data.findMangaByIds(batches.next()).associateBy { it.id }
			}
			mangaLock.withLock(id) {
				when {
					!authorized() || !eligible(id, space, category, setId) -> RefreshResult.SKIPPED
					root == null || root != destinations.effectiveRoot(space) -> RefreshResult.FAILED
					presence != null -> {
						val title = if (mode.chapters) currentTitle?.takeIf { it.id == id } else batch[id]
						if (title == null) RefreshResult.SKIPPED
						else presence.scan(title, authorized) { eligible(id, space, category, setId) }
					}
					scanMode == DownloadScanMode.THOROUGH -> {
						val result = downloads.scanTitle(id, space, index) { eligible(id, space, category, setId) && authorized() }
						if (id in priorHints && (result == RefreshResult.CHECKED || result == RefreshResult.UPDATED) &&
							authorized() && destinations.effectiveRoot(space) == root) {
							database.getExhentaiPresenceDao().clearTitle(space.categoryPresence, id)
						}
						result
					}
					else -> RefreshResult.SKIPPED
				}
			}
		}) { counts -> progress(counts.copy(unverifiedFiles = presence?.unverifiedFiles ?: 0)) }
		if (authorized()) presence?.finish()
	}

	private suspend fun fetchDetails(manga: Manga): Manga {
		val source = sources.create(manga.source)
		return if (source is FreshMangaDetailsRepository) source.getFreshDetails(manga) else source.getDetails(manga)
	}

	// A manually selected category establishes the origin even for a dual subscription.
	internal suspend fun checkTitle(
		manga: Manga,
		space: FavouriteSpace,
		category: Long,
		authorized: () -> Boolean,
		fetch: suspend (Manga) -> Manga = ::fetchDetails,
		enqueue: (suspend (Manga, DownloadTask) -> Unit)? = null,
		setId: Long? = null,
	): RefreshResult {
		val id = manga.id
		if (!authorized() || !eligible(id, space, category, setId)) return RefreshResult.SKIPPED
		val request = tracking.request(id, space, authorized) ?: return RefreshResult.SKIPPED
		val fresh = fetch(manga)
		currentCoroutineContext().ensureActive()
		if (fresh.id != id || fresh.source.name != manga.source.name || fresh.isLocal || fresh.chapters.isNullOrEmpty()) {
			return RefreshResult.FAILED
		}
		var download: MangaUpdates.Success? = null
		val result = database.withTransaction {
			if (!eligible(id, space, category, setId) || !tracking.current(request)) return@withTransaction RefreshResult.SKIPPED
			val merged = data.isScanlatorsMerged(id)
			val details = if (merged) fresh.withMergedBranches() else fresh
			val track = database.getTracksDao().find(id)
			val cursor = track?.takeIf { it.feedSpace == space.dbValue }
				?.lastChapterId?.takeUnless { it == 0L }
			val history = database.getHistoryDao().find(id)?.takeIf { it.space == space.dbValue }
			val chapters = details.chapters.orEmpty()
			val anchor = chapters.find { it.id == history?.chapterId } ?: chapters.find { it.id == cursor }
			val branch = if (anchor != null) anchor.branch else details.getPreferredBranch(null)
			val current = details.getChapters(branch).orEmpty()
			if (current.isEmpty()) return@withTransaction RefreshResult.FAILED
			val last = cursor ?: data.findMangaById(id, withChapters = true)?.let {
				(if (merged) it.withMergedBranches() else it).getChapters(branch).orEmpty().lastOrNull()?.id
			}
			// First load or a re-keyed branch is a baseline, never a backlog of new chapters.
			val offset = current.indexOfLast { it.id == last }
			val added = if (offset < 0) emptyList() else current.drop(offset + 1)
			val update = MangaUpdates.Success(details, branch, added, isValid = offset >= 0)
			if (added.isNotEmpty() || cursor != null && offset < 0) {
				if (!tracking.saveUpdates(update, request)) return@withTransaction RefreshResult.SKIPPED
			}
			data.storeManga(fresh, replaceExisting = true, stripAppliedOverride = false, detailsFetched = true)
			if (space == FavouriteSpace.PRIVATE) database.getChaptersDao().markPrivateCache(id)
			// Revocation during a suspending write must roll back the entire publication.
			currentCoroutineContext().ensureActive()
			if (!authorized()) throw CancellationException()
			if (added.isEmpty()) return@withTransaction RefreshResult.CHECKED
			if (space == FavouriteSpace.NORMAL && settings.isTrackerEnabled) {
				download = tracking.manualSelection(id)?.let { update.copy(selection = it) }
			}
			RefreshResult.UPDATED
		}
		download?.let { update ->
			autoDownload(update, enqueue) {
				eligible(id, space, category, setId) && tracking.current(request)
			}
		}
		return result
	}
}
