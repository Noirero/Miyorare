package org.koitharu.kotatsu.favourites.domain

import androidx.room.withTransaction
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
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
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

	suspend fun run(
		ids: Set<Long>,
		space: FavouriteSpace,
		category: Long,
		mode: RefreshMode,
		authorized: () -> Boolean,
		progress: (RefreshCounts) -> Unit,
	) {
		val root = if (mode.downloads) destinations.effectiveRoot(space) else null
		val index = MaintenanceDirectoryIndex(root?.let { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) })
		val unavailable = mutableSetOf<String>()
		suspend fun eligible(id: Long) = authorized() && when {
			category == LOCAL_FAVOURITES_CATEGORY_ID -> false // Imports have no remote source or download owner.
			category == DOWNLOADED_FAVOURITES_CATEGORY_ID -> favourites.getDownloadedEntries(
				space, setOf(ListFilterOption.SqlCondition("manga.manga_id = $id", ListFilterOption.Downloaded)),
			).any { it.mangaId == id }
			category > 0 -> category in favourites.getCategoriesIds(id, space)
			else -> favourites.isFavorite(id, space)
		}
		runCategoryRefresh(ids, mode, chapters = check@{ id ->
			val manga = data.findMangaById(id, withChapters = false)?.takeUnless { it.isLocal }
				?: return@check RefreshResult.SKIPPED
			val source = manga.source.name
			if (source in unavailable) return@check RefreshResult.SKIPPED
			ChapterCheckLimits.withSource(source) {
				if (offline()) throw RefreshOffline()
				if (!eligible(id)) return@withSource RefreshResult.SKIPPED
				try {
					val sourceRepo = sources.create(manga.source)
					val fresh = if (sourceRepo is FreshMangaDetailsRepository) sourceRepo.getFreshDetails(manga)
					else sourceRepo.getDetails(manga)
					if (fresh.id != id || fresh.source.name != source) return@withSource RefreshResult.FAILED
					applyChapterDetails(fresh, space) { eligible(id) }
				} catch (_: java.net.UnknownHostException) {
					unavailable.add(source)
					RefreshResult.FAILED
				}
			}
		}, downloads = { id ->
			mangaLock.withLock(id) {
				when {
					!eligible(id) -> RefreshResult.SKIPPED
					root == null || root != destinations.effectiveRoot(space) -> RefreshResult.FAILED
					downloads.scanTitle(id, space, index) -> RefreshResult.UPDATED
					else -> RefreshResult.CHECKED
				}
			}
		}, progress)
	}

	// Use the space-aware writer directly: worker checks select an automatic subscription,
	// while the interactive tracker entry point rebuilds subscriptions across the library.
	internal suspend fun applyChapterDetails(fresh: Manga, space: FavouriteSpace, eligible: suspend () -> Boolean): RefreshResult {
		if (fresh.isLocal || fresh.chapters.isNullOrEmpty()) return RefreshResult.FAILED
		val id = fresh.id
		var download: MangaUpdates.Success? = null
		val result = database.withTransaction {
			if (!eligible()) return@withTransaction RefreshResult.SKIPPED
			val merged = data.isScanlatorsMerged(id)
			val details = if (merged) fresh.withMergedBranches() else fresh
			val track = database.getTracksDao().find(id)
			val cursor = track?.takeIf { it.feedSpace == space.dbValue || it.feedSpace == -1 }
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
			if (added.isNotEmpty() || cursor != null) {
				if (!tracking.saveUpdates(update, space)) return@withTransaction RefreshResult.SKIPPED
			}
			data.storeManga(fresh, replaceExisting = true, stripAppliedOverride = false, detailsFetched = true)
			if (space == FavouriteSpace.PRIVATE) database.getChaptersDao().markPrivateCache(id)
			if (added.isEmpty()) return@withTransaction RefreshResult.CHECKED
			if (space == FavouriteSpace.NORMAL && settings.isTrackerEnabled) download = update
			RefreshResult.UPDATED
		}
		download?.let { if (eligible() && tracking.automaticSpace(id) == FavouriteSpace.NORMAL) autoDownload(it) }
		return result
	}
}
