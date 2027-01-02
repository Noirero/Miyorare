package org.koitharu.kotatsu.alternatives.domain

import dagger.Reusable
import org.koitharu.kotatsu.bookmarks.data.BookmarkEntity
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.details.data.ChapterPersonalEntity
import org.koitharu.kotatsu.details.data.MangaNotesRepository
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.PrivateFavouriteEntity
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.reader.ui.config.MangaReaderProfileStore
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.tracker.data.TrackEntity
import java.io.File
import javax.inject.Inject

/**
 * Lossless state-transfer authority for source replacement.
 *
 * This deliberately does not replace the compatibility behaviour of [MigrateUseCase]. Only callers
 * that explicitly request lossless source replacement use this path. Any ambiguous chapter mapping
 * or incompatible destination state aborts before destructive source cleanup.
 */
@Reusable
class LosslessMigrationTransfer @Inject constructor(
	private val database: MangaDatabase,
	private val settings: AppSettings,
	private val notesRepository: MangaNotesRepository,
	private val readerProfileStore: MangaReaderProfileStore,
) {

	suspend fun prepare(oldManga: Manga, newManga: Manga): Plan {
		require(oldManga.id != newManga.id) { "Lossless migration requires a new manga identity" }
		val chapterTargets = buildConservativeChapterMap(oldManga, newManga)

		val oldNote = notesRepository.get(oldManga.id)
		val newNote = notesRepository.get(newManga.id)
		if (oldNote != null && newNote != null && oldNote != newNote) {
			conflict("Destination manga already has a different manga note", MigrationConflictReason.READER_SETTINGS)
		}

		val oldProfile = readerProfileStore.get(oldManga.id)
		val newProfile = readerProfileStore.get(newManga.id)
		if (oldProfile != null && newProfile != null && oldProfile != newProfile) {
			conflict("Destination manga already has a different Reader profile", MigrationConflictReason.READER_SETTINGS)
		}

		return Plan(oldManga, newManga, chapterTargets, readOverrides(oldManga, newManga, chapterTargets, strict = true))
	}

	internal fun readOverrides(
		oldManga: Manga,
		newManga: Manga,
		targets: Map<Long, MangaChapter> = buildConservativeChapterMap(oldManga, newManga),
		strict: Boolean = false,
	): List<ReadOverrides> = FavouriteSpace.entries.mapNotNull { space ->
		val source = settings.getChapterReadOverrides(oldManga.id, space)
		if (source.isEmpty()) return@mapNotNull null
		val target = settings.getChapterReadOverrides(newManga.id, space)
		val merged = LinkedHashMap(target)
		var preserved = false
		for ((id, value) in source) {
			val chapterId = if (strict) mappedChapterId(targets, id, "chapter read override") else targets[id]?.id
			if (chapterId == null || (merged[chapterId] != null && merged[chapterId] != value)) {
				if (strict) conflict("Destination manga already has a conflicting chapter read override for $chapterId", MigrationConflictReason.READER_SETTINGS)
				preserved = true
			} else {
				merged[chapterId] = value
			}
		}
		ReadOverrides(space, target, merged, preserved)
	}

	fun prepareReadOverrides(plan: Plan): Boolean {
		return writeReadOverrides(plan.newManga.id, plan.readOverrides)
	}

	internal fun writeReadOverrides(id: Long, changes: List<ReadOverrides>, rollback: Boolean = false): Boolean {
		val changed = changes.filter { it.target != it.merged }
		for (change in changed) {
			settings.setChapterReadOverrides(id, if (rollback) change.target else change.merged, change.space)
		}
		return changed.isNotEmpty()
	}

	fun rollbackReadOverrides(plan: Plan, prepared: Boolean) {
		if (!prepared) return
		writeReadOverrides(plan.newManga.id, plan.readOverrides, rollback = true)
	}

	fun finishReadOverrides(plan: Plan) {
		for (change in plan.readOverrides) {
			settings.setChapterReadOverrides(plan.oldManga.id, emptyMap(), change.space)
		}
	}

	/** Must be invoked from the same Room transaction as the rest of the migration. */
	suspend fun applyRoom(plan: Plan): Result {
		val oldId = plan.oldManga.id
		val newId = plan.newManga.id
		database.requireMigratableHistory(oldId, newId)
		database.moveScopedNotes(
			plan.oldManga, plan.newManga, plan.chapterTargets.mapValues { it.value.id },
			org.koitharu.kotatsu.bookmarks.domain.BookmarkAccess.normal,
		)

		val favouritesDao = database.getFavouritesDao()
		val privateFavouritesDao = database.getPrivateFavouritesDao()
		val oldFavourites = favouritesDao.findAllRaw(oldId)
		val targetFavourites = favouritesDao.findAllRaw(newId).associateBy { it.categoryId }
		for (source in oldFavourites) {
			targetFavourites[source.categoryId]?.let { target ->
				if (!sameFavourite(source, target)) conflict("Favourite category ${source.categoryId} conflicts at destination", MigrationConflictReason.LIBRARY_STATE)
			}
		}
		val oldPrivateFavourites = privateFavouritesDao.findAllRaw(oldId)
		val targetPrivateFavourites = privateFavouritesDao.findAllRaw(newId).associateBy { it.categoryId }
		for (source in oldPrivateFavourites) {
			targetPrivateFavourites[source.categoryId]?.let { target ->
				if (!samePrivateFavourite(source, target)) conflict("Private favourite category ${source.categoryId} conflicts at destination", MigrationConflictReason.LIBRARY_STATE)
			}
		}
		val wasPrivateOnly = oldPrivateFavourites.isNotEmpty() && oldFavourites.isEmpty()

		if (oldFavourites.isNotEmpty()) {
			favouritesDao.delete(oldId)
			for (entry in oldFavourites) favouritesDao.upsert(entry.copy(mangaId = newId))
		}
		if (oldPrivateFavourites.isNotEmpty()) {
			privateFavouritesDao.delete(oldId)
			for (entry in oldPrivateFavourites) privateFavouritesDao.upsert(entry.copy(mangaId = newId))
		}

		migrateLibraryGroups(plan)

		val preferencesDao = database.getPreferencesDao()
		val oldPreferences = preferencesDao.find(oldId)
		val targetPreferences = preferencesDao.find(newId)
		if (oldPreferences != null && targetPreferences != null && oldPreferences.copy(mangaId = newId) != targetPreferences) {
			conflict("Destination manga already has different per-manga preferences", MigrationConflictReason.READER_SETTINGS)
		}
		if (oldPreferences != null) {
			preferencesDao.delete(oldId)
			if (targetPreferences == null) preferencesDao.upsert(oldPreferences.copy(mangaId = newId))
		}

		val migratedScrobblers = migrateScrobblingRows(oldId, newId)

		val bookmarksDao = database.getBookmarksDao()
		val oldBookmarks = bookmarksDao.findAll(oldId, FavouriteSpace.NORMAL.dbValue)
		val targetBookmarks = bookmarksDao.findAll(newId, FavouriteSpace.NORMAL.dbValue).associateBy { it.pageId }
		val migratedBookmarks = oldBookmarks.map { source ->
			val migrated = source.copy(
				mangaId = newId,
				chapterId = mappedChapterId(plan.chapterTargets, source.chapterId, "bookmark"),
			)
			targetBookmarks.values.firstOrNull { it.sameLocation(migrated) }?.let { target ->
				if (target != migrated) conflict("Destination bookmark ${migrated.pageId} conflicts with source bookmark", MigrationConflictReason.BOOKMARKS)
			}
			migrated
		}
		if (oldBookmarks.isNotEmpty()) {
			oldBookmarks.forEach { bookmarksDao.remove(it) }
			val missing = migratedBookmarks.filter { targetBookmarks[it.pageId] == null }
			missing.forEach { bookmarksDao.insertNew(it) }
		}

		val historyDao = database.getHistoryDao()
		val oldHistory = historyDao.findIncludingDeleted(oldId, FavouriteSpace.NORMAL.dbValue)
		val migratedHistory = oldHistory?.let { history ->
			history.copyForMigration(
				mangaId = newId,
				chapterId = mappedChapterId(plan.chapterTargets, history.chapterId, "history"),
				chaptersCount = plan.newManga.chapters.orEmpty().count {
					it.branch == plan.chapterTargets[history.chapterId]?.branch
				}.takeIf { it > 0 } ?: history.chaptersCount,
			)
		}
		val targetHistory = historyDao.findIncludingDeleted(newId, FavouriteSpace.NORMAL.dbValue)
		if (migratedHistory != null && targetHistory != null && !sameHistory(migratedHistory, targetHistory)) {
			conflict("Destination manga already has different reading history", MigrationConflictReason.DESTINATION_HISTORY)
		}
		if (migratedHistory != null && targetHistory == null) {
			historyDao.insert(migratedHistory)
		}

		migrateStats(oldId, newId)

		if (oldHistory != null && oldHistory.deletedAt == 0L) {
			historyDao.delete(oldId, FavouriteSpace.NORMAL.dbValue)
		}

		val tracksDao = database.getTracksDao()
		val oldTrack = tracksDao.find(oldId)
		val migratedTrack = oldTrack?.let { track ->
			TrackEntity(
				mangaId = newId,
				lastChapterId = if (track.lastChapterId == 0L) 0L else mappedChapterId(
					plan.chapterTargets,
					track.lastChapterId,
					"tracker state",
				),
				newChapters = track.newChapters,
				lastCheckTime = track.lastCheckTime,
				lastChapterDate = track.lastChapterDate,
				lastResult = track.lastResult,
				lastError = track.lastError,
				feedSpace = track.feedSpace,
			)
		}
		val targetTrack = tracksDao.find(newId)
		if (migratedTrack != null && targetTrack != null && !sameTrack(migratedTrack, targetTrack)) {
			conflict("Destination manga already has different tracker state", MigrationConflictReason.TRACKING_STATE)
		}
		if (oldTrack != null) {
			tracksDao.delete(oldId)
			if (targetTrack == null) tracksDao.upsert(checkNotNull(migratedTrack))
		}

		migrateTrackLogs(plan)
		migrateChapterPersonal(plan)
		migrateReaderJourney(plan)
		migrateDownloadOwnership(oldId, newId)

		return Result(
			wasPrivateOnly = wasPrivateOnly,
			newHistory = migratedHistory?.takeIf { it.deletedAt == 0L } ?: targetHistory?.takeIf { it.deletedAt == 0L },
			migratedScrobblers = migratedScrobblers,
		)
	}

	private suspend fun migrateLibraryGroups(plan: Plan) {
		val groupsDao = database.getLibraryGroupsDao()
		for (space in listOf(FavouriteSpace.NORMAL, FavouriteSpace.PRIVATE)) {
			val oldMembers = groupsDao.findMembersByMangaIds(listOf(plan.oldManga.id), space.dbValue)
			if (oldMembers.isEmpty()) continue
			if (oldMembers.size != 1) {
				conflict("Source manga belongs to multiple library groups in ${space.name}", MigrationConflictReason.LIBRARY_STATE)
			}
			val source = oldMembers.single()
			val targetMembers = groupsDao.findMembersByMangaIds(listOf(plan.newManga.id), space.dbValue)
			if (targetMembers.any { it.groupId != source.groupId }) {
				conflict("Destination manga already belongs to a different library group in ${space.name}", MigrationConflictReason.LIBRARY_STATE)
			}
			val target = targetMembers.singleOrNull()
			if (target != null && target.position != source.position) {
				conflict("Library group ${source.groupId} has a different destination position", MigrationConflictReason.LIBRARY_STATE)
			}
			if (target == null) groupsDao.insertMembers(listOf(source.copy(mangaId = plan.newManga.id)))

			val timeline = groupsDao.findTimeline(source.groupId)
			val targetTimeline = timeline.filter { it.mangaId == plan.newManga.id }.associateBy { it.chapterId }
			val inserts = ArrayList<org.koitharu.kotatsu.favourites.groups.data.LibraryGroupTimelineItemEntity>()
			for (item in timeline.filter { it.mangaId == plan.oldManga.id }) {
				val mappedChapterId = mappedChapterId(plan.chapterTargets, item.chapterId, "library group timeline")
				val migrated = item.copy(mangaId = plan.newManga.id, chapterId = mappedChapterId)
				val existing = targetTimeline[mappedChapterId]
				if (existing != null && existing.position != migrated.position) {
					conflict("Library group ${source.groupId} timeline conflicts for chapter $mappedChapterId", MigrationConflictReason.LIBRARY_STATE)
				}
				if (existing == null) inserts += migrated
			}
			if (inserts.isNotEmpty()) groupsDao.insertTimeline(inserts)
			groupsDao.deleteMember(source.groupId, plan.oldManga.id)
		}
	}

	private suspend fun migrateStats(oldId: Long, newId: Long) {
		val statsDao = database.getStatsDao()
		val oldStats = statsDao.findAll(oldId)
		if (oldStats.isEmpty()) return
		val targetStats = statsDao.findAll(newId).associateBy { it.startedAt }
		for (source in oldStats) {
			val migrated = source.copy(mangaId = newId)
			val target = targetStats[source.startedAt]
			if (target != null && target != migrated) conflict("Reading stats conflict at ${source.startedAt}", MigrationConflictReason.TRACKING_STATE)
			if (target == null) statsDao.upsert(migrated)
		}
		database.openHelper.writableDatabase.execSQL(
			"DELETE FROM stats WHERE manga_id = ?",
			arrayOf(oldId),
		)
	}

	private suspend fun migrateTrackLogs(plan: Plan) {
		val dao = database.getTrackLogsDao()
		database.getTracksDao().rekeyProtectedCounters(plan.oldManga.id, plan.newManga.id)
		for (source in dao.findAllForManga(plan.oldManga.id)) {
			val chapterIds = source.chapterIds.split('\n').joinToString("\n") { raw ->
				val id = raw.toLongOrNull() ?: return@joinToString raw
				if (id == 0L) raw else mappedChapterId(plan.chapterTargets, id, "new-chapter feed log").toString()
			}
			dao.rekey(source.id, plan.newManga.id, chapterIds)
		}
	}

	private suspend fun migrateChapterPersonal(plan: Plan) {
		val dao = database.getChapterPersonalDao()
		val sourceByKey = plan.oldManga.chapters.orEmpty().associateBy { it.source.name to it.url }
		val mergedByTarget = LinkedHashMap<Pair<String, String>, ChapterPersonalEntity>()
		for (source in dao.findAll(listOf(plan.oldManga.id))) {
			val oldChapter = sourceByKey[source.source to source.url]
				?: conflict("Per-chapter note/rating no longer resolves to a source chapter", MigrationConflictReason.CHAPTER_MAPPING)
			val targetChapter = plan.chapterTargets[oldChapter.id]
				?: conflict("Per-chapter note/rating chapter cannot be mapped safely", MigrationConflictReason.CHAPTER_MAPPING)
			val key = targetChapter.source.name to targetChapter.url
			val migrated = ChapterPersonalEntity(
				mangaId = plan.newManga.id,
				source = key.first,
				url = key.second,
				rating = source.rating,
				note = source.note,
			)
			val previousSource = mergedByTarget[key]
			mergedByTarget[key] = if (previousSource == null) migrated else mergeChapterPersonal(previousSource, migrated)
		}

		for ((key, source) in mergedByTarget) {
			val target = dao.find(plan.newManga.id, key.first, key.second)
			val merged = if (target == null) source else mergeChapterPersonal(target, source)
			dao.upsert(merged)
		}
		for (source in dao.findAll(listOf(plan.oldManga.id))) {
			dao.delete(plan.oldManga.id, source.source, source.url)
		}
	}

	private fun mergeChapterPersonal(a: ChapterPersonalEntity, b: ChapterPersonalEntity): ChapterPersonalEntity {
		if (a.rating != null && b.rating != null && a.rating != b.rating) conflict("Per-chapter ratings conflict", MigrationConflictReason.CHAPTER_NOTES)
		if (!a.note.isNullOrBlank() && !b.note.isNullOrBlank() && a.note != b.note) conflict("Per-chapter notes conflict", MigrationConflictReason.CHAPTER_NOTES)
		return a.copy(
			rating = a.rating ?: b.rating,
			note = a.note?.takeIf { it.isNotBlank() } ?: b.note,
		)
	}

	private suspend fun migrateReaderJourney(plan: Plan) {
		val dao = database.getReaderJourneyDao()
		val targets = dao.awardsForTransfer(plan.oldManga.id).associate { source ->
			source.chapterId to mappedChapterId(plan.chapterTargets, source.chapterId, "Reader Journey")
		}
		dao.transferAwards(plan.oldManga.id, plan.newManga.id, targets)
	}

	private suspend fun migrateDownloadOwnership(oldId: Long, newId: Long) {
		val dao = database.getFavouriteDownloadIndexDao()
		for (source in dao.findEntries(listOf(oldId))) {
			// A source change cannot settle a disputed physical copy.
			if (dao.findEntriesByPath(source.path).any { it.space != source.space }) continue
			val target = dao.findEntry(source.space, newId)
			if (target != null && !samePath(target.path, source.path)) {
				// Two distinct physical containers cannot share a destination owner.
				// Keep the original index/path intact; migration must not relabel either file.
				continue
			}
			if (target == null) {
				dao.upsert(FavouriteDownloadIndexEntity(newId, source.space, source.path))
			}
			dao.delete(source.space, oldId)
		}
		// local_index is intentionally not re-keyed here. It describes the physical container identity;
		// source replacement must not move or rewrite downloaded files merely to change remote source.
	}

	private suspend fun migrateScrobblingRows(oldId: Long, newId: Long): Set<Int> {
		val dao = database.getScrobblingDao()
		val migrated = LinkedHashSet<Int>()
		for (source in dao.findAll(oldId)) {
			val target = dao.find(source.scrobbler, newId)
			if (target != null && !sameScrobbling(source, target)) {
				conflict("Destination manga already has different scrobbling state for ${source.scrobbler}", MigrationConflictReason.TRACKING_STATE)
			}
			if (target == null) {
				dao.upsert(
					ScrobblingEntity(
						scrobbler = source.scrobbler,
						id = source.id,
						mangaId = newId,
						targetId = source.targetId,
						status = source.status,
						chapter = source.chapter,
						comment = source.comment,
						rating = source.rating,
					),
				)
				migrated += source.scrobbler
			}
			dao.delete(source.scrobbler, oldId)
		}
		return migrated
	}

	private fun buildConservativeChapterMap(oldManga: Manga, newManga: Manga): Map<Long, MangaChapter> {
		val oldChapters = oldManga.chapters.orEmpty()
		val newChapters = newManga.chapters.orEmpty()
		if (oldChapters.isEmpty() || newChapters.isEmpty()) return emptyMap()

		val newByNumber = newChapters.filter { it.number > 0f }.groupBy { it.volume to it.number }
		val tentative = LinkedHashMap<Long, MangaChapter>()
		for (oldChapter in oldChapters) {
			if (oldChapter.number <= 0f) continue
			val candidates = newByNumber[oldChapter.volume to oldChapter.number].orEmpty()
			val target = when {
				candidates.size == 1 -> candidates.single()
				candidates.size > 1 -> candidates.filter { it.branch == oldChapter.branch }.singleOrNull()
				else -> null
			}
			if (target != null) tentative[oldChapter.id] = target
		}

		// A lossless transfer must not collapse two distinct source chapter identities into one target.
		val targetCounts = tentative.values.groupingBy { it.id }.eachCount()
		return tentative.filterValues { targetCounts[it.id] == 1 }
	}

	private fun mappedChapterId(targets: Map<Long, MangaChapter>, oldChapterId: Long, owner: String): Long {
		if (oldChapterId == 0L) return 0L
		return targets[oldChapterId]?.id ?: conflict("$owner references chapter $oldChapterId that cannot be mapped safely", MigrationConflictReason.CHAPTER_MAPPING)
	}

	private fun sameFavourite(a: FavouriteEntity, b: FavouriteEntity): Boolean =
		a.categoryId == b.categoryId && a.sortKey == b.sortKey && a.isPinned == b.isPinned &&
			a.createdAt == b.createdAt && a.deletedAt == b.deletedAt

	private fun samePrivateFavourite(a: PrivateFavouriteEntity, b: PrivateFavouriteEntity): Boolean =
		a.categoryId == b.categoryId && a.sortKey == b.sortKey && a.isPinned == b.isPinned &&
			a.createdAt == b.createdAt && a.deletedAt == b.deletedAt

	private fun sameHistory(a: HistoryEntity, b: HistoryEntity): Boolean =
		a.createdAt == b.createdAt && a.updatedAt == b.updatedAt && a.chapterId == b.chapterId &&
			a.page == b.page && a.scroll == b.scroll && a.percent == b.percent &&
			a.deletedAt == b.deletedAt && a.chaptersCount == b.chaptersCount

	private fun sameTrack(a: TrackEntity, b: TrackEntity): Boolean =
		a.lastChapterId == b.lastChapterId && a.newChapters == b.newChapters &&
			a.lastCheckTime == b.lastCheckTime && a.lastChapterDate == b.lastChapterDate &&
			a.lastResult == b.lastResult && a.lastError == b.lastError

	private fun sameScrobbling(a: ScrobblingEntity, b: ScrobblingEntity): Boolean =
		a.targetId == b.targetId && a.status == b.status && a.chapter == b.chapter &&
			a.comment == b.comment && a.rating == b.rating

	private fun samePath(a: String, b: String): Boolean =
		runCatching { File(a).canonicalPath }.getOrDefault(File(a).absolutePath) ==
			runCatching { File(b).canonicalPath }.getOrDefault(File(b).absolutePath)

	private fun HistoryEntity.copyForMigration(mangaId: Long, chapterId: Long, chaptersCount: Int) = HistoryEntity(
		mangaId = mangaId,
		createdAt = createdAt,
		updatedAt = updatedAt,
		chapterId = chapterId,
		page = page,
		scroll = scroll,
		percent = percent,
		deletedAt = deletedAt,
		space = space,
		chaptersCount = chaptersCount,
	)

	private fun conflict(message: String, reason: MigrationConflictReason): Nothing =
		throw LosslessMigrationConflictException(message, reason)

	data class Plan(
		val oldManga: Manga,
		val newManga: Manga,
		val chapterTargets: Map<Long, MangaChapter>,
		val readOverrides: List<ReadOverrides>,
	)

	data class ReadOverrides(
		val space: FavouriteSpace,
		val target: Map<Long, Boolean>,
		val merged: Map<Long, Boolean>,
		val preserved: Boolean,
	)

	data class Result(
		val wasPrivateOnly: Boolean,
		val newHistory: HistoryEntity?,
		val migratedScrobblers: Set<Int>,
	)
}

internal class LosslessMigrationConflictException(
    message: String,
    val reason: MigrationConflictReason = MigrationConflictReason.OTHER_DATA,
) : IllegalStateException(message)
