package org.koitharu.kotatsu.download.domain

import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.downloadAddition
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.domain.model.LocalManga
import java.io.FileDescriptor

/** Short handoff between single-chapter workers and the asynchronous Local index collector. */
internal object ChapterPublications {
	private const val MAX_PINS = 8
	private const val RETENTION_MS = 120_000L
	private val cleanup = CoroutineScope(Dispatchers.IO)
	private val recent = ArrayDeque<Publication>()

	internal class Publication(
		val remoteId: Long,
		val space: FavouriteSpace,
		val path: String,
		val descriptor: FileDescriptor,
		event: LocalManga,
	) {
		private val localId = event.manga.id
		private val revision = PrivateFavouritesIsolation.searchRevision.value
		var pending: LocalManga? = event
		lateinit var expiry: Job

		// Called inside the owner's transaction. A directory match alone cannot prove ownership.
		suspend fun matches(db: MangaDatabase, destinations: DownloadDestinationStore): Boolean {
			val copy = db.downloadAddition(localId, path, destinations, allowIndexedCopy = true) ?: return false
			if (copy.space != space || remoteId !in copy.owners || copy.owners.any { it != localId && it != remoteId }) {
				return false
			}
			return revision.mutations == 0 && revision == PrivateFavouritesIsolation.searchRevision.value &&
				stillPinned(this)
		}
	}

	@Synchronized
	fun publish(remoteId: Long, space: FavouriteSpace, event: LocalManga, pinned: FileDescriptor) {
		val path = runCatching { event.file.canonicalPath }.getOrNull() ?: return
		if (!sameDirectory(pinned, path)) return
		val duplicate = runCatching { Os.dup(pinned) }.getOrNull() ?: return
		val publication = Publication(remoteId, space, path, duplicate, event)
		if (recent.size == MAX_PINS) expire(recent.first())
		recent.addLast(publication)
		publication.expiry = cleanup.launch {
			delay(RETENTION_MS)
			expire(publication)
		}
	}

	@Synchronized
	fun previous(remoteId: Long, space: FavouriteSpace, path: String) =
		recent.lastOrNull { it.remoteId == remoteId && it.space == space && it.path == path }

	@Synchronized
	fun consume(event: LocalManga): Publication? =
		recent.firstOrNull { it.pending === event }?.also { it.pending = null }

	@Synchronized
	private fun expire(publication: Publication) {
		if (recent.remove(publication)) {
			publication.expiry.cancel()
			runCatching { Os.close(publication.descriptor) }
		}
	}

	@Synchronized
	private fun stillPinned(publication: Publication) =
		publication in recent && sameDirectory(publication.descriptor, publication.path)

	fun sameDirectory(pinned: FileDescriptor, path: String) = runCatching {
		val old = Os.fstat(pinned)
		val current = Os.stat(path)
		OsConstants.S_ISDIR(old.st_mode) && old.st_dev == current.st_dev && old.st_ino == current.st_ino
	}.getOrDefault(false)
}
