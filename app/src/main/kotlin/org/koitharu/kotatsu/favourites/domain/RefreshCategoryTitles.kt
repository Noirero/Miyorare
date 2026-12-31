package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koitharu.kotatsu.core.model.isLocal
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
import org.koitharu.kotatsu.tracker.domain.CheckNewChaptersUseCase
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
	private val checkChapters: CheckNewChaptersUseCase,
	private val autoDownload: NewChapterDownload,
	private val settings: AppSettings,
	private val network: NetworkState,
	private val downloads: LegacyFavouriteDownloadReconciler,
	private val destinations: DownloadDestinationStore,
	private val mangaLock: MangaLock,
) {
	private fun offline() = network.isOfflineOrRestricted() || (settings.isTrackerWifiOnly && network.isMetered())

	suspend fun run(ids: Set<Long>, space: FavouriteSpace, category: Long, mode: RefreshMode, progress: (RefreshCounts) -> Unit) {
		val root = if (mode.downloads) destinations.effectiveRoot(space) else null
		val index = MaintenanceDirectoryIndex(root?.let { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) })
		val unavailable = mutableSetOf<String>()
		suspend fun eligible(id: Long) = when {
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
					checkTitle(manga, space) { eligible(id) }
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

	private suspend fun checkTitle(manga: Manga, space: FavouriteSpace, eligible: suspend () -> Boolean): RefreshResult {
		val id = manga.id
		// The tracker in this base has a single shared counter per title. Never submit a
		// Private check to that writer, even when this title also belongs to Normal.
		val track = if (space == FavouriteSpace.NORMAL && settings.isTrackerEnabled) tracking.getTrackOrNull(manga) else null
		if (track != null) {
			return when (val update = checkChapters(track)) {
				is MangaUpdates.Failure -> update.error?.let { throw it } ?: RefreshResult.SKIPPED
				is MangaUpdates.Success -> {
					if (eligible() && favourites.isFavorite(id, FavouriteSpace.NORMAL)) autoDownload(update)
					if (update.isValid && update.isNotEmpty()) RefreshResult.UPDATED else RefreshResult.CHECKED
				}
			}
		}
		// Refresh the shared chapter snapshot without enabling tracking or creating a public event.
		val source = sources.create(manga.source)
		val fresh = if (source is FreshMangaDetailsRepository) source.getFreshDetails(manga) else source.getDetails(manga)
		if (fresh.id != id || fresh.chapters.isNullOrEmpty()) return RefreshResult.FAILED
		currentCoroutineContext().ensureActive()
		if (!eligible()) return RefreshResult.SKIPPED
		val previous = data.findMangaById(id, withChapters = true)?.chapters.orEmpty().mapTo(HashSet()) { it.id }
		data.storeManga(fresh, replaceExisting = true, stripAppliedOverride = false, detailsFetched = true)
		return if (fresh.chapters.orEmpty().any { it.id !in previous }) RefreshResult.UPDATED else RefreshResult.CHECKED
	}
}
