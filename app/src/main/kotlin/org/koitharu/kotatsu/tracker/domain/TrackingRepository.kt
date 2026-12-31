package org.koitharu.kotatsu.tracker.domain

import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import dagger.Reusable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.util.ReversibleHandle
import org.koitharu.kotatsu.core.util.ext.mapItems
import org.koitharu.kotatsu.core.util.ext.toInstantOrNull
import org.koitharu.kotatsu.details.domain.ProgressUpdateUseCase
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.ifZero
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import org.koitharu.kotatsu.tracker.data.toTrackingLogItem
import org.koitharu.kotatsu.tracker.domain.model.MangaTracking
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates
import org.koitharu.kotatsu.tracker.domain.model.TrackingLogItem
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

private const val NO_ID = 0L
// Existing global Feed retention limit, shared by tracker writes and maintenance cleanup.
private const val MAX_LOG_SIZE = 120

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

	/** One proven subscription per worker check. Never infer an old event from today's membership. */
	internal suspend fun automaticSpace(id: Long): FavouriteSpace? {
		val sources = settings.trackSources
		val dao = db.getTracksDao()
		suspend fun subscribed(space: FavouriteSpace) = dao.subscribed(id, space.dbValue,
			AppSettings.TRACK_HISTORY in sources, AppSettings.TRACK_FAVOURITES in sources)
		return when {
			subscribed(FavouriteSpace.NORMAL) && dao.canExport(id) -> FavouriteSpace.NORMAL
			subscribed(FavouriteSpace.PRIVATE) -> FavouriteSpace.PRIVATE
			else -> null
		}
	}

	fun observeUnreadUpdatesCount(): Flow<Int> = db.getTrackLogsDao().observeUnreadCount()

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

	suspend fun getTracks(offset: Int, limit: Int): List<MangaTracking> {
		val smartUpdateRules = settings.trackerSmartUpdateRules
		return db.getTracksDao().findAllForChecking(
			trackHistory = AppSettings.TRACK_HISTORY in settings.trackSources,
			trackFavourites = AppSettings.TRACK_FAVOURITES in settings.trackSources,
			skipCompleted = AppSettings.SMART_UPDATE_SKIP_COMPLETED in smartUpdateRules,
			skipUnstarted = AppSettings.SMART_UPDATE_SKIP_UNSTARTED in smartUpdateRules,
			skipUnread = AppSettings.SMART_UPDATE_SKIP_UNREAD in smartUpdateRules,
			offset = offset,
			limit = limit,
		).map {
			MangaTracking(
				manga = it.manga.toManga(emptySet(), null),
				lastChapterId = it.track.lastChapterId,
				lastCheck = it.track.lastCheckTime.toInstantOrNull(),
				lastChapterDate = it.track.lastChapterDate.toInstantOrNull(),
				newChapters = it.track.newChapters,
			)
		}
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

	suspend fun getLogsCount() = db.getTrackLogsDao().count()
	suspend fun clearLogs() = db.getTrackLogsDao().clear()

	suspend fun removeLog(id: Long): ReversibleHandle? = removeLogs(setOf(id))

	suspend fun removeLogs(ids: Set<Long>, space: FavouriteSpace = FavouriteSpace.NORMAL): ReversibleHandle? {
		if (ids.isEmpty()) return null
		val dao = db.getTrackLogsDao()
		val removed = db.withTransaction {
			ids.mapNotNull { id ->
				val row = dao.findById(id) ?: return@mapNotNull null
				row.takeIf { dao.delete(id, space.dbValue) == 1 }
			}
		}
		if (removed.isEmpty()) return null
		return ReversibleHandle {
			db.withTransaction {
				for (row in removed) {
					// Import can reuse an ID before Undo; never replace a newer notification.
					if (dao.findById(row.id) == null && dao.findEvent(row.eventId) == null && row.mangaId in db.getMangaDao()) {
						dao.insert(row)
						dao.undoDeletion(row.eventId)
					}
				}
			}
		}
	}

	/** Explicit Feed acknowledgement: only selected notification IDs, never reading history. */
	suspend fun markLogsRead(ids: Set<Long>, space: FavouriteSpace = FavouriteSpace.NORMAL): ReversibleHandle? =
		db.updateFeedReadState(ids, read = true, space = space.dbValue)

	/** Re-open selected Feed notifications without touching reading history or chapter progress. */
	suspend fun markLogsUnread(ids: Set<Long>, space: FavouriteSpace = FavouriteSpace.NORMAL): ReversibleHandle? =
		db.updateFeedReadState(ids, read = false, space = space.dbValue)

	suspend fun clearCounters() = db.getTracksDao().clearCounters()

	suspend fun gc() = db.withTransaction {
		db.getTracksDao().gc()
		db.getTrackLogsDao().gc()
	}

	suspend fun saveUpdates(updates: MangaUpdates, space: FavouriteSpace, automatic: Boolean = false): Boolean {
		val hasNewChapters = updates is MangaUpdates.Success &&
			updates.isValid &&
			updates.newChapters.isNotEmpty()
		// Progress refresh may fetch source details. Complete it before opening the short write
		// transaction so a slow network response cannot block unrelated database readers/writers.
		val id = updates.manga.id
		if (hasNewChapters && db.getHistoryDao().find(id)?.space == space.dbValue) progressUpdateUseCase(updates.manga)
		return db.withTransaction {
			if (automatic && automaticSpace(id) != space) return@withTransaction false
			val tracks = db.getTracksDao()
			if (space == FavouriteSpace.NORMAL && !tracks.canExport(id)) return@withTransaction false
			val before = getOrCreateTrack(id)
			if (hasNewChapters) {
				val ids = updates.newChapters.map { it.id }
				val key = "${space.dbValue}:$id:${ids.sorted().joinToString()}"
				val eventId = java.util.UUID.nameUUIDFromBytes(key.toByteArray()).toString()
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
				if (space == FavouriteSpace.PRIVATE) {
					tracks.setCounter(id, getNewChaptersCount(id, space) + ids.size, space.dbValue)
				}
			}
			tracks.upsert(before.mergeWith(updates, space))
			true
		}
	}

	suspend fun clearUpdates(ids: Collection<Long>) {
		if (ids.isEmpty()) return
		db.withTransaction {
			for (id in ids) {
				db.getTracksDao().clearCounter(id)
				db.getTrackLogsDao().markAsRead(id)
			}
		}
	}

	suspend fun mergeWith(tracking: MangaTracking, space: FavouriteSpace) = db.withTransaction {
		val tracks = db.getTracksDao()
		if (db.getHistoryDao().find(tracking.manga.id)?.space != space.dbValue) return@withTransaction
		val entity = TrackEntity(
			mangaId = tracking.manga.id,
			lastChapterId = tracking.lastChapterId,
			newChapters = if (space == FavouriteSpace.NORMAL) tracking.newChapters else getNewChaptersCount(tracking.manga.id),
			feedSpace = space.dbValue,
			lastCheckTime = tracking.lastCheck?.toEpochMilli() ?: 0L,
			lastChapterDate = tracking.lastChapterDate?.toEpochMilli() ?: 0L,
			lastResult = TrackEntity.RESULT_EXTERNAL_MODIFICATION,
			lastError = null,
		)
		tracks.upsert(entity)
		if (space == FavouriteSpace.PRIVATE) tracks.setCounter(tracking.manga.id, tracking.newChapters, space.dbValue)
		if (tracking.newChapters == 0) db.getTrackLogsDao().markAsRead(tracking.manga.id, space.dbValue)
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
		if (AppSettings.TRACK_HISTORY in settings.trackSources) {
			val historyIds = db.getHistoryDao().findAllIds()
			for (mangaId in historyIds) {
				if (!ids.remove(mangaId)) dao.upsert(TrackEntity.create(mangaId))
			}
		}
		if (AppSettings.TRACK_FAVOURITES in settings.trackSources) {
			val favoritesIds = db.getFavouritesDao().findIdsWithTrackOrNewChaptersDownload()
			for (mangaId in favoritesIds) {
				if (!ids.remove(mangaId)) dao.upsert(TrackEntity.create(mangaId))
			}
			val privateIds = db.getPrivateFavouritesDao().findIdsWithTrackOrNewChaptersDownload()
			for (mangaId in privateIds) {
				if (!ids.remove(mangaId)) dao.upsert(TrackEntity.create(mangaId))
			}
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
				lastCheckTime = System.currentTimeMillis(),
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
		if (isGcCalled.compareAndSet(false, true)) gc()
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
internal suspend fun MangaDatabase.updateFeedReadState(ids: Set<Long>, read: Boolean, space: Int = 0): ReversibleHandle? {
	if (ids.isEmpty() || space !in 0..1) return null
	val logsDao = getTrackLogsDao()
	val tracksDao = getTracksDao()
	val historyDao = getHistoryDao()
	val change = withTransaction {
		val originalLogs = ids.mapNotNull { id ->
			logsDao.findById(id)?.takeIf { it.space == space && it.isUnread == read }
		}
		if (originalLogs.isEmpty()) return@withTransaction null

		val historyByManga = HashMap<Long, HistoryEntity?>()
		val trackerByManga = HashMap<Long, TrackEntity?>()
		val touchedIds = HashMap<Long, MutableSet<Long>>()
		for (log in originalLogs) {
			if (!historyByManga.containsKey(log.mangaId)) {
				historyByManga[log.mangaId] = historyDao.findIncludingDeleted(log.mangaId)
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
		FeedStatusChange(originalLogs, historyByManga, trackerByManga, counterResets)
	} ?: return null

	return ReversibleHandle {
		withTransaction {
			// A real Reader write after the Feed action takes precedence over a stale Undo.
			val historyUnchanged = change.historyByManga.mapValues { (mangaId, snapshot) ->
				historyDao.findIncludingDeleted(mangaId) == snapshot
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
				val current = logsDao.findById(original.id)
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
		}
	}
}
