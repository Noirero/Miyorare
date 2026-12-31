package org.koitharu.kotatsu.tracker.domain

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import javax.inject.Provider
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.model.getPreferredBranch
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.withMergedBranches
import org.koitharu.kotatsu.core.parser.FreshMangaDetailsRepository
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.parser.SourceHealthRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.MultiMutex
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toInstantOrNull
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.findById
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CheckNewChaptersUseCase @Inject constructor(
	private val repository: TrackingRepository,
	private val historyRepository: HistoryRepository,
	private val mangaRepositoryFactory: MangaRepository.Factory,
	private val localMangaRepository: LocalMangaRepository,
	private val settings: AppSettings,
	private val mangaDataRepository: MangaDataRepository,
	private val sourceHealthRepository: SourceHealthRepository,
	private val session: Provider<PrivateFavouritesSession>,
) {

	private val mutex = MultiMutex<Long>()

	internal suspend fun access(space: FavouriteSpace): () -> Boolean {
		if (space == FavouriteSpace.NORMAL) return { true }
		val access = withContext(Dispatchers.Main.immediate) { session.get().Access() }
		return access::isValid
	}

	internal suspend fun detailsRequest(id: Long, space: FavouriteSpace): FeedRequest? {
		if (!settings.isTrackerEnabled) return null
		val valid = access(space)
		return repository.request(id, space, { settings.isTrackerEnabled && valid() }, details = true)
	}

	internal suspend operator fun invoke(manga: Manga, request: FeedRequest): MangaUpdates = mutex.withLock(manga.id) {
		val tracking = repository.interactiveTrack(manga, request) ?: return@withLock MangaUpdates.Failure(
			manga = manga,
			error = null,
		)
		invokeImpl(tracking, request)
	}

	internal suspend operator fun invoke(track: MangaTracking, privateAccess: (() -> Boolean)? = null): MangaUpdates = mutex.withLock(track.manga.id) {
		// A queued worker snapshot may predate a Details or reader update under this same lock.
		val selection = track.selection ?: return@withLock MangaUpdates.Failure(track.manga, null)
		val authorized = { selection.space == FavouriteSpace.NORMAL || privateAccess?.invoke() == true }
		val request = repository.request(track.manga.id, selection.space, authorized, selection)
			?: return@withLock MangaUpdates.Failure(track.manga, null)
		val current = repository.getTrackOrNull(track.manga, selection.space)
			?: return@withLock MangaUpdates.Failure(manga = track.manga, error = null)
		invokeImpl(current, request)
	}

	internal suspend fun reader(manga: Manga, currentChapterId: Long, space: FavouriteSpace, authorized: () -> Boolean) = mutex.withLock(manga.id) {
		runCatchingCancellable {
			val request = repository.request(manga.id, space, authorized, readerChapter = currentChapterId) ?: return@withLock
			var track = repository.interactiveTrack(manga, request) ?: return@withLock
			val details = getFullManga(manga).let {
				if (mangaDataRepository.isScanlatorsMerged(manga.id)) it.withMergedBranches() else it
			}
			if (details.id != manga.id || details.source.name != manga.source.name) return@withLock
			val branch = checkNotNull(details.chapters?.findById(currentChapterId)).branch
			val chapters = details.getChapters(branch)
			if (!track.isEmpty()) {
				// Chapters that appeared since the last background check would otherwise be
				// re-baselined below without ever reaching the updates feed
				val unseen = chapters.takeLastWhile { x -> x.id != track.lastChapterId }
				if (unseen.isNotEmpty() && unseen.size < chapters.size) {
					if (!repository.saveUpdates(MangaUpdates.Success(details, branch, unseen, isValid = true), request, track.lastChapterId)) return@withLock
					track = repository.getTrackOrNull(manga, space) ?: return@withLock
				}
			}
			val chapterIndex = chapters.indexOfFirst { x -> x.id == currentChapterId }
			val lastNewChapterIndex = chapters.size - track.newChapters
			val lastChapter = chapters.lastOrNull()
			val tracking = MangaTracking(
				manga = details,
				lastChapterId = lastChapter?.id ?: 0L,
				lastCheck = Instant.now(),
				lastChapterDate = lastChapter?.uploadDate?.toInstantOrNull() ?: track.lastChapterDate,
				newChapters = when {
					track.newChapters == 0 -> 0
					chapterIndex < 0 -> track.newChapters
					chapterIndex >= lastNewChapterIndex -> chapters.lastIndex - chapterIndex
					else -> track.newChapters
				},
			)
			repository.mergeWith(tracking, request, chapters.take(chapterIndex + 1).mapTo(HashSet()) { it.id }, track.lastChapterId)
		}.onFailure { e ->
			e.printStackTraceDebug()
		}.isSuccess
	}

	private suspend fun invokeImpl(track: MangaTracking, request: FeedRequest): MangaUpdates {
		val space = request.space
		val startedAt = SystemClock.elapsedRealtime()
		return runCatchingCancellable {
			val isMerged = mangaDataRepository.isScanlatorsMerged(track.manga.id)
			val details = getFullManga(track.manga).let { if (isMerged) it.withMergedBranches() else it }
			require(details.id == track.manga.id && details.source.name == track.manga.source.name)
			val branch = if (isMerged) null else getBranch(details, track.lastChapterId, space)
			compare(track, details, branch)
		}.getOrElse { error ->
			MangaUpdates.Failure(
				manga = track.manga,
				error = error,
			)
		}.let { updates ->
			if (!track.manga.isLocal) {
				val latency = SystemClock.elapsedRealtime() - startedAt
				when (updates) {
					is MangaUpdates.Success -> sourceHealthRepository.recordSuccess(track.manga.source, latency)
					is MangaUpdates.Failure -> if (updates.error != null) {
						sourceHealthRepository.recordFailure(track.manga.source, latency)
					}
				}
			}
			val accepted = repository.saveUpdates(updates, request, track.lastChapterId)
			// The worker only publishes successful Normal updates (notification and auto-download).
			when {
				!accepted || (request.selection != null && space == FavouriteSpace.PRIVATE) ->
					MangaUpdates.Success(track.manga, null, emptyList(), isValid = false)
				updates is MangaUpdates.Success -> updates.copy(selection = request.selection)
				updates is MangaUpdates.Failure -> updates.copy(selection = request.selection)
				else -> updates
			}
		}
	}

	private suspend fun getBranch(manga: Manga, trackChapterId: Long, space: FavouriteSpace): String? {
		historyRepository.getOne(manga, space)?.let {
			manga.chapters?.findById(it.chapterId)
		}?.let {
			return it.branch
		}
		manga.chapters?.findById(trackChapterId)?.let {
			return it.branch
		}
		// fallback
		return manga.getPreferredBranch(null)
	}

	private suspend fun getFullManga(manga: Manga): Manga = when {
		manga.isLocal -> fetchDetails(
			requireNotNull(localMangaRepository.getRemoteManga(manga)) {
				"Local manga is not supported"
			},
		)

		manga.chapters.isNullOrEmpty() -> fetchDetails(manga)
		else -> manga
	}

	private suspend fun fetchDetails(manga: Manga): Manga {
		val repo = mangaRepositoryFactory.create(manga.source)
		val details = if (repo is FreshMangaDetailsRepository) {
			repo.getFreshDetails(manga)
		} else {
			repo.getDetails(manga)
		}
		require(details.id == manga.id && details.source.name == manga.source.name)
		// Persist so opening the manga later shows cached details instead of a cold load
		mangaDataRepository.storeManga(details, replaceExisting = true, stripAppliedOverride = false, detailsFetched = true)
		return details
	}

	private fun compare(
		track: MangaTracking,
		manga: Manga,
		branch: String?,
	): MangaUpdates {
		val chapters = requireNotNull(manga.getChapters(branch))
		if (track.isEmpty()) {
			// First check of a newly tracked manga: baseline silently. Flagging pre-existing
			// chapters here spammed notifications/downloads for manga the user just added
			return MangaUpdates.Success(manga, branch, newChapters = emptyList(), isValid = true)
		}
		if (chapters.isEmpty()) {
			// A "successful" but empty response (site glitch, layout change) must not wipe the track
			return MangaUpdates.Failure(manga, IllegalStateException("Source returned an empty chapter list"))
		}
		if (BuildConfig.DEBUG && chapters.findById(track.lastChapterId) == null) {
			Log.e("Tracker", "Chapter ${track.lastChapterId} not found")
		}
		val newChapters = chapters.takeLastWhile { x -> x.id != track.lastChapterId }
		return when {
			newChapters.isEmpty() -> {
				MangaUpdates.Success(manga, branch, newChapters = emptyList(), isValid = true)
			}

			newChapters.size == chapters.size -> {
				// The last known chapter is not in this branch: scanlator switch or the
				// site/extension re-keyed chapter ids. Never flag anything here — upload dates
				// and id diffs are both unreliable (fake dates flagged a whole second scanlator
				// as new). isValid=false re-baselines to the current list, keeping the counter
				MangaUpdates.Success(manga, branch, newChapters = emptyList(), isValid = false)
			}

			else -> {
				MangaUpdates.Success(manga, branch, newChapters, isValid = true)
			}
		}
	}
}
