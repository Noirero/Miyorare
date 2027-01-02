package org.koitharu.kotatsu.sync.domain

import org.koitharu.kotatsu.backup.local.data.model.validNormalNote

import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.backup.local.data.normalAppSettings
import org.koitharu.kotatsu.core.prefs.CHAPTER_READ_PREFIX
import org.koitharu.kotatsu.core.prefs.isNormalChapterReadKey
import org.koitharu.kotatsu.sync.data.model.SyncConfig
import org.koitharu.kotatsu.sync.data.model.SyncFavouriteDeletion
import org.koitharu.kotatsu.sync.data.model.SyncSnapshot

internal fun SyncSnapshot.resolveBookmarkDeletions(): SyncSnapshot = copy(
	bookmarks = SyncMerger.mergeBookmarks(bookmarks, emptyList(), normalBookmarkDeletions),
)

/** A compact deletion can only be superseded by a strictly newer Normal visit. */
internal fun SyncSnapshot.resolveHistoryDeletions(cutoff: Long = 0L, redact: Set<Long> = emptySet()): SyncSnapshot {
	val removed = normalHistoryDeletions.filterValues { it > 0 }.toMutableMap()
	val visits = SyncMerger.mergeHistory(emptyList(), history).filter { row ->
		val version = maxOf(row.createdAt, row.updatedAt, row.deletedAt)
		when {
			version <= (removed[row.mangaId] ?: Long.MIN_VALUE) -> false
			// A protected title loses its metadata immediately. Only an explicit Normal removal survives.
			row.deletedAt > 0L && (row.deletedAt < cutoff || row.mangaId in redact) -> {
				removed[row.mangaId] = version
				false
			}
			else -> {
				removed.remove(row.mangaId)
				true
			}
		}
	}
	return if (visits == history && removed == normalHistoryDeletions) this
	else copy(history = visits, normalHistoryDeletions = removed)
}

internal fun SyncSnapshot.normalFeedOnly(blocked: Set<Long> = emptySet()): SyncSnapshot {
	val logs = feed.filter { schemaVersion >= SyncSnapshot.FEED_SCHEMA_VERSION && it.isNormal() && it.mangaId !in blocked }
	val counters = tracks.filter { schemaVersion >= SyncSnapshot.FEED_SCHEMA_VERSION && it.isNormal() && it.mangaId !in blocked }
	return if (logs.size == feed.size && counters.size == tracks.size) this else copy(feed = logs, tracks = counters)
}

/** Restore deletion keys before category remapping, conflict resolution and retention checks. */
internal fun SyncSnapshot.expandFavouriteDeletions(): SyncSnapshot {
	if (favouriteDeletions.isEmpty()) return this
	return copy(
		favourites = SyncMerger.mergeFavourites(favourites, favouriteDeletions.map { it.asFavourite() }),
		favouriteDeletions = emptyList(),
	)
}

/** Even a device with no Private titles can receive Private settings from an older build. */
internal fun SyncSnapshot.normalConfigOnly(
	ids: Set<Long>, personalBlocked: Set<Long> = ids, onSkip: () -> Unit = {},
): SyncSnapshot {
	val old = config ?: return this
	val settings = old.settings.normalAppSettings(ids, personalBlocked, onSkip)
	val prefs = old.mangaPrefs.filterNot { it.mangaId in personalBlocked }
	if (prefs.size != old.mangaPrefs.size) onSkip()
	if (settings == old.settings && prefs.size == old.mangaPrefs.size) return this
	return copy(config = SyncConfig(old.revision, settings, old.readerGrid, old.sourceSettings, prefs))
}

/** Keep the original instance when the remote file needs no privacy rewrite. */
internal fun SyncSnapshot.scrubPrivateOnly(
	ids: Set<Long>,
	privateCache: Set<Long> = emptySet(),
	personalBlocked: Set<Long> = ids,
	onSkip: () -> Unit = {},
): SyncSnapshot {
	val normal = resolveHistoryDeletions(redact = ids).normalJourneyOnly(ids, privateCache).normalConfigOnly(ids, personalBlocked, onSkip)
		.normalPersonalOnly(personalBlocked, onSkip)
	if (ids.isEmpty()) return normal
	var redacted = false
	val memberships = favourites.mapNotNull { row ->
		when {
			row.manga == null -> row
			row.mangaId !in ids && row.manga.id !in ids -> row
			row.deletedAt <= 0 -> null
			else -> {
				redacted = true
				row.copy(sortKey = 0, isPinned = false, createdAt = 0, manga = null)
			}
		}
	}
	val progress = normal.history.filterNot { it.mangaId in ids || it.manga.id in ids }
	val tracking = tracks.filterNot { it.mangaId in ids || it.manga.id in ids }
	val logs = feed.filterNot { it.mangaId in ids || it.manga.id in ids }
	if (!redacted && memberships.size == favourites.size && progress.size == normal.history.size &&
		tracking.size == tracks.size &&
		logs.size == feed.size
	) return normal
	return normal.copy(
		favourites = memberships, history = progress,
		tracks = tracking, feed = logs,
	)
}

internal fun SyncSnapshot.normalPersonalOnly(blocked: Set<Long>, onSkip: () -> Unit): SyncSnapshot {
	val marks = bookmarks.filterNot { group ->
		group.manga.id in blocked || group.bookmarks.any { it.space != 0 || it.mangaId != group.manga.id }
	}
	val removed = normalBookmarkDeletions.filterKeys { it !in blocked }
	val notes = normalNotes.filter { it.mangaId !in blocked && it.validNormalNote() }
	val links = scrobblings.filterNot { it.mangaId in blocked }
	if (removed.size == normalBookmarkDeletions.size && marks.size == bookmarks.size &&
		links.size == scrobblings.size && notes.size == normalNotes.size
	) return this
	onSkip()
	return copy(bookmarks = marks, normalBookmarkDeletions = removed, scrobblings = links, normalNotes = notes)
}

internal fun SyncSnapshot.forDrive(): SyncSnapshot {
	val partitioned = partitionFavouriteDeletions()
	val old = partitioned.config ?: return partitioned
	val settings = old.settings.filterKeys { key ->
		!key.startsWith(CHAPTER_READ_PREFIX) || key.isNormalChapterReadKey()
	}
	if (settings.size == old.settings.size) return partitioned
	return partitioned.copy(config = SyncConfig(old.revision, settings, old.readerGrid, old.sourceSettings, old.mangaPrefs))
}

/** Keep remote flags visible during comparison so a stale Private key forces a clean upload. */
internal fun SyncSnapshot.partitionFavouriteDeletions(): SyncSnapshot {
	if (favourites.none { it.manga == null }) return this
	return copy(
		favourites = favourites.filter { it.manga != null },
		favouriteDeletions = favouriteDeletions + favourites.mapNotNull {
			if (it.manga == null) SyncFavouriteDeletion(it.mangaId, it.categoryId, it.deletedAt) else null
		},
	)
}

internal fun Json.encodeDrivePayload(
	snapshot: SyncSnapshot,
	privateOnly: Set<Long>,
	privateCache: Set<Long> = emptySet(),
	personalBlocked: Set<Long> = privateOnly,
	onSkip: () -> Unit = {},
): ByteArray = encodeToString(
	SyncSnapshot.serializer(),
	snapshot.normalFeedOnly(privateOnly).scrubPrivateOnly(privateOnly, privateCache, personalBlocked, onSkip)
		.forDrive().withNoteWireVersion(),
).encodeToByteArray()

/** Old clients replace the whole tracking row, so they must not read progress-only scores. */
internal fun SyncSnapshot.withNoteWireVersion(): SyncSnapshot {
	val version = when {
		scrobblings.isNotEmpty() -> SyncSnapshot.TRACKING_SCORE_SCHEMA_VERSION
		normalNotes.isNotEmpty() -> SyncSnapshot.NOTES_SCHEMA_VERSION
		else -> SyncSnapshot.FEED_SCHEMA_VERSION
	}
	return if (schemaVersion == version) this else copy(schemaVersion = version)
}
