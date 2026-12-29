package org.koitharu.kotatsu.local.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.model.asLocalEpubCollection
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.util.AlphanumComparator
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.favourites.domain.FavouriteShelfFilter
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Backing store for the system "Lokal" favourites category.
 *
 * When the active Normal or Private destination contains a direct `local`/`lokal` folder, that
 * folder is authoritative for that space. Normal therefore cannot accidentally show a Private
 * destination's Local files, and changing a destination changes the virtual Lokal shelf without
 * moving or deleting any files.
 *
 * For backward compatibility, Normal keeps the legacy configured-root scan only when its active
 * destination is readable but has no Local folder. Private keeps the previous membership-based
 * Local projection in that same no-folder case. An unavailable active destination never falls back
 * to another storage root, so an ejected SD card cannot expose the other space's Local library.
 * EPUB folders are supported as novel content on this shelf (the parser builds a novel from
 * them); folders that fail to parse are counted per space and surfaced by the Local shelf UI
 * instead of vanishing silently.
 */
@Singleton
class LocalFavouritesRepository @Inject constructor(
	private val storageManager: LocalStorageManager,
	private val favouritesRepository: FavouritesRepository,
	private val downloadDestinationStore: DownloadDestinationStore,
	private val localMangaIndex: LocalMangaIndex,
	private val localMangaRepository: LocalMangaRepository,
) {

	private val mutex = Mutex()
	private val rawItems = FavouriteSpace.entries.associateWith { MutableStateFlow<List<LocalShelfEntry>>(emptyList()) }

	/**
	 * Count of folders skipped by the last full refresh of each space because they could not be
	 * parsed. Count only: folder names/paths are never published, so nothing about one space's
	 * files can leak into the other space through this signal.
	 */
	private val skippedFolderCounts = FavouriteSpace.entries.associateWith { MutableStateFlow(0) }

	fun skippedFolderCount(space: FavouriteSpace): StateFlow<Int> = skippedFolderCounts.getValue(space)
	private val snapshotInitializedSpaces = HashSet<FavouriteSpace>()
	private val initializedSpaces = HashSet<FavouriteSpace>()

	fun items(space: FavouriteSpace): Flow<List<Manga>> =
		shelfEntries(space).map { entries -> entries.map { it.manga } }

	internal fun shelfEntries(space: FavouriteSpace): Flow<List<LocalShelfEntry>> {
		val raw = rawItems.getValue(space)
		if (space == FavouriteSpace.PRIVATE) return raw
		return combine(
			raw,
			favouritesRepository.observeFavouritesChanges(FavouriteSpace.PRIVATE),
			favouritesRepository.observeFavouritesChanges(FavouriteSpace.NORMAL),
		) { localManga, _, _ ->
			if (localManga.isEmpty()) return@combine localManga
			val privateIds = favouritesRepository.getMemberships(FavouriteSpace.PRIVATE)
				.mapTo(HashSet()) { it.mangaId }
			if (privateIds.isEmpty()) return@combine localManga
			val normalIds = favouritesRepository.getMemberships(FavouriteSpace.NORMAL)
				.mapTo(HashSet()) { it.mangaId }
			localManga.filterNot { entry -> entry.manga.id in privateIds && entry.manga.id !in normalIds }
		}.distinctUntilChanged()
	}

	/**
	 * Cold-start fast path used by the ordinary Favourites container. It reads only durable Room state
	 * and never scans/parses filesystem folders. Full legacy/filesystem discovery remains available when
	 * the user actually opens the Local shelf or explicitly refreshes it.
	 */
	suspend fun ensureSnapshotInitialized(space: FavouriteSpace) = mutex.withLock {
		if (space !in snapshotInitializedSpaces) {
			publishPersistedSnapshotLocked(space)
			snapshotInitializedSpaces += space
		}
	}

	suspend fun ensureInitialized(space: FavouriteSpace) = mutex.withLock {
		if (space !in initializedSpaces) refreshLocked(space)
	}

	suspend fun refresh(space: FavouriteSpace) = mutex.withLock {
		refreshLocked(space)
	}

	private suspend fun publishPersistedSnapshotLocked(space: FavouriteSpace) {
		val snapshot = if (space == FavouriteSpace.PRIVATE) {
			// Private must never inherit arbitrary Local files from Normal/shared roots during a cold-start
			// approximation. Its historical membership projection is already durable and space-scoped.
			favouritesRepository.getAllManga(FavouriteSpace.PRIVATE)
				.filter { manga -> manga.source.isLocal }
				.map { LocalShelfEntry(it) }
		} else {
			// Normal's persisted Local index is a stale-while-revalidate snapshot. Do not stat/prune paths
			// here; stale entries are repaired only by the explicit Local shelf refresh/maintenance path.
			// A dedicated Private-only root must never leak into Normal just because local_index is global.
			val boundary = downloadDestinationStore.indexBoundary(space)
			localMangaIndex.getPersistedSnapshot()
				.asSequence()
				.filter { local ->
					val manga = local.manga
					if (!manga.source.isLocal || !local.file.isInsideLocalFolderPath()) {
						return@filter false
					}
					val path = local.file.absoluteFile.normalize().path
					boundary.outsideBoth(path) || boundary.allows(path, owned = true)
				}
				.map { it.toShelfEntry() }
				.toList()
		}
		publish(space, snapshot)
	}

	private suspend fun refreshLocked(space: FavouriteSpace) {
		val activeDestination = downloadDestinationStore.effectiveRoot(space)
		val destinationReadable = activeDestination?.let { root -> root.isDirectory && root.canRead() } == true
		val destinationLocalRoots = if (destinationReadable) downloadDestinationStore.localRoots(space) else emptyList()

		if (activeDestination != null && !destinationReadable) {
			// Keep the last good projection while removable storage is unavailable. On a cold start the
			// list stays empty instead of scanning another root and crossing the Normal/Private boundary.
			initializedSpaces += space
			snapshotInitializedSpaces += space
			return
		}

		if (destinationLocalRoots.isEmpty() && space == FavouriteSpace.PRIVATE) {
			// Preserve the old Private Local shelf until the active destination contains local/lokal.
			// Once such a folder exists, the filesystem becomes authoritative for this space.
			val fallback = favouritesRepository.getAllManga(FavouriteSpace.PRIVATE)
				.filter { manga -> manga.source.isLocal }
			val restored = withContext(Dispatchers.IO) {
				fallback.map { manga ->
					val epub = !manga.isNovelContent && runCatchingCancellable {
						localMangaRepository.hasLocalEpubChildren(manga, space)
					}.getOrDefault(false)
					if (epub) LocalShelfEntry(manga.asLocalEpubCollection(), isNovel = true) else LocalShelfEntry(manga)
				}
			}
			publish(space, restored)
			initializedSpaces += space
			snapshotInitializedSpaces += space
			return
		}

		val scanRoots = if (destinationLocalRoots.isNotEmpty()) {
			destinationLocalRoots
		} else {
			// Legacy Normal behaviour for users who keep Local manga in separately configured roots.
			storageManager.getReadableDirs()
		}
		val mangaFolders = runInterruptible(Dispatchers.IO) {
			val boundary = downloadDestinationStore.physicalBoundary(space)
			findMangaFolders(scanRoots).filter {
				boundary?.allowsFile(it, owned = true, allowUnmanaged = space == FavouriteSpace.NORMAL) == true
			}.sortedWith(compareBy(AlphanumComparator()) { it.name })
		}
		if (mangaFolders.isEmpty()) {
			skippedFolderCounts.getValue(space).value = 0
			publish(space, emptyList())
			initializedSpaces += space
			snapshotInitializedSpaces += space
			return
		}

		val parsed = ArrayList<LocalShelfEntry>(mangaFolders.size)
		val publishProgressively = rawItems.getValue(space).value.isEmpty()
		val dispatcher = Dispatchers.IO.limitedParallelism(LOCAL_PARSE_PARALLELISM)
		var skipped = 0
		coroutineScope {
			val folders = Channel<File>(LOCAL_PARSE_QUEUE_CAPACITY)
			val results = Channel<LocalShelfEntry?>(LOCAL_PARSE_QUEUE_CAPACITY)
			val workers = List(LOCAL_PARSE_PARALLELISM) {
				launch(dispatcher) {
					for (folder in folders) {
						val manga = runCatchingCancellable {
							LocalMangaParser.getOrNull(folder)?.getManga(withDetails = false)?.toShelfEntry()
						}.onFailure {
							it.printStackTraceDebug()
						}.getOrNull()
						results.send(manga)
					}
				}
			}
			launch {
				try {
					for (folder in mangaFolders) folders.send(folder)
				} finally {
					folders.close()
				}
			}
			launch {
				workers.joinAll()
				results.close()
			}

			var nextPublishSize = 1
			for (manga in results) {
				if (manga == null) skipped++
				manga?.let(parsed::add)
				if (publishProgressively && parsed.size >= nextPublishSize) {
					publish(space, parsed)
					nextPublishSize = if (nextPublishSize == 1) {
						LOCAL_FIRST_PROGRESS_WINDOW
					} else {
						nextPublishSize + LOCAL_PROGRESS_WINDOW
					}
				}
			}
		}
		skippedFolderCounts.getValue(space).value = skipped
		publish(space, parsed)
		initializedSpaces += space
		snapshotInitializedSpaces += space
	}

	private fun publish(space: FavouriteSpace, items: List<LocalShelfEntry>) {
		rawItems.getValue(space).value = items
			.distinctBy { it.manga.url }
			.sortedWith(compareBy(AlphanumComparator()) { it.manga.title })
	}

	private fun findMangaFolders(roots: List<File>): List<File> {
		val result = LinkedHashMap<String, File>()
		for (root in roots) {
			val localRoots = ArrayList<File>()
			if (root.isDirectory && root.name.isLocalFolderName()) {
				localRoots += root
			}
			root.listFiles()?.filterTo(localRoots) {
				it.isDirectory && it.name.isLocalFolderName()
			}

			for (localRoot in localRoots) {
				localRoot.listFiles()?.forEach { mangaFolder ->
					if (
						mangaFolder.isDirectory &&
						!mangaFolder.isHidden &&
						mangaFolder.hasSupportedMangaChapters()
					) {
						result.putIfAbsent(mangaFolder.absolutePath, mangaFolder)
					}
				}
			}
		}
		return result.values.toList()
	}



	private fun File.isInsideLocalFolderPath(): Boolean =
		generateSequence(parentFile) { it.parentFile }.any { it.name.isLocalFolderName() }

	private fun String.isLocalFolderName(): Boolean =
		equals(LOCAL_FOLDER_NAME, ignoreCase = true) || equals(LOCAL_FOLDER_NAME_ID, ignoreCase = true)

	private fun File.hasSupportedMangaChapters(): Boolean {
		var hasSupportedChapter = false
		for (file in listFiles().orEmpty()) {
			if (!file.isFile) continue
			when {
				file.extension.equals("epub", ignoreCase = true) -> hasSupportedChapter = true
				file.extension.equals("cbz", ignoreCase = true) ||
					file.extension.equals("zip", ignoreCase = true) ||
					file.extension.equals("pdf", ignoreCase = true) -> hasSupportedChapter = true
			}
		}
		return hasSupportedChapter
	}

	private companion object {
		const val LOCAL_FOLDER_NAME = "local"
		const val LOCAL_FOLDER_NAME_ID = "lokal"
		const val LOCAL_PARSE_PARALLELISM = 4
		const val LOCAL_PARSE_QUEUE_CAPACITY = LOCAL_PARSE_PARALLELISM * 2
		const val LOCAL_FIRST_PROGRESS_WINDOW = 32
		const val LOCAL_PROGRESS_WINDOW = 64
	}
}

/** Keep the parser's decision even when a lightweight directory row has no chapters or extension. */
internal data class LocalShelfEntry(val manga: Manga, val isNovel: Boolean = manga.isNovelContent)

internal fun LocalManga.toShelfEntry() = LocalShelfEntry(manga, isEpubCollection || manga.isNovelContent)

internal fun List<LocalShelfEntry>.visibleLocalItems(filter: FavouriteShelfFilter, hideNsfw: Boolean): List<Manga> =
	filter.filterLocal(this) { it.isNovel }.mapNotNull { entry ->
		entry.manga.takeUnless { hideNsfw && it.isNsfw() }
	}
