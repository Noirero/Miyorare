package org.koitharu.kotatsu.tracker.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import androidx.room.withTransaction
import dagger.Reusable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.util.ReversibleHandle
import org.koitharu.kotatsu.core.util.ext.mapItems
import org.koitharu.kotatsu.core.util.ext.toInstantOrNull
import org.koitharu.kotatsu.details.domain.ProgressUpdateUseCase
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSession
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.ifZero
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.CheckCandidate
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.data.toTrackingLogItem
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import org.koitharu.kotatsu.tracker.domain.model.TrackSelection
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import org.koitharu.kotatsu.tracker.domain.model.TrackingLogItem
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

private const val NO_ID = 0L
// Existing global Feed retention limit, shared by tracker writes and maintenance cleanup.
internal const val MAX_LOG_SIZE = 120

/** Captured before confirmation or dispatch. Undo must use the very same grant. */
internal class FeedAction private constructor(
	val space: FavouriteSpace,
	private val authorized: () -> Boolean,
	private val memberships: List<String>,
) {
	suspend fun checkAccess(db: MangaDatabase) {
		currentCoroutineContext().ensureActive()
		if (space == FavouriteSpace.NORMAL) return
		if (!authorized() || memberships != db.getTracksDao().privateFeedMemberships() || !authorized()) {
			throw CancellationException("Feed access expired")
		}
	}

	companion object {
		val Normal = FeedAction(FavouriteSpace.NORMAL, { true }, emptyList())

		suspend fun privateFeed(db: MangaDatabase, authorized: () -> Boolean): FeedAction {
			if (!authorized()) throw CancellationException("Feed access expired")
			val memberships = db.getTracksDao().privateFeedMemberships()
			if (!authorized()) throw CancellationException("Feed access expired")
			return FeedAction(FavouriteSpace.PRIVATE, authorized, memberships)
		}
	}
}

internal class FeedRequest(
	val id: Long,
	val space: FavouriteSpace,
	val memberships: String,
	val authorized: () -> Boolean,
	val selection: TrackSelection?,
	val readerChapter: Long?,
	val details: Boolean,
	val historyOwner: Int?,
)

private fun MangaUpdates.Success.eventId(space: FavouriteSpace): String {
	val key = "${space.dbValue}:${manga.id}:${newChapters.map { it.id }.sorted().joinToString()}"
	return java.util.UUID.nameUUIDFromBytes(key.toByteArray()).toString()
}

@Reusable
class TrackingRepository @Inject constructor(
	private val db: MangaDatabase,
	private val settings: AppSettings,
	private val progressUpdateUseCase: ProgressUpdateUseCase,
) {

	private var isGcCalled = AtomicBoolean(false)

	suspend fun getNewChaptersCount(mangaId: Long, space: FavouriteSpace = FavouriteSpace.NORMAL): Int =
		db.getTracksDao().findNewChapters(mangaId, space.dbValue)

	fun observeNewChaptersCount(mangaId: Long, space: FavouriteSpace = FavouriteSpace.NORMAL): Flow<Int> =
		db.getTracksDao().observeNewChapters(mangaId, space.dbValue)

	internal suspend fun request(
		id: Long, space: FavouriteSpace, authorized: () -> Boolean,
		selection: TrackSelection? = null, readerChapter: Long? = null, details: Boolean = false,
	): FeedRequest? = db.withTransaction {
		val historyOwner = if (details) db.getHistoryDao().find(id, space.dbValue)?.space else null
		if (details && space == FavouriteSpace.PRIVATE && historyOwner != space.dbValue &&
			db.getPrivateFavouritesDao().findCategoriesIds(id).isEmpty()) return@withTransaction null
		val request = FeedRequest(id, space, db.getTracksDao().memberships(id), authorized, selection,
			readerChapter, details, historyOwner)
		request.takeIf { current(it) }
	}

	internal suspend fun current(request: FeedRequest): Boolean = with(request) {
		if (!authorized() || memberships != db.getTracksDao().memberships(id)) return false
		if (details && db.getHistoryDao().find(id, space.dbValue)?.space != historyOwner) return false
		if (space == FavouriteSpace.NORMAL && !db.getTracksDao().canExport(id)) return false
		if (readerChapter != null && db.getHistoryDao().find(id, space.dbValue)?.let {
				it.space == space.dbValue && it.chapterId == readerChapter
			} != true) return false
		selection == null || (selection.space == space && selected(id, selection, beforeWrite = true))
	}

	private suspend fun selected(id: Long, selection: TrackSelection, beforeWrite: Boolean): Boolean {
		if (!settings.isTrackerEnabled) return false
		val candidate = candidates(0, 1, selection.manual, id, beforeWrite).singleOrNull() ?: return false
		return candidate.origin == selection.space.dbValue && candidate.reason == selection.reason &&
			candidate.memberships == selection.memberships
	}

	internal suspend fun canPublish(update: MangaUpdates, download: Boolean = false): Boolean = db.withTransaction {
		val id = update.manga.id
		val selection = update.selection ?: return@withTransaction false
		if (selection.space != FavouriteSpace.NORMAL || !selected(id, selection, beforeWrite = false)) return@withTransaction false
		if (update is MangaUpdates.Failure) {
			val track = db.getTracksDao().find(id)
			return@withTransaction !download && update.error != null && track?.lastResult == TrackEntity.RESULT_FAILED &&
				track.lastCheckTime == update.checkedAt && track.feedSpace == -1
		}
		if (update !is MangaUpdates.Success || !update.isValid || !update.isNotEmpty()) return@withTransaction false
		val event = db.getTrackLogsDao().findEvent(update.eventId(FavouriteSpace.NORMAL)) ?: return@withTransaction false
		event.space == 0 && event.mangaId == id && event.chapterIds == update.newChapters.joinToString("\n") { it.id.toString() } &&
			if (download) db.getFavouritesDao().isNewChaptersDownloadEnabled(id) else event.isUnread
	}

	internal suspend fun <T> publishable(entries: List<Pair<MangaUpdates, T>>): List<T> = db.withTransaction {
		entries.filter { canPublish(it.first) }.map { it.second }
	}

	internal suspend fun manualSelection(id: Long): TrackSelection? =
		candidates(0, 1, manual = true, onlyId = id, beforeWrite = false).singleOrNull()?.let {
			TrackSelection(FavouriteSpace.NORMAL, it.reason, manual = true, memberships = it.memberships)
		}

	fun observeUnreadUpdatesCount(space: FavouriteSpace = FavouriteSpace.NORMAL): Flow<Int> =
		db.getTrackLogsDao().observeUnreadCount(space.dbValue)

	fun observeUpdatedManga(limit: Int, filterOptions: Set<ListFilterOption>): Flow<List<MangaTracking>> {
		return db.getTracksDao().observeUpdatedManga(limit, filterOptions)
			.mapItems {
				MangaTracking(
					manga = it.manga.toManga(it.tags.toMangaTags(), null),
					lastChapterId = it.track.lastChapterId,
					lastCheck = it.track.lastCheckTime.toInstantOrNull(),
					lastChapterDate = it.track.lastChapterDate.toInstantOrNull(),
					newChapters = it.track.newChapters,
				)
			}.distinctUntilChanged()
			.onStart { gcIfNotCalled() }
	}

	private suspend fun candidates(
		offset: Int, limit: Int, manual: Boolean, onlyId: Long?, beforeWrite: Boolean,
	): List<CheckCandidate> {
		val smartUpdateRules = if (beforeWrite) settings.trackerSmartUpdateRules else emptySet()
		return db.getTracksDao().findAllForChecking(
			trackHistory = AppSettings.TRACK_HISTORY in settings.trackSources,
			trackFavourites = AppSettings.TRACK_FAVOURITES in settings.trackSources,
			skipCompleted = AppSettings.SMART_UPDATE_SKIP_COMPLETED in smartUpdateRules,
			skipUnstarted = AppSettings.SMART_UPDATE_SKIP_UNSTARTED in smartUpdateRules,
			skipUnread = AppSettings.SMART_UPDATE_SKIP_UNREAD in smartUpdateRules,
			offset = offset,
			limit = limit,
			manual = manual,
			onlyId = onlyId,
		)
	}

	suspend fun getTracks(offset: Int, limit: Int, manual: Boolean): List<MangaTracking> =
		candidates(offset, limit, manual, null, beforeWrite = true).map { candidate ->
			val it = candidate.row
			MangaTracking(
				manga = it.manga.toManga(emptySet(), null),
				lastChapterId = it.track.lastChapterId,
				lastCheck = it.track.lastCheckTime.toInstantOrNull(),
				lastChapterDate = it.track.lastChapterDate.toInstantOrNull(),
				newChapters = candidate.pending,
				selection = TrackSelection(FavouriteSpace.entries.single { s -> s.dbValue == candidate.origin },
					candidate.reason, manual, candidate.memberships),
			)
		}

	suspend fun getTrackOrNull(manga: Manga, space: FavouriteSpace = FavouriteSpace.NORMAL): MangaTracking? {
		val track = db.getTracksDao().find(manga.id) ?: return null
		return MangaTracking(
			manga = manga,
			lastChapterId = track.lastChapterId,
			lastCheck = track.lastCheckTime.toInstantOrNull(),
			lastChapterDate = track.lastChapterDate.toInstantOrNull(),
			newChapters = getNewChaptersCount(manga.id, space),
		)
	}

	internal suspend fun interactiveTrack(manga: Manga, request: FeedRequest): MangaTracking? = db.withTransaction {
		if (manga.id != request.id || !current(request)) return@withTransaction null
		val sources = settings.trackSources
		val subscribed = db.getTracksDao().subscribed(manga.id, request.space.dbValue,
			AppSettings.TRACK_HISTORY in sources, AppSettings.TRACK_FAVOURITES in sources)
		if (!subscribed && db.getTrackLogsDao().findAllForManga(manga.id).none { it.space == request.space.dbValue }) {
			return@withTransaction null
		}
		if (db.getTracksDao().find(manga.id) == null) db.getTracksDao().initialize(TrackEntity.create(manga.id))
		getTrackOrNull(manga, request.space)
	}

	fun observeTrackingLog(
		limit: Int,
		filterOptions: Set<ListFilterOption>,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
	): Flow<List<TrackingLogItem>> {
		val source = if (space == FavouriteSpace.PRIVATE) {
			db.getTrackLogsDao().observeAllPrivate(limit, filterOptions)
		} else {
			db.getTrackLogsDao().observeAll(limit, filterOptions)
		}
		return source.mapItems { it.toTrackingLogItem() }
			.onStart { if (space == FavouriteSpace.NORMAL) gcIfNotCalled() }
	}

	fun observeAllTracks(limit: Int, filterOptions: Set<ListFilterOption>): Flow<List<MangaTracking>> {
		return db.getTracksDao().observeAllTracks(limit, filterOptions)
			.mapItems {
				MangaTracking(
					manga = it.manga.toManga(it.tags.toMangaTags(), null),
					lastChapterId = it.track.lastChapterId,
					lastCheck = it.track.lastCheckTime.toInstantOrNull(),
					lastChapterDate = it.track.lastChapterDate.toInstantOrNull(),
					newChapters = it.track.newChapters,
				)
			}.distinctUntilChanged()
			.onStart { gcIfNotCalled() }
	}

	suspend fun getNormalLogsCount() = db.getTrackLogsDao().count()

	internal suspend fun privateFeedAction(access: PrivateFavouritesSession.Access) =
		FeedAction.privateFeed(db, access::isValid)

	internal suspend fun clearFeed(action: FeedAction, clearCounters: Boolean) = db.withTransaction {
		action.checkAccess(db)
		db.getTrackLogsDao().clear(action.space.dbValue)
		if (clearCounters) db.getTracksDao().clearCounters(action.space.dbValue)
		action.checkAccess(db)
	}

	internal suspend fun removeLogs(ids: Set<Long>, action: FeedAction): ReversibleHandle? {
		if (ids.isEmpty()) return null
		val dao = db.getTrackLogsDao()
		val tracks = db.getTracksDao()
		val space = action.space.dbValue
		val (removed, capacity) = db.withTransaction {
			action.checkAccess(db)
			// An imported archive may already exceed the tracker limit. Never evict to make room for Undo.
			val capacity = maxOf(MAX_LOG_SIZE, dao.physicalSize())
			val rows = ids.mapNotNull { id ->
				val row = dao.findOwned(id, space) ?: return@mapNotNull null
				if (dao.delete(id, space) != 1) return@mapNotNull null
				row to tracks.memberships(row.mangaId)
			}
			action.checkAccess(db)
			rows to capacity
		}
		if (removed.isEmpty()) return null
		return ReversibleHandle {
			db.withTransaction {
				action.checkAccess(db)
				var remaining = capacity - dao.physicalSize()
				for ((row, membership) in removed) {
					if (remaining <= 0) break
					if (row.space != space || membership != tracks.memberships(row.mangaId)) continue
					if (action.space == FavouriteSpace.PRIVATE) {
						if (!tracks.isPrivateFeedOwner(row.mangaId)) continue
					} else if (!tracks.canExport(row.mangaId) || !dao.wasDeleted(row.eventId)) continue
					// Import can reuse an ID before Undo; never replace a newer notification.
					if (dao.findById(row.id) == null && dao.findEvent(row.eventId) == null && row.mangaId in db.getMangaDao()) {
						dao.insert(row)
						if (action.space == FavouriteSpace.NORMAL) dao.undoDeletion(row.eventId)
						remaining--
					}
				}
				action.checkAccess(db)
			}
		}
	}

	/** Explicit Feed acknowledgement: only selected notification IDs, never reading history. */
	internal suspend fun markLogsRead(ids: Set<Long>, action: FeedAction): ReversibleHandle? =
		db.updateFeedReadState(ids, read = true, action)

	/** Re-open selected Feed notifications without touching reading history or chapter progress. */
	internal suspend fun markLogsUnread(ids: Set<Long>, action: FeedAction): ReversibleHandle? =
		db.updateFeedReadState(ids, read = false, action)

	suspend fun gcNormal() = db.withTransaction {
		db.getTracksDao().gc()
		db.getTrackLogsDao().gc()
	}

	internal suspend fun saveUpdates(updates: MangaUpdates, request: FeedRequest, expectedCursor: Long? = null): Boolean {
		val space = request.space
		val hasNewChapters = updates is MangaUpdates.Success &&
			updates.isValid &&
			updates.newChapters.isNotEmpty()
		val id = updates.manga.id
		if (id != request.id || !request.authorized()) return false
		return db.withTransaction {
			currentCoroutineContext().ensureActive()
			if (!current(request)) return@withTransaction false
			val tracks = db.getTracksDao()
			val before = getOrCreateTrack(id)
			if (expectedCursor != null && before.lastChapterId != expectedCursor) return@withTransaction false
			if (hasNewChapters) {
				val ids = updates.newChapters.map { it.id }
				val eventId = updates.eventId(space)
				val logs = db.getTrackLogsDao()
				if (logs.findEvent(eventId) != null) return@withTransaction false
				// No cursor or counter advance on refusal. The next ordinary check retries the same delta.
				if (!logs.trim(MAX_LOG_SIZE - 1, space.dbValue)) return@withTransaction false
				val logEntity = TrackLogEntity(
					space = space.dbValue,
					eventId = eventId,
					mangaId = updates.manga.id,
					chapters = updates.newChapters.joinToString("\n") { x -> x.title.orEmpty() },
					chapterIds = updates.newChapters.joinToString("\n") { x -> x.id.toString() },
					createdAt = System.currentTimeMillis(),
					isUnread = true,
				)
				logs.insert(logEntity)
			}
			tracks.saveCursor(before.mergeWith(updates, space))
			if (hasNewChapters) {
				tracks.setCounter(id, getNewChaptersCount(id, space) + updates.newChapters.size, space.dbValue)
				if (!updates.manga.isLocal && !updates.manga.chapters.isNullOrEmpty() &&
					db.getHistoryDao().find(id, space.dbValue)?.space == space.dbValue) progressUpdateUseCase(updates.manga, space)
			}
			currentCoroutineContext().ensureActive()
			if (!request.authorized()) throw CancellationException("Feed access expired")
			true
		}
	}

	suspend fun clearUpdates(ids: Collection<Long>, space: FavouriteSpace) {
		require(space == FavouriteSpace.NORMAL) // Updates is a Normal-only destination.
		if (ids.isEmpty()) return
		db.withTransaction {
			for (id in ids) {
				if (!db.getTracksDao().canExport(id) || getNewChaptersCount(id, space) == 0) continue
				db.getTracksDao().clearCounter(id, space.dbValue)
				db.getTrackLogsDao().markAsRead(id, space.dbValue)
			}
		}
	}

	internal suspend fun mergeWith(tracking: MangaTracking, request: FeedRequest, readIds: Set<Long>, expectedCursor: Long) = db.withTransaction {
		val space = request.space
		val tracks = db.getTracksDao()
		val id = tracking.manga.id
		if (id != request.id || request.readerChapter == null || request.readerChapter !in readIds || !current(request) ||
			tracks.find(id)?.lastChapterId != expectedCursor) return@withTransaction
		val acknowledged = db.getTrackLogsDao().acknowledgeThrough(id, space.dbValue, readIds)
		val prior = getNewChaptersCount(id, space)
		val count = if (!acknowledged && tracking.newChapters == 0) prior else minOf(prior, tracking.newChapters)
		val entity = TrackEntity(
			mangaId = tracking.manga.id,
			lastChapterId = tracking.lastChapterId,
			newChapters = if (space == FavouriteSpace.NORMAL) count else getNewChaptersCount(id),
			feedSpace = space.dbValue,
			lastCheckTime = tracking.lastCheck?.toEpochMilli() ?: 0L,
			lastChapterDate = tracking.lastChapterDate?.toEpochMilli() ?: 0L,
			lastResult = TrackEntity.RESULT_EXTERNAL_MODIFICATION,
			lastError = null,
		)
		tracks.saveCursor(entity)
		if (prior != count) tracks.setCounter(id, count, space.dbValue)
		if (!request.authorized()) throw CancellationException("Feed access expired")
	}

	suspend fun getCategoriesCount(): IntArray {
		val normal = db.getFavouriteCategoriesDao().findAll()
		val categories = if (db.getPrivateFavouritesDao().isIsolationDisabled()) {
			normal + db.getFavouriteCategoriesDao().findAllInSpace(FavouriteSpace.PRIVATE.dbValue)
		} else {
			normal
		}
		return intArrayOf(categories.count { it.track }, categories.size)
	}

	suspend fun updateTracks() = db.withTransaction {
		val dao = db.getTracksDao()
		dao.gc()
		val ids = dao.findAllIds().toMutableSet()
		val size = ids.size
		val subscriptions = HashSet<Long>()
		if (AppSettings.TRACK_HISTORY in settings.trackSources) {
			subscriptions.addAll(db.getHistoryDao().findAllIds().asList())
		}
		if (AppSettings.TRACK_FAVOURITES in settings.trackSources) {
			subscriptions.addAll(db.getFavouritesDao().findIdsWithTrackOrNewChaptersDownload().asList())
			subscriptions.addAll(db.getPrivateFavouritesDao().findIdsWithTrackOrNewChaptersDownload().asList())
		}
		// Repeated membership must not recreate the tracker and erase a deferred delta.
		for (mangaId in subscriptions) {
			if (!ids.remove(mangaId)) dao.initialize(TrackEntity.create(mangaId))
		}
		for (mangaId in db.getTrackLogsDao().findMangaIds()) ids.remove(mangaId)
		for (mangaId in ids) dao.delete(mangaId)
		size - ids.size
	}

	private suspend fun getOrCreateTrack(mangaId: Long): TrackEntity =
		db.getTracksDao().find(mangaId) ?: TrackEntity.create(mangaId)

	private fun TrackEntity.mergeWith(updates: MangaUpdates, space: FavouriteSpace): TrackEntity {
		return when (updates) {
			is MangaUpdates.Failure -> TrackEntity(
				feedSpace = -1,
				mangaId = mangaId,
				lastChapterId = lastChapterId,
				newChapters = newChapters,
				lastCheckTime = updates.checkedAt,
				lastChapterDate = lastChapterDate,
				lastResult = TrackEntity.RESULT_FAILED,
				lastError = updates.error?.toString(),
			)

			is MangaUpdates.Success -> TrackEntity(
				feedSpace = space.dbValue,
				mangaId = mangaId,
				lastChapterId = updates.manga.getChapters(updates.branch).lastOrNull()?.id ?: NO_ID,
				newChapters = if (updates.isValid && space == FavouriteSpace.NORMAL) newChapters + updates.newChapters.size else newChapters,
				lastCheckTime = System.currentTimeMillis(),
				lastChapterDate = updates.lastChapterDate().ifZero { lastChapterDate },
				lastResult = if (updates.isNotEmpty()) TrackEntity.RESULT_HAS_UPDATE else TrackEntity.RESULT_NO_UPDATE,
				lastError = null,
			)
		}
	}

	private suspend fun gcIfNotCalled() {
		if (isGcCalled.compareAndSet(false, true)) gcNormal()
	}
}


/** The tracker row has no structural equals; compare all fields except the acknowledged counter. */
private fun TrackEntity.matchesTrackerSnapshot(before: TrackEntity): Boolean =
	mangaId == before.mangaId &&
	lastChapterId == before.lastChapterId &&
	lastCheckTime == before.lastCheckTime &&
	lastChapterDate == before.lastChapterDate &&
	lastResult == before.lastResult &&
	lastError == before.lastError

/** Never restore a replacement log reusing the same primary key. */
private fun TrackLogEntity.matchesFeedLog(before: TrackLogEntity): Boolean =
	id == before.id && eventId == before.eventId && space == before.space && mangaId == before.mangaId &&
	createdAt == before.createdAt && chapters == before.chapters && chapterIds == before.chapterIds

private data class FeedCounterReset(
	val priorTrack: TrackEntity,
	val count: Int,
	val history: HistoryEntity?,
	val allLogIds: Set<Long>,
	val changedLogIds: Set<Long>,
)

private data class FeedStatusChange(
	val originalLogs: List<TrackLogEntity>,
	val historyByManga: Map<Long, HistoryEntity?>,
	val trackerByManga: Map<Long, TrackEntity?>,
	val counterResets: List<FeedCounterReset>,
)

/**
 * Transactional Feed-only status mutation. Manual acknowledgements and reader progress have
 * distinct ownership. Acknowledging the final unread notification preserves the legacy
 * "clear update counter" behavior; Undo restores that counter only if no newer tracking,
 * history or log-set change has occurred.
 */
internal suspend fun MangaDatabase.updateFeedReadState(ids: Set<Long>, read: Boolean, action: FeedAction): ReversibleHandle? {
	if (ids.isEmpty()) return null
	val space = action.space.dbValue
	val logsDao = getTrackLogsDao()
	val tracksDao = getTracksDao()
	val historyDao = getHistoryDao()
	val change = withTransaction {
		action.checkAccess(this)
		val originalLogs = ids.mapNotNull { id ->
			logsDao.findOwned(id, space)?.takeIf { it.isUnread == read }
		}
		if (originalLogs.isEmpty()) return@withTransaction null

		val historyByManga = HashMap<Long, HistoryEntity?>()
		val trackerByManga = HashMap<Long, TrackEntity?>()
		val touchedIds = HashMap<Long, MutableSet<Long>>()
		for (log in originalLogs) {
			if (!historyByManga.containsKey(log.mangaId)) {
				historyByManga[log.mangaId] = historyDao.findIncludingDeleted(log.mangaId, space)
				trackerByManga[log.mangaId] = tracksDao.find(log.mangaId)
			}
			touchedIds.getOrPut(log.mangaId) { LinkedHashSet() }.add(log.id)
		}
		if (read) {
			for (log in originalLogs) logsDao.markLogAsRead(log.id, space)
		} else {
			logsDao.markUnread(originalLogs.map { it.id }, space)
		}

		val counterResets = ArrayList<FeedCounterReset>()
		if (read) {
			for ((mangaId, changedIds) in touchedIds) {
				if (logsDao.findUnreadIds(mangaId, space).isNotEmpty()) continue
				val track = tracksDao.find(mangaId) ?: continue
				val count = tracksDao.findNewChapters(mangaId, space)
				if (count == 0) continue
				val logIds = logsDao.findAllForManga(mangaId).mapTo(LinkedHashSet()) { it.id }
				tracksDao.clearCounter(mangaId, space)
				counterResets += FeedCounterReset(track, count, historyByManga[mangaId], logIds, changedIds)
			}
		}
		action.checkAccess(this)
		FeedStatusChange(originalLogs, historyByManga, trackerByManga, counterResets)
	} ?: return null

	return ReversibleHandle {
		withTransaction {
			action.checkAccess(this)
			// A real Reader write after the Feed action takes precedence over a stale Undo.
			val historyUnchanged = change.historyByManga.mapValues { (mangaId, snapshot) ->
				historyDao.findIncludingDeleted(mangaId, space) == snapshot
			}
			val counterResetMangaIds = change.counterResets.mapTo(HashSet()) { it.priorTrack.mangaId }
			val trackerUnchanged = change.trackerByManga.mapValues { (mangaId, snapshot) ->
				val current = tracksDao.find(mangaId)
				if (snapshot == null) current == null
				else current != null && current.matchesTrackerSnapshot(snapshot) &&
					current.newChapters == (if (space == 0 && mangaId in counterResetMangaIds) 0 else snapshot.newChapters)
			}
			val restoring = change.originalLogs.filter { original ->
				if (historyUnchanged[original.mangaId] != true ||
					trackerUnchanged[original.mangaId] != true
				) return@filter false
				val current = logsDao.findOwned(original.id, space)
				current != null && current.isUnread != read && current.matchesFeedLog(original)
			}
			if (restoring.isNotEmpty()) {
				if (read) logsDao.markUnread(restoring.map { it.id }, space)
				else for (log in restoring) logsDao.markLogAsRead(log.id, space)
			}
			if (read) {
				val restoredIds = restoring.mapTo(HashSet()) { it.id }
				for (counter in change.counterResets) {
					val previous = counter.priorTrack
					if (!counter.changedLogIds.all { it in restoredIds }) continue
					if (historyUnchanged[previous.mangaId] != true || trackerUnchanged[previous.mangaId] != true) continue
					val current = tracksDao.find(previous.mangaId) ?: continue
					if (tracksDao.findNewChapters(previous.mangaId, space) != 0 || !current.matchesTrackerSnapshot(previous)) continue
					val currentLogIds = logsDao.findAllForManga(previous.mangaId).mapTo(HashSet()) { it.id }
					if (currentLogIds != counter.allLogIds) continue
					tracksDao.setCounter(previous.mangaId, counter.count, space)
				}
			}
			action.checkAccess(this)
		}
	}
}
