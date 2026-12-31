package org.koitharu.kotatsu.tracker.domain

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.backup.local.data.model.MangaBackup
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.sync.data.model.SyncFeedEntry
import org.koitharu.kotatsu.sync.data.model.SyncTrack
import org.koitharu.kotatsu.tracker.data.HeldFeedRow
import org.koitharu.kotatsu.tracker.data.TrackEntity
import org.koitharu.kotatsu.tracker.data.TrackLogEntity
import java.util.UUID

internal enum class ReviewDecision(val destination: FavouriteSpace?) {
	NORMAL(FavouriteSpace.NORMAL), PRIVATE(FavouriteSpace.PRIVATE), KEEP(null), DELETE(null)
}

internal enum class ReviewResult { DONE, FULL, CHANGED, UNAVAILABLE }

private val archiveJson = Json { allowSpecialFloatingPointValues = true }

/** A counter belongs to a title, not to any particular chapter or archive event. */
internal data class LegacyFeedItem(
	val key: String,
	val mangaId: Long,
	val title: String,
	val source: String,
	val url: String,
	val count: Int? = null,
	val time: Long = 0,
	val chapters: String? = null,
	val chapterIds: String = "",
	val unread: Boolean = false,
	val logId: Long = 0,
	val eventId: String = "",
	val payload: String? = null,
) {
	val readable get() = count != null || chapters != null
}

private fun HeldFeedRow.decode(): LegacyFeedItem {
	fun item(id: Long, manga: MangaBackup, time: Long): LegacyFeedItem {
		require(id == manga.id && manga.source.isNotBlank() && manga.title.isNotBlank() && manga.url.isNotBlank())
		return LegacyFeedItem(key, id, manga.title, manga.source, manga.url, time = time, payload = payload)
	}
	return try {
		when (key.substringBefore(':')) {
			"log" -> archiveJson.decodeFromString(SyncFeedEntry.serializer(), payload).let {
				item(it.mangaId, it.manga, it.createdAt).copy(
					chapters = it.chapters, chapterIds = it.chapterIds, unread = it.isUnread,
				)
			}
			"track" -> archiveJson.decodeFromString(SyncTrack.serializer(), payload).let {
				item(it.mangaId, it.manga, it.lastCheckTime).copy(count = it.newChapters)
			}
			else -> throw IllegalArgumentException()
		}
	} catch (_: IllegalArgumentException) {
		// Keep or explicitly delete an unreadable row. Never display the raw payload or parse error.
		LegacyFeedItem(key, 0, "", "", "", payload = payload)
	}
}

internal class LegacyFeedReview(private val db: MangaDatabase, private val authorized: () -> Boolean) {
	private val logs = db.getTrackLogsDao()
	private val tracks = db.getTracksDao()

	private suspend fun checkAccess() {
		currentCoroutineContext().ensureActive()
		if (!authorized()) throw CancellationException("Private review expired")
	}

	suspend fun load(): List<LegacyFeedItem> = db.withTransaction { snapshot() }

	private suspend fun snapshot(): List<LegacyFeedItem> {
		checkAccess()
		val events = logs.logsForReview()
		val counters = logs.countersForReview()
		val ids = (events.map { it.mangaId } + counters.map { it.mangaId }).distinct()
		val titles = ids.chunked(500).flatMap { logs.reviewTitles(it) }.associateBy { it.id }
		val items = mutableListOf<LegacyFeedItem>()
		for (log in events) {
			val manga = titles.getValue(log.mangaId)
			items += LegacyFeedItem("local:${log.id}", manga.id, manga.title, manga.source, manga.url,
				time = log.createdAt, chapters = log.chapters, chapterIds = log.chapterIds, unread = log.isUnread,
				logId = log.id, eventId = log.eventId)
		}
		for (counter in counters) {
			val manga = titles.getValue(counter.mangaId)
			items += LegacyFeedItem("counter:${manga.id}", manga.id, manga.title, manga.source, manga.url, count = counter.count)
		}
		for (row in logs.heldForReview()) {
			checkAccess()
			items += row.decode()
		}
		items.sortWith(compareBy({ it.title }, { it.mangaId }, { it.payload != null }))
		checkAccess()
		return items
	}

	suspend fun decide(selected: List<LegacyFeedItem>, decision: ReviewDecision): ReviewResult = db.withTransaction {
		checkAccess()
		require(selected.isNotEmpty() && selected.distinctBy { it.key }.size == selected.size)
		if (decision == ReviewDecision.KEEP) return@withTransaction ReviewResult.DONE
		val current = snapshot().associateBy { it.key }
		if (selected.any { current[it.key] != it }) return@withTransaction ReviewResult.CHANGED
		val destination = decision.destination
		val missing = mutableSetOf<Long>()
		if (destination != null) {
			// Reassigning UNKNOWN in place needs no extra slot. Never trim to admit a review.
			val additional = selected.count { it.payload != null && it.chapters != null }
			if (additional > 0 && additional > MAX_LOG_SIZE - logs.physicalSize()) return@withTransaction ReviewResult.FULL
			val groups = selected.groupBy { it.mangaId }
			val titles = groups.keys.chunked(500).flatMap { logs.reviewTitles(it) }.associateBy { it.id }
			for ((id, rows) in groups) {
				checkAccess()
				val eligible = when (destination) {
					FavouriteSpace.NORMAL -> tracks.canExport(id)
					FavouriteSpace.PRIVATE -> tracks.isPrivateFeedOwner(id)
				}
				if (!eligible || rows.any { !it.readable || (it.count ?: 0) < 0 }) return@withTransaction ReviewResult.UNAVAILABLE
				val manga = titles[id]
				if (manga == null) missing += id
				val source = manga?.source ?: rows.first().source
				val url = manga?.url ?: rows.first().url
				if (rows.any { it.source != source || it.url != url }) return@withTransaction ReviewResult.UNAVAILABLE
				val total = tracks.findNewChapters(id, destination.dbValue).toLong() + rows.sumOf { it.count?.toLong() ?: 0L }
				if (total !in 0L..Int.MAX_VALUE.toLong()) return@withTransaction ReviewResult.UNAVAILABLE
			}
		}
		for (row in selected) {
			checkAccess()
			if (destination != null) assign(row, destination.dbValue, missing.remove(row.mangaId))
			// These are unassigned inputs, never a deletion of a synced Normal event.
			when {
				row.payload != null -> check(logs.removeHeld(row.key, row.payload) == 1)
				row.count != null -> check(logs.removeLegacyCounter(row.mangaId, row.count) == 1)
				decision == ReviewDecision.DELETE -> check(logs.removeUnknown(row.logId, row.eventId) == 1)
			}
		}
		checkAccess()
		ReviewResult.DONE
	}

	private suspend fun assign(row: LegacyFeedItem, space: Int, restoreParent: Boolean) {
		val id = row.mangaId
		if (restoreParent) {
			// Detached archive: restore only the selected parent. Never overwrite a local title or import a cursor.
			val payload = checkNotNull(row.payload)
			val manga = if (row.count == null) archiveJson.decodeFromString(SyncFeedEntry.serializer(), payload).manga
				else archiveJson.decodeFromString(SyncTrack.serializer(), payload).manga
			db.getMangaDao().upsert(manga.toEntity())
		}
		if (space == FavouriteSpace.NORMAL.dbValue) tracks.initialize(TrackEntity.create(id))
		when {
			row.count != null -> tracks.setCounter(id, tracks.findNewChapters(id, space) + row.count, space)
			row.payload == null -> check(logs.assignUnknown(row.logId, row.eventId, space, UUID.randomUUID().toString()) == 1)
			else -> logs.insert(TrackLogEntity(mangaId = id, chapters = checkNotNull(row.chapters),
				chapterIds = row.chapterIds, createdAt = row.time, isUnread = row.unread, space = space))
		}
	}
}
