package org.koitharu.kotatsu.favourites.domain

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.ExhentaiDownloadedCopy
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.data.output.MaintenanceDirectoryIndex
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga

/**
 * One-shot compatibility repair for downloads created before remote-id ownership was persisted.
 *
 * The migration is deliberately background-only. It starts from the persisted Local index and the
 * existing favourites database; it never walks storage during ordinary list rendering. If that
 * persisted index is both stale and empty, the migration rebuilds it once before reconciliation so
 * startup ordering cannot permanently defer legacy ownership until Details is opened.
 */
@Singleton
class LegacyFavouriteDownloadReconciler @Inject constructor(
	@ApplicationContext context: Context,
	private val favouritesRepository: FavouritesRepository,
	private val database: MangaDatabase,
	private val downloadedContentClassifier: DownloadedContentClassifier,
	private val mangaDataRepository: MangaDataRepository,
	private val localMangaIndex: LocalMangaIndex,
	private val localMangaRepository: LocalMangaRepository,
	private val downloadDestinationStore: DownloadDestinationStore,
	@LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
) {
	private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

	suspend fun reconcileOnce() {
		if (prefs.getBoolean(KEY_COMPLETE, false)) return

		var localSnapshot = localMangaIndex.getPersistedSnapshot()
		if (localSnapshot.isEmpty()) {
			// A cold process may start this migration before a stale Local index has been rebuilt. Do the
			// required maintenance here once instead of waiting for Details to discover the same download.
			localMangaIndex.rebuildIfRequired()
			localSnapshot = localMangaIndex.getPersistedSnapshot()
		}
		if (localSnapshot.isEmpty()) return
		val localTitles = localSnapshot.asSequence()
			.flatMap { sequenceOf(it.manga.title) + it.manga.altTitles.asSequence() }
			.map { it.legacyTitleKey() }
			.filter(String::isNotEmpty)
			.toHashSet()
		if (localTitles.isEmpty()) {
			prefs.edit { putBoolean(KEY_COMPLETE, true) }
			return
		}

		val favouritesBySpace = FavouriteSpace.entries.associateWith { space ->
			favouritesRepository.getAllManga(space)
		}
		val membershipBySpace = favouritesBySpace.mapValues { (_, mangas) ->
			mangas.mapTo(HashSet()) { it.id }
		}
		var allRootsReadable = true
		for (space in FavouriteSpace.entries) {
			// Use the same ownership boundary as interactive badges, including historical roots.
			val configured = downloadDestinationStore.readableRoots(space)
			val readable = configured.filter { it.isDirectory && it.canRead() }
			if (readable.size != configured.size || readable.isEmpty()) allRootsReadable = false
			val roots = readable.map { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) }
			if (roots.isEmpty()) continue
			val candidates = favouritesBySpace.getValue(space)
			val knownIds = downloadedContentClassifier.getDownloadedIds(space, candidates.map { it.id })
			val otherSpace = if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
			for (candidate in candidates) {
				// Current downloads already have authoritative ownership; never parse them during repair.
				if (candidate.id in knownIds || candidate.isLocal || !candidate.hasLegacyTitleCandidate(localTitles)) continue
				reconcile(candidate.id, space, readable, candidate.id in membershipBySpace.getValue(otherSpace))
			}
		}
		// Unavailable storage must not make a one-shot repair permanently forget its candidates.
		if (allRootsReadable) prefs.edit { putBoolean(KEY_COMPLETE, true) }
	}

	/** Explicit refresh never starts the global index rebuild or consumes the migration marker. */
	internal suspend fun scanTitle(
		id: Long,
		space: FavouriteSpace,
		index: MaintenanceDirectoryIndex,
		canPublish: suspend () -> Boolean,
	): RefreshResult {
		val root = checkNotNull(downloadDestinationStore.effectiveRoot(space))
		check(root.isDirectory && root.canRead())
		val other = if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
		return reconcile(id, space, listOf(root), favouritesRepository.isFavorite(id, other), index, canPublish)
	}

	private suspend fun reconcile(
		id: Long,
		space: FavouriteSpace,
		readable: List<File>,
		shared: Boolean,
		index: MaintenanceDirectoryIndex? = null,
		canPublish: suspend () -> Boolean = { true },
	): RefreshResult {
		val distinctRoots = downloadDestinationStore.privateUsesOwnRoot() && !downloadDestinationStore.rootsOverlap()
		// A shared physical root cannot disambiguate membership in both spaces.
		if (!distinctRoots && shared) return RefreshResult.SKIPPED
		val remote = mangaDataRepository.findMangaById(id, withChapters = true) ?: return RefreshResult.SKIPPED
		if (remote.isLocal) return RefreshResult.SKIPPED
		val linked = if (ExhentaiDownloadedCopy.isOfficial(remote)) {
			val recovered = localMangaRepository.findExhentaiInRoots(remote, readable, withDetails = true, space = space, scanIndex = index)
				?: return RefreshResult.CHECKED
			val proof = localMangaRepository.findExhentaiAtPath(remote, recovered.file, withDetails = false, space = space)
			if (proof?.verified != true || (!distinctRoots && proof.receipt?.space != space)) return RefreshResult.SKIPPED
			recovered
		} else {
			val roots = readable.map { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) }
			when {
				index != null -> {
					val files = LocalMangaOutput.maintenanceCandidates(readable.single(), remote, index)
					localMangaRepository.findSavedMangaIndexedByTitle(remote, roots, space, files)
				}
				space == FavouriteSpace.NORMAL -> localMangaRepository.findSavedMangaIndexedByTitle(remote, roots)
				else -> localMangaRepository.findSavedMangaIndexedByTitle(remote, roots, space)
			} ?: return RefreshResult.CHECKED
		}
		val path = linked.file.canonicalPath
		if (index != null && !localMangaRepository.acceptsDownload(remote, space, linked.file)) return RefreshResult.SKIPPED
		return PrivateFavouritesIsolation.withConditionalSearchVisibilityTransaction(database) { begin ->
			if (index != null) {
				val other = if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
				if (downloadDestinationStore.effectiveRoot(space) != readable.single() ||
					!favouritesRepository.isFavorite(id, space) || favouritesRepository.isFavorite(id, other) != shared
				) return@withConditionalSearchVisibilityTransaction RefreshResult.SKIPPED
			}
			val dao = database.getFavouriteDownloadIndexDao()
			if (dao.findEntry(space.dbValue, id) != null) return@withConditionalSearchVisibilityTransaction RefreshResult.CHECKED
			if (!canPublish()) return@withConditionalSearchVisibilityTransaction RefreshResult.SKIPPED
			begin()
			dao.upsert(listOf(FavouriteDownloadIndexEntity(id, space.dbValue, path)))
			RefreshResult.UPDATED
		}.also { result ->
			if (result == RefreshResult.UPDATED) localStorageChanges.emit(linked.copy(file = linked.file.canonicalFile))
		}
	}

	private fun Manga.hasLegacyTitleCandidate(keys: Set<String>): Boolean =
		title.legacyTitleKey() in keys || altTitles.any { it.legacyTitleKey() in keys }

	private fun String.legacyTitleKey(): String =
		trim().lowercase().replace(WHITESPACE, " ")

	private companion object {
		const val PREFS_NAME = "legacy_favourite_download_reconcile"
		// v3 intentionally reruns the one-shot repair for installations where the earlier v2 pass
		// completed before the final indexed title/chapter-evidence compatibility path was available.
		const val KEY_COMPLETE = "v3_all_spaces_complete"
		val WHITESPACE = Regex("\\s+")
	}
}
