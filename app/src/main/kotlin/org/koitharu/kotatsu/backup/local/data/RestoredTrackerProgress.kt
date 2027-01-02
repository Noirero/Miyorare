package org.koitharu.kotatsu.backup.local.data

import android.content.Context
import androidx.core.content.edit
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.ChapterEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.details.data.ChapterProgressEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.history.data.HISTORY_OWNER_CONFLICT
import org.koitharu.kotatsu.history.data.HistoryEntity
import org.koitharu.kotatsu.history.data.canImportOver
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblingEntity
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import javax.inject.Inject

/** Only a link imported with its manga may supply missing read state. Never match by title. */
internal data class RestoredLink(val service: Int, val id: Int, val target: Long) {
	val supported get() = id > 0 && target > 0 &&
		(service == ScrobblerService.ANILIST.id || service == ScrobblerService.MANGABAKA.id)

	val key get() = "$service:$id:$target"
}

private fun ScrobblingEntity.link() = RestoredLink(scrobbler, id, targetId)

internal fun ScrobblingEntity.readThrough(): Int = when (scrobbler) {
	ScrobblerService.ANILIST.id -> when (status) {
		"CURRENT", "REPEATING", "COMPLETED", "PAUSED", "DROPPED" -> chapter
		else -> 0
	}
	ScrobblerService.MANGABAKA.id -> when (status) {
		"reading", "rereading", "completed", "paused", "dropped" -> chapter
		else -> 0
	}
	else -> 0
}.coerceAtLeast(0)

internal fun keepLocalCursor(local: HistoryEntity, incoming: HistoryEntity, chapters: List<ChapterEntity>): Boolean {
	if (local.space != FavouriteSpace.NORMAL.dbValue || local.deletedAt != 0L) return true
	if (local.chapterId == incoming.chapterId) return local.page > incoming.page ||
		(local.page == incoming.page && local.scroll >= incoming.scroll)
	val current = chapters.singleOrNull { it.chapterId == local.chapterId } ?: return true
	val restored = chapters.singleOrNull { it.chapterId == incoming.chapterId } ?: return true
	return current.branch != restored.branch || current.source != restored.source || current.index >= restored.index
}

internal fun trackedChapters(
	chapters: List<ChapterEntity>,
	source: String,
	history: HistoryEntity?,
	through: Int,
): List<ChapterEntity> {
	if (through <= 0 || chapters.isEmpty() || source.isBlank()) return emptyList()
	val branch = if (history != null) {
		if (history.space != FavouriteSpace.NORMAL.dbValue || history.deletedAt != 0L) return emptyList()
		val current = chapters.singleOrNull { it.chapterId == history.chapterId } ?: return emptyList()
		current.branch
	} else {
		if (chapters.any { it.branch != chapters.first().branch }) return emptyList()
		chapters.first().branch
	}
	// A tracker number cannot disambiguate volume resets, duplicate releases or unnumbered extras.
	val selected = chapters.filter { it.branch == branch && it.number > 0f }
	var previous = 0f
	for (chapter in selected) {
		if (chapter.source != source || chapter.number <= previous) return emptyList()
		previous = chapter.number
	}
	val uniqueUrls = chapters.groupingBy { it.url }.eachCount()
	return selected.filter {
		it.number >= 1f && it.number <= through && it.number % 1f == 0f &&
			it.url.isNotBlank() && uniqueUrls[it.url] == 1
	}
}

class RestoredTrackerProgress @Inject constructor(
	@ApplicationContext context: Context,
	private val db: MangaDatabase,
	private val settings: AppSettings,
) {
	// A restore may precede login or chapter download. Keep only numeric link identities locally
	// until the first successful refresh of each restored link, outside exported app settings.
	private val pending = context.getSharedPreferences("restored_tracker_links", Context.MODE_PRIVATE)

	internal suspend fun restore(
		links: Map<Long, Set<RestoredLink>>,
		conflicts: Map<Long, HistoryEntity>,
		onFailure: (Throwable) -> Unit,
	) {
		val editor = pending.edit()
		for ((id, imported) in links) {
			val keys = runCatchingCancellable { restoreTitle(id, imported, conflicts[id]) }
				.onFailure(onFailure).getOrNull() ?: continue
			if (keys.isNotEmpty()) editor.putStringSet(id.toString(), keys)
			else editor.remove(id.toString())
		}
		editor.apply()
	}

	private suspend fun restoreTitle(id: Long, imported: Set<RestoredLink>, incoming: HistoryEntity?): Set<String> =
		db.withTransaction {
			val matched = matchingLinks(id, imported)
			val chapters = db.getChaptersDao().findAll(id)
			val historyDao = db.getHistoryDao()
			val local = historyDao.findIncludingDeleted(id, FavouriteSpace.NORMAL.dbValue)
			if (incoming != null) {
				// Ownership can change between reading the ZIP and resolving a restored link.
				check(incoming.mangaId == id && incoming.canImportOver(local)) { HISTORY_OWNER_CONFLICT }
				if (local == null || !keepLocalCursor(local, incoming, chapters)) historyDao.upsert(incoming)
			}
			if (matched.isEmpty() || !applyProgress(id, chapters, matched)) return@withTransaction emptySet()
			matched.mapTo(mutableSetOf()) { it.link().key }
		}

	internal suspend fun onRefresh(id: Long, refreshed: List<ScrobblingEntity>) {
		val key = id.toString()
		val waiting = pending.getStringSet(key, null) ?: return
		val received = refreshed.filter { it.mangaId == id && it.link().key in waiting }
		if (received.isEmpty()) return
		val completed = db.withTransaction {
			val matched = matchingLinks(id, received.mapTo(mutableSetOf()) { it.link() })
			val chapters = db.getChaptersDao().findAll(id)
			if (matched.isEmpty() || chapters.isEmpty() || !applyProgress(id, chapters, matched)) {
				return@withTransaction emptySet<String>()
			}
			matched.mapTo(mutableSetOf()) { it.link().key }
		}
		if (completed.isEmpty()) return
		val remaining = waiting - completed
		pending.edit {
			if (remaining.isEmpty()) remove(key) else putStringSet(key, remaining)
		}
	}

	private suspend fun matchingLinks(id: Long, imported: Set<RestoredLink>): List<ScrobblingEntity> =
		db.getScrobblingDao().findAll(id).groupBy { it.scrobbler }.values.mapNotNull { rows ->
			rows.singleOrNull()?.takeIf { it.link() in imported }
		}

	private suspend fun applyProgress(id: Long, chapters: List<ChapterEntity>, links: List<ScrobblingEntity>): Boolean {
		val history = db.getHistoryDao().findIncludingDeleted(id, FavouriteSpace.NORMAL.dbValue)
		if (history != null && (history.space != FavouriteSpace.NORMAL.dbValue || history.deletedAt != 0L)) return false
		if (db.getHistoryDao().hasNonNormalCursor(id) || db.getPrivateFavouritesDao().findCategoriesCount(id) != 0) return false
		val manga = db.getMangaDao().find(id)?.toManga() ?: return false
		if (manga.isNovelContent || settings.isIncognitoModeEnabled(manga.isNsfw())) return false
		if (!settings.isScrobblingProgressSyncEnabled) return true
		val overrides = settings.getChapterReadOverrides(id)
		val entries = trackedChapters(chapters, manga.source.name, history, links.maxOf { it.readThrough() })
			.filter { overrides[it.chapterId] != false && settings.getChapterPageResetStamp(id, it.chapterId) >= 0 }
			.map { chapter ->
				val cursor = history?.takeIf { it.chapterId == chapter.chapterId }
				ChapterProgressEntity(
					mangaId = id, source = chapter.source, url = chapter.url, space = FavouriteSpace.NORMAL.dbValue,
					page = cursor?.page ?: 0, scroll = cursor?.scroll?.toInt() ?: 0, totalPages = null,
				)
			}
		if (entries.isNotEmpty()) db.getChapterProgressDao().insertMissing(entries)
		return true
	}
}
