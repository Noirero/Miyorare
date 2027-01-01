package org.koitharu.kotatsu.download.domain.maintenance

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.download.ui.worker.DownloadTask
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import org.koitharu.kotatsu.favourites.data.ExhentaiPresenceEntity
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.VERIFIED_DOWNLOAD
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.ExhentaiDownloadedCopy
import org.koitharu.kotatsu.local.data.LocalDownloadScanner
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.hasChapterArtifacts
import org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily
import org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.index.LocalMangaIndexEntity
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.data.output.MaintenanceDirectoryIndex
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sources.compat.StoredSourceIdentity
import org.koitharu.kotatsu.sources.compat.VerifiedSourceAliases
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import javax.inject.Inject
import javax.inject.Singleton

/** Explicit maintenance boundary. No filesystem scans are added to list rendering or badge paths. */
@Singleton
class DownloadMaintenanceUseCase @Inject constructor(
	@ApplicationContext private val context: Context,
	private val workScheduler: DownloadWorker.Scheduler,
	private val storage: LocalStorageManager,
	private val destinations: DownloadDestinationStore,
	private val database: MangaDatabase,
	private val data: MangaDataRepository,
	private val repositories: MangaRepository.Factory,
	private val favourites: FavouritesRepository,
	private val localIndex: LocalMangaIndex,
	private val localRepository: LocalMangaRepository,
	private val mangaLock: MangaLock,
	@LocalStorageChanges private val changes: MutableSharedFlow<LocalManga?>,
) {
	private val mutex = Mutex()
	private val mutableState = MutableStateFlow(DownloadMaintenanceState())
	val state = mutableState.asStateFlow()

	/**
	 * Concurrent plain triggers share the same observable run. A run carrying
	 * backup hints instead waits for the current run to finish, so restore
	 * hints are never silently dropped. Cancellation leaves atomic commits intact.
	 */
	suspend fun run(hints: List<DownloadPathHint> = emptyList()) {
		if (hints.isEmpty()) {
			if (!mutex.tryLock()) return
		} else {
			mutex.lock()
		}
		val items = ArrayList<DownloadMaintenanceItem>()
		var unaccountedBytes = 0L
		var sweptStagingFiles = 0
		mutableState.value = DownloadMaintenanceState(running = true)
		try {
			withContext(Dispatchers.IO) {
				phase(DownloadMaintenancePhase.SCANNING)
				val rootsBySpace = FavouriteSpace.entries.associateWith { destinations.readableRoots(it) }
				val configured = storage.scanRoots()
				val locations = MaintenanceLocations { location ->
					// Unresolvable paths and individual index entries may carry Private titles.
					val hide = location !in configured || runCatching {
						rootsBySpace.getValue(FavouriteSpace.PRIVATE).any { location.inside(it) }
					}.getOrDefault(true)
					items += DownloadMaintenanceItem(location.path, DownloadMaintenanceStatus.UNAVAILABLE_STORAGE,
						DownloadMaintenanceReason.STORAGE_UNAVAILABLE, isPrivate = hide)
				}
				val scanned = locations.discover(configured)
				val destinationsByPath = rootsBySpace.mapValues { (_, values) ->
					values.mapNotNull { root -> locations.read(root) { root.canonicalFile } }
				}
				val privateRoots = destinationsByPath.getValue(FavouriteSpace.PRIVATE)
				val privateUnknown = privateRoots.size != rootsBySpace.getValue(FavouriteSpace.PRIVATE).size
				val files = scanned.values.toList()
				mutableState.value = mutableState.value.copy(total = scanned.size)
				phase(DownloadMaintenancePhase.IDENTIFYING)
				val memberships = FavouriteSpace.entries.associateWith { space -> favourites.getMemberships(space).mapTo(HashSet()) { it.mangaId } }
				val candidates = database.getMangaDao().findDownloadMaintenanceCandidates().map { it.toManga() }
				val byId = candidates.associateBy { it.id }
				val knownPaths = HashMap<String, MutableSet<Long>>()
				// This snapshot only classifies report rows. Verify and repair recheck live owners.
				val ownersByPath = HashMap<String, MutableSet<Int>>()
				suspend fun remember(id: Long, path: String, owner: Int? = null) {
					val file = File(path)
					val canonical = locations.read(file) { file.canonicalPath } ?: return
					knownPaths.getOrPut(canonical) { LinkedHashSet() }.add(id)
					if (owner != null) ownersByPath.getOrPut(canonical) { HashSet() }.add(owner)
				}
				localIndex.getDownloadAliasPaths(byId.keys).forEach { (id, path) -> remember(id, path) }
				val indexed = database.getLocalMangaIndexDao().findAllEntries().filter { it.mangaId in byId }
				indexed.forEach { remember(it.mangaId, it.path) }
				val owners = FavouriteSpace.entries.flatMap { database.getFavouriteDownloadIndexDao().findEntries(it.dbValue) }
				owners.forEach { remember(it.mangaId, it.path, it.space) }
				// These are canonical path candidates, never source identity inferred from a similar name.
				val expected = HashMap<String, MutableList<Manga>>()
				val directoryCache = MaintenanceDirectoryIndex()
				for (root in locations.roots) locations.read(root) {
					for (manga in candidates) {
						currentCoroutineContext().ensureActive()
						for (file in LocalMangaOutput.maintenanceCandidates(root, manga, directoryCache)) {
							expected.getOrPut(file.canonicalPath) { ArrayList() }.add(manga)
						}
					}
				}
				// Sweep stale staging litter and age out the resume cache. Downloads that are
				// still active or paused are never touched. If active work cannot be read,
				// both deletion paths are skipped (fail-closed); staging is only inventoried
				// for the unaccounted-bytes report.
				val destinationRoots = destinationsByPath.values.flatten().distinct()
					.filter { it in locations.roots && it !in locations.unavailable }
				val downloadAreas = destinationRoots.map { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME) }
				val activeTasks = if (locations.unavailable.isEmpty()) try {
					activeDownloadTasks()
				} catch (_: CancellationException) {
					currentCoroutineContext().ensureActive()
					null
				} else null
				val nowMs = System.currentTimeMillis()
				val scanContext = currentCoroutineContext()
				val stagingFailure: (File) -> Unit = { location ->
					scanContext.ensureActive()
					locations.failed(location)
				}
				val sweep = if (activeTasks == null) {
					DownloadStagingSweep.sweep(
						containers = files,
						destinationRoots = destinationRoots,
						downloadAreas = downloadAreas,
						protectedContainerPaths = emptySet(),
						protectedSourcePaths = emptySet(),
						nowMs = nowMs,
						deleteStale = false,
						onUnavailable = stagingFailure,
					)
				} else {
					val activeIds = activeTasks.mapTo(HashSet()) { it.mangaId }
					val protectedContainerPaths = HashSet<String>()
					knownPaths.forEach { (path, ids) -> if (ids.any { it in activeIds }) protectedContainerPaths += path }
					expected.forEach { (path, mangas) -> if (mangas.any { it.id in activeIds }) protectedContainerPaths += path }
					val protectedSourcePaths = HashSet<String>()
					for (task in activeTasks) {
						val manga = byId[task.mangaId] ?: continue
						val taskRoots = task.destination?.let { listOf(it) } ?: rootsBySpace[task.favouriteSpace].orEmpty()
						for (root in taskRoots) locations.read(root) {
							val expectedPaths = LocalMangaOutput.expectedDownloadContainerPaths(root, manga)
							expectedPaths.forEach { protectedContainerPaths += it.canonicalPath }
							if (ExhentaiDownloadedCopy.isOfficial(manga)) {
								expectedPaths.mapNotNullTo(protectedSourcePaths) { it.parentFile?.canonicalPath }
							}
						}
					}
					DownloadStagingSweep.sweep(
						containers = files,
						destinationRoots = destinationRoots,
						downloadAreas = downloadAreas,
						protectedContainerPaths = protectedContainerPaths,
						protectedSourcePaths = protectedSourcePaths,
						nowMs = nowMs,
						deleteStale = locations.unavailable.isEmpty(),
						onUnavailable = stagingFailure,
					)
				}
				sweptStagingFiles = sweep.sweptFiles
				unaccountedBytes += sweep.remainingStaleStagingBytes
				if (locations.unavailable.isEmpty()) locations.read(context.cacheDir) {
					DownloadStagingSweep.pruneResumeCacheIfActiveKnown(
						context.cacheDir,
						activeTasks?.mapTo(HashSet()) { it.mangaId },
						nowMs,
					)
				}
				// Backup path hints are candidates only: the folder must exist inside
				// a readable root, and verify() must prove identity exactly as for a
				// discovered folder. A hint is never durable identity (knownPaths).
				for (hint in hints) {
					val manga = byId[hint.mangaId] ?: continue
					if (destinations.physicalBoundary(hint.space)?.allowsFile(hint.file) != true) continue
					locations.read(hint.file) {
						val file = hint.file.canonicalFile
						if (!file.exists() || locations.roots.none { it !in locations.unavailable && file.inside(it) }) return@read
						scanned.putIfAbsent(file.path, file)
						expected.getOrPut(file.path) { ArrayList() }.add(manga)
					}
				}
				val duplicatePaths = expected.flatMap { (path, mangas) -> mangas.map { it.id to path } }
					.groupBy({ it.first }, { it.second }).mapValues { it.value.distinct() }.filterValues { it.size > 1 }
				val emptyContainers = HashSet<String>()
				var verificationComplete = true
				mutableState.value = mutableState.value.copy(total = scanned.size)
				for ((position, entry) in scanned.entries.withIndex()) {
					currentCoroutineContext().ensureActive()
					phase(DownloadMaintenancePhase.VERIFYING)
					val (path, file) = entry
					val pathIds = expected[path].orEmpty().map { it.id } + knownPaths[path].orEmpty()
					val pathOwners = ownersByPath[path].orEmpty()
					val provenNormal = FavouriteSpace.NORMAL.dbValue in pathOwners
					val isPrivate = privateUnknown || FavouriteSpace.PRIVATE.dbValue in pathOwners || pathIds.any {
						it in memberships.getValue(FavouriteSpace.PRIVATE) && it !in memberships.getValue(FavouriteSpace.NORMAL)
					} || (!provenNormal && privateRoots.any { path == it.path || path.startsWith(it.path.trimEnd('/') + "/") })
					val result = try {
						if (file.canonicalPath != path) {
							DownloadMaintenanceItem(path, DownloadMaintenanceStatus.UNRESOLVED, DownloadMaintenanceReason.STORAGE_CHANGED)
						} else verify(file, byId, knownPaths[path].orEmpty(), expected[path].orEmpty().distinctBy { it.id }, duplicatePaths, memberships, rootsBySpace)
					} catch (error: Exception) {
						currentCoroutineContext().ensureActive()
						error.printStackTraceDebug()
						DownloadMaintenanceItem(path, DownloadMaintenanceStatus.FAILED, DownloadMaintenanceReason.IO_ERROR)
					}
					if (result.status == DownloadMaintenanceStatus.FAILED ||
						result.reason == DownloadMaintenanceReason.STORAGE_UNAVAILABLE ||
						result.reason == DownloadMaintenanceReason.STORAGE_CHANGED) verificationComplete = false
					// Conflicting receipts prevent repair, but can also outlive the last chapter.
					if ((result.reason == DownloadMaintenanceReason.UNSUPPORTED_ARTIFACT ||
						result.reason == DownloadMaintenanceReason.OWNERSHIP_UNKNOWN && pathOwners.isNotEmpty()) &&
						locations.read(file) { file.isDirectory && !hasChapterArtifacts(file) } == true) emptyContainers += path
					items += result.copy(isPrivate = isPrivate)
					unaccountedBytes += locations.read(file) {
						DownloadStagingSweep.unaccountedBytesOf(file, result.status, downloadAreas, sweep.remainingStaleStagingPaths)
					} ?: 0L
					mutableState.value = mutableState.value.copy(scanned = position + 1)
				}
				phase(DownloadMaintenancePhase.FINALIZING)
				if (locations.unavailable.isEmpty() && verificationComplete && activeTasks != null &&
					rootsBySpace.all { (space, roots) -> roots == destinations.readableRoots(space) }) {
					reconcileMissingDownloads(scanned.keys, destinationRoots, emptyContainers,
						activeTasks.mapTo(HashSet()) { it.mangaId }, owners, indexed)
				}
				// A completed scan must invalidate cards even when no verified artifact changed.
				// The event is also used by the existing Favorites index-backed refresh pipeline.
				changes.emit(null)
			}
		} catch (cancelled: CancellationException) {
			items += DownloadMaintenanceItem("", DownloadMaintenanceStatus.UNRESOLVED, DownloadMaintenanceReason.CANCELLED)
			throw cancelled
		} catch (error: Exception) {
			error.printStackTraceDebug()
			items += DownloadMaintenanceItem("", DownloadMaintenanceStatus.FAILED, DownloadMaintenanceReason.IO_ERROR)
		} finally {
			mutableState.value = mutableState.value.copy(running = false, phase = DownloadMaintenancePhase.COMPLETED, result = DownloadMaintenanceResult(items.toList(), unaccountedBytes, sweptStagingFiles))
			mutex.unlock()
		}
	}

	/** Remove only entries whose physical container is confirmed absent in a fully readable destination. */
	private suspend fun reconcileMissingDownloads(
		scannedPaths: Set<String>,
		roots: List<File>,
		emptyContainers: Set<String>,
		activeIds: Set<Long>,
		owners: List<FavouriteDownloadIndexEntity>,
		indexed: List<LocalMangaIndexEntity>,
	) {
		val localDao = database.getLocalMangaIndexDao()
		val ownerDao = database.getFavouriteDownloadIndexDao()
		val presence = database.getExhentaiPresenceDao()
		val areas = roots.map { File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME).path + File.separator }
		fun missing(id: Long, path: String) = id !in activeIds && (path !in scannedPaths || path in emptyContainers) &&
			areas.any { path.startsWith(it) } &&
			DownloadMaintenanceAbsence.isConfirmedMissing(path, scannedPaths, roots, emptyContainers)

		val copies = (FavouriteSpace.entries.map { it.dbValue } + VERIFIED_DOWNLOAD).flatMap { presence.findForSpace(it) }
		val staleLocal = indexed.filter { missing(it.mangaId, it.path) }
		val staleOwners = owners.filter { missing(it.mangaId, it.path) }
		val staleCopies = copies.filter { missing(it.mangaId, it.path) }
		val affected = staleLocal.map { it.mangaId } + staleOwners.map { it.mangaId } + staleCopies.map { it.mangaId }
		if (affected.isEmpty()) return
		// A worker may have published at the same path since discovery. Check again under its
		// lock, and compare the stored path in SQL so a replacement elsewhere always survives.
		mangaLock.withIds(affected) {
			PrivateFavouritesIsolation.withSearchVisibilityTransaction(database) {
				for (row in staleLocal) if (missing(row.mangaId, row.path)) localDao.deleteIfPath(row.mangaId, row.path)
				for (row in staleOwners) if (missing(row.mangaId, row.path)) ownerDao.deleteIfPath(row.space, row.mangaId, row.path)
				for (row in staleCopies) if (missing(row.mangaId, row.path)) presence.deleteIfPath(row.space, row.mangaId, row.path)
			}
		}
	}

	private suspend fun verify(
		file: File,
		byId: Map<Long, Manga>,
		knownIds: Set<Long>,
		expected: List<Manga>,
		duplicatePaths: Map<Long, List<String>>,
		memberships: Map<FavouriteSpace, Set<Long>>,
		rootsBySpace: Map<FavouriteSpace, List<File>>,
	): DownloadMaintenanceItem {
		fun item(status: DownloadMaintenanceStatus, reason: DownloadMaintenanceReason, recognized: Int = 0, total: Int = 0) =
			DownloadMaintenanceItem(file.canonicalPath, status, reason, recognized, total)
		if (!file.canRead()) return item(DownloadMaintenanceStatus.UNAVAILABLE_STORAGE, DownloadMaintenanceReason.STORAGE_UNAVAILABLE)
		val owners = database.getFavouriteDownloadIndexDao().findEntriesByPath(file.canonicalPath)
		if (owners.map { it.space }.distinct().size > 1 || owners.any {
				destinations.physicalBoundary(FavouriteSpace.fromDb(it.space))?.allowsFile(file, owned = true) != true
			}) return item(DownloadMaintenanceStatus.AMBIGUOUS, DownloadMaintenanceReason.OWNERSHIP_UNKNOWN)
		// A title folder can hold multiple ExHentai galleries. Do not synthesize one owner,
		// alias, or rewritten index for the whole directory.
		if (file.isDirectory && (expected.any(ExhentaiDownloadedCopy::isOfficial) ||
				knownIds.mapNotNull(byId::get).any(ExhentaiDownloadedCopy::isOfficial) ||
				file.listFiles()?.any { ExhentaiChapterOwnership.inspect(it) is ExhentaiChapterOwnership.Evidence.Owned } == true)) {
			return item(DownloadMaintenanceStatus.NO_CHANGE_REQUIRED, DownloadMaintenanceReason.OWNERSHIP_UNKNOWN)
		}
		// A scoped archive is published with its own gallery/space receipt. The generic
		// repair path must not reassign it from favourites membership or a stale title index.
		if ((ExhentaiChapterOwnership.inspect(file) as? ExhentaiChapterOwnership.Evidence.Owned)?.receipt != null) {
			return item(DownloadMaintenanceStatus.NO_CHANGE_REQUIRED, DownloadMaintenanceReason.VERIFIED)
		}
		val initialSnapshot = if (file.isDirectory) snapshot(file) else emptyList()
		var incomplete = false
		val parser = LocalMangaParser.getOrNull(file, incomplete = { incomplete = true })
		if (incomplete) return item(DownloadMaintenanceStatus.UNAVAILABLE_STORAGE, DownloadMaintenanceReason.STORAGE_UNAVAILABLE)
		if (parser == null) {
			return item(DownloadMaintenanceStatus.NO_CHANGE_REQUIRED, DownloadMaintenanceReason.UNSUPPORTED_ARTIFACT)
		}
		val indexFile = File(file, LocalMangaOutput.ENTRY_NAME_INDEX)
		if (file.isDirectory && indexFile.exists() && indexFile.canonicalFile.parentFile != file.canonicalFile) {
			return item(DownloadMaintenanceStatus.AMBIGUOUS, DownloadMaintenanceReason.IDENTITY_UNKNOWN)
		}
		if (file.isDirectory && indexFile.isFile && initialSnapshot.none { LocalDownloadScanner.isSupportedArtifact(File(it.first)) } &&
			!hasChapterArtifacts(file)) return item(DownloadMaintenanceStatus.UNRESOLVED, DownloadMaintenanceReason.UNSUPPORTED_ARTIFACT)
		val oldText = if (file.isDirectory && indexFile.isFile) indexFile.readText() else null
		val old = oldText?.let { runCatching { MangaIndex(it) }.getOrNull() }
		val storedInfo = old?.getMangaInfo() ?: runCatchingCancellable { parser.getMangaInfo() }.getOrNull()
			?: readEmbeddedNovelIdentity(file)
		val rawPhysical = LocalMangaParser(file, ignoreDirectoryIndex = true).getManga(withDetails = true)
		val physical = DownloadIndexRepair.restoreValidMappings(file, old, rawPhysical)
		if (physical.manga.chapters.isNullOrEmpty()) return item(DownloadMaintenanceStatus.UNRESOLVED, DownloadMaintenanceReason.UNSUPPORTED_ARTIFACT)
		val durable = knownIds.mapNotNull(byId::get).distinctBy { it.id }
		if (durable.size > 1) return item(DownloadMaintenanceStatus.AMBIGUOUS, DownloadMaintenanceReason.IDENTITY_UNKNOWN)
		var identity = durable.singleOrNull() ?: storedInfo?.takeUnless { it.isLocal } ?: byId[physical.manga.id]
		if (identity != null && storedInfo != null && !sameSource(identity.source.name, storedInfo.source.name)) {
			return item(DownloadMaintenanceStatus.AMBIGUOUS, DownloadMaintenanceReason.SOURCE_MISMATCH)
		}
		if (identity == null) {
			val matching = expected.filter { candidate ->
				val remote = data.findMangaById(candidate.id, withChapters = true) ?: candidate
				val linked = localRepository.linkDownloadedChapters(remote, physical)
				linked.manga.chapters.orEmpty().any { local -> remote.chapters.orEmpty().any { it.id == local.id } }
			}
			if (matching.size > 1) return item(DownloadMaintenanceStatus.AMBIGUOUS, DownloadMaintenanceReason.IDENTITY_UNKNOWN)
			identity = matching.singleOrNull()
		}
		if (identity == null) return item(
			if (expected.isEmpty() && oldText == null) DownloadMaintenanceStatus.NO_CHANGE_REQUIRED else DownloadMaintenanceStatus.UNRESOLVED,
			if (expected.isEmpty() && oldText == null) DownloadMaintenanceReason.LOCAL_CONTENT else if (oldText != null) DownloadMaintenanceReason.CORRUPT_INDEX else DownloadMaintenanceReason.IDENTITY_UNKNOWN,
		)
		val selected = identity
		val duplicates = duplicatePaths[selected.id].orEmpty()
		val ambiguous = duplicates.isNotEmpty() && knownIds.isEmpty() && storedInfo == null
		if (ambiguous && (oldText != null || duplicates.size != 2)) {
			return item(DownloadMaintenanceStatus.AMBIGUOUS, DownloadMaintenanceReason.DUPLICATE_CONTAINER)
		}
		return mangaLock.withLock(selected) {
			if (file.isDirectory && initialSnapshot != snapshot(file)) return@withLock item(DownloadMaintenanceStatus.UNRESOLVED, DownloadMaintenanceReason.STORAGE_CHANGED)
			val cached = data.findMangaById(selected.id, withChapters = true)?.takeIf { sameSource(it.source.name, selected.source.name) } ?: selected
			if (ambiguous) {
				// Different destinations can each have a copy. Never pick a winner for ownership,
				// aliasing or repair, and never fetch metadata to resolve this ambiguity.
				if (cached.chapters?.isNotEmpty() == true) {
					rememberReadCopy(cached, file, localRepository.linkDownloadedChapters(cached, physical), memberships, duplicates)
				}
				return@withLock item(DownloadMaintenanceStatus.AMBIGUOUS, DownloadMaintenanceReason.DUPLICATE_CONTAINER)
			}
			val metadata = DownloadMaintenanceMetadata.resolve(cached, storedInfo) { repositories.create(it.source).getDetails(it) }
			val remote = metadata.manga
			if (metadata.fetched) data.storeManga(remote, replaceExisting = true, detailsFetched = true)
			val linked = localRepository.linkDownloadedChapters(remote, physical)
			val remoteIds = remote.chapters.orEmpty().mapTo(HashSet()) { it.id }
			val recognized = linked.manga.chapters.orEmpty().count { it.id in remoteIds }
			if (recognized == 0 && storedInfo == null) return@withLock item(DownloadMaintenanceStatus.UNRESOLVED, metadata.failure ?: DownloadMaintenanceReason.PARTIAL_MATCH, 0, physical.manga.chapters.orEmpty().size)
			phase(DownloadMaintenancePhase.REPAIRING)
			var changed = false
			if (oldText != null && file.isDirectory) {
				val plan = DownloadIndexRepair.plan(file, oldText, remote, physical, linked)
				if (!plan.complete) return@withLock item(DownloadMaintenanceStatus.UNRESOLVED,
					if (old?.getMangaInfo() == null) DownloadMaintenanceReason.CORRUPT_INDEX else DownloadMaintenanceReason.PARTIAL_MATCH, plan.recognized, plan.total)
				if (plan.content != null) {
					// Guard external writers/storage changes between verification and atomic publication.
					if (indexFile.readText() != oldText || initialSnapshot != snapshot(file)) return@withLock item(DownloadMaintenanceStatus.UNRESOLVED, DownloadMaintenanceReason.STORAGE_CHANGED)
					currentCoroutineContext().ensureActive()
					val commitContext = currentCoroutineContext()
					DownloadIndexRepair.write(indexFile, plan.content) { commitContext.ensureActive() }
					changed = true
				}
			}
			phase(DownloadMaintenancePhase.REFRESHING)
			// Never replace remote Room metadata with Local metadata carrying the same id.
			val published = if (changed && oldText != null) LocalMangaParser(file).getManga(withDetails = true) else physical
			val previousPath = database.getLocalMangaIndexDao().findPath(published.manga.id)
			if (previousPath == null || previousPath == file.canonicalPath) {
				if (published.manga.id == remote.id || published.manga.id in byId) {
					if (published.manga.id == remote.id) data.storeManga(remote, replaceExisting = false)
					localIndex.rememberVerifiedPath(published.manga.id, file)
				} else localIndex.put(published.copy(file = file.canonicalFile))
				changed = changed || previousPath != file.canonicalPath
			}
			if (remote.id !in duplicatePaths) {
				val priorAlias = localIndex.getDownloadAliasPaths(listOf(remote.id))[remote.id]
				localRepository.rememberDownloadedIdentity(remote, published.copy(file = file.canonicalFile))
				changed = changed || (remote.id != published.manga.id && priorAlias != file.canonicalPath)
			}
			val ownership = repairOwnership(remote.id, file, memberships, rootsBySpace)
			if (!ownership.second && recognized > 0 && (storedInfo == null || storedInfo.id == remote.id)) {
				rememberReadCopy(remote, file, linked, memberships, emptyList())
			}
			changed = changed || ownership.first
			// Match DownloadWorker: publish the physical identity, not the temporary remote re-key.
			// Otherwise the incremental Local collector can replace an alias belonging to another copy.
			if (changed) changes.emit(published.copy(file = file.canonicalFile))
			when {
				recognized < physical.manga.chapters.orEmpty().size && oldText == null -> item(DownloadMaintenanceStatus.UNRESOLVED, DownloadMaintenanceReason.PARTIAL_MATCH, recognized, physical.manga.chapters.orEmpty().size)
				!ownership.second -> item(DownloadMaintenanceStatus.UNRESOLVED, DownloadMaintenanceReason.OWNERSHIP_UNKNOWN, recognized, physical.manga.chapters.orEmpty().size)
				else -> item(if (changed) DownloadMaintenanceStatus.REPAIRED else DownloadMaintenanceStatus.HEALTHY, DownloadMaintenanceReason.VERIFIED, recognized, physical.manga.chapters.orEmpty().size)
			}
		}
	}

	private suspend fun rememberReadCopy(
		remote: Manga,
		file: File,
		linked: LocalManga,
		memberships: Map<FavouriteSpace, Set<Long>>,
		duplicates: List<String>,
	) {
		if (remote.isLocal || EhentaiSourceFamily.supportsTitleMatchedDownloads(remote.source.name)) return
		val path = file.canonicalPath
		val ids = remote.chapters.orEmpty().mapTo(HashSet()) { it.id }
		for (space in FavouriteSpace.entries) {
			if (remote.id !in memberships.getValue(space)) continue
			val root = destinations.effectiveRoot(space)?.absoluteFile?.normalize() ?: continue
			val downloads = File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME)
			if (!file.inside(downloads)) continue
			if (duplicates.isNotEmpty()) {
				val other = FavouriteSpace.entries.single { it != space }
				val otherRoot = destinations.effectiveRoot(other) ?: continue
				val otherDownloads = File(otherRoot, LocalMangaOutput.DOWNLOADS_DIR_NAME)
				if (!DownloadMaintenancePresence.separateCopies(path, downloads, otherDownloads, duplicates)) continue
			}
			val boundary = destinations.physicalBoundary(space, forDownloads = true) ?: continue
			if (!boundary.allowsFile(file, owned = true)) continue
			val artifact = linked.manga.chapters.orEmpty().firstNotNullOfOrNull { chapter ->
				if (chapter.id in ids) DownloadIndexRepair.artifact(file, chapter) else null
			} ?: continue
			if (!artifact.isFile || !boundary.allowsFile(artifact, owned = true)) continue
			val presence = database.getExhentaiPresenceDao()
			database.withTransaction {
				if (root != destinations.effectiveRoot(space)?.absoluteFile?.normalize() ||
					!boundary.allowsFile(artifact, owned = true)) return@withTransaction
				if (path !in presence.findPaths(VERIFIED_DOWNLOAD, root.path, remote.id)) {
					presence.insertAll(listOf(ExhentaiPresenceEntity(VERIFIED_DOWNLOAD, remote.id, root.path, path)))
				}
			}
			return
		}
	}

	/** Per-chapter EPUBs already carry remote identity; a cold/offline cache needs no provider call. */
	private suspend fun readEmbeddedNovelIdentity(file: File): Manga? {
		if (!file.isDirectory) return null
		val epubs = file.listFiles { child -> child.isFile && child.extension.equals("epub", ignoreCase = true) }.orEmpty()
		if (epubs.isEmpty()) return null
		val snapshots = epubs.map { epub -> runCatchingCancellable { LocalMangaParser(epub).getMangaInfo() }.getOrNull() ?: return null }
		val first = snapshots.first()
		if (first.isLocal || snapshots.any { it.id != first.id || !sameSource(it.source.name, first.source.name) }) return null
		return first.copy(chapters = snapshots.flatMap { it.chapters.orEmpty() }.distinctBy { it.id })
	}

	private suspend fun repairOwnership(id: Long, file: File, membership: Map<FavouriteSpace, Set<Long>>, roots: Map<FavouriteSpace, List<File>>): Pair<Boolean, Boolean> = database.withTransaction {
		val dao = database.getFavouriteDownloadIndexDao()
		val existing = dao.findEntries(listOf(id))
		val path = file.canonicalPath
		val matchingRoots = roots.flatMap { (space, values) -> values.filter { file.inside(it) }.map { space to it.canonicalPath.length } }
		val deepestRoot = matchingRoots.maxOfOrNull { it.second }
		val pathSpaces = matchingRoots.filter { it.second == deepestRoot }.mapTo(HashSet()) { it.first }
		val plan = DownloadMaintenanceOwnership.resolve(pathSpaces, membership.filterValues { id in it }.keys,
			existing.filter { File(it.path).canonicalPath == path }.mapTo(HashSet()) { FavouriteSpace.fromDb(it.space) })
		val space = plan?.singleOrNull() ?: return@withTransaction false to false
		if (dao.findEntriesByPath(path).any { it.space != space.dbValue } ||
			destinations.physicalBoundary(space, forDownloads = true)?.allowsFile(file, owned = existing.any {
				it.space == space.dbValue && it.path == path
			}) != true) return@withTransaction false to false
		val previous = existing.firstOrNull { it.space == space.dbValue }
		if (previous != null) return@withTransaction false to (previous.path == path)
		dao.upsert(FavouriteDownloadIndexEntity(id, space.dbValue, path))
		true to true
	}

	private fun phase(phase: DownloadMaintenancePhase) { mutableState.value = mutableState.value.copy(phase = phase) }
	private fun snapshot(file: File): List<Triple<String, Long, Long>> = file.listFiles()?.map { Triple(it.name, it.length(), it.lastModified()) }?.sortedBy { it.first } ?: throw AccessDeniedException(file)


	/**
	 * Unfinished download tasks, or null when an active job cannot be identified.
	 * Null is fail-closed for every deletion path that depends on active work.
	 */
	private suspend fun activeDownloadTasks(): List<DownloadTask>? {
		val works = runCatchingCancellable { workScheduler.observeWorks().first() }.getOrNull() ?: return null
		val tasks = ArrayList<DownloadTask>()
		for (work in works) {
			if (work.state.isFinished) continue
			val task = workScheduler.getTask(work.id) ?: return null
			tasks += task
		}
		return tasks
	}

	internal companion object {
		fun sameSource(a: String, b: String): Boolean = a == b ||
			VerifiedSourceAliases.canonicalize(StoredSourceIdentity.direct(a)).canonicalId == VerifiedSourceAliases.canonicalize(StoredSourceIdentity.direct(b)).canonicalId
	}
}

internal object DownloadMaintenanceOwnership {
	fun resolve(pathSpaces: Set<FavouriteSpace>, membership: Set<FavouriteSpace>, existing: Set<FavouriteSpace>): Set<FavouriteSpace>? {
		if (pathSpaces.size == 1) return pathSpaces
		if (pathSpaces.isEmpty()) return existing.takeIf { it.isNotEmpty() }
		if (existing.size == 1) return existing
		return membership.takeIf { it.size == 1 }
	}
}

private fun File.inside(root: File): Boolean = canonicalPath == root.canonicalPath || canonicalPath.startsWith(root.canonicalPath.trimEnd(File.separatorChar) + File.separator)

internal object DownloadMaintenancePresence {
	fun separateCopies(path: String, downloads: File, other: File, duplicates: List<String>): Boolean {
		val here = downloads.canonicalPath + File.separator
		val there = other.canonicalPath + File.separator
		if (here.startsWith(there) || there.startsWith(here)) return false
		return path.startsWith(here) && path in duplicates && duplicates.singleOrNull { it != path }?.startsWith(there) == true
	}
}

/** A missing file is not evidence when its destination is unavailable. */
internal object DownloadMaintenanceAbsence {
	fun isConfirmedMissing(path: String, scannedPaths: Set<String>, roots: List<File>, emptyContainers: Set<String> = emptySet()): Boolean {
		val file = File(path)
		val canonical = file.canonicalPath
		if (canonical != file.absoluteFile.normalize().path) return false
		if (canonical in emptyContainers) {
			if (!file.isDirectory || file.list()?.any(DownloadStagingSweep::isStagingFile) != false ||
				hasChapterArtifacts(file)) return false
		} else if (canonical in scannedPaths || !Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS) ||
			!Files.notExists(File("$path.tmp").toPath(), LinkOption.NOFOLLOW_LINKS) ||
			!Files.notExists(File("$path.bak.tmp").toPath(), LinkOption.NOFOLLOW_LINKS)) return false
		val matching = roots.filter { root -> file.inside(root) }
		return matching.isNotEmpty() && matching.all { it.isDirectory && it.canRead() }
	}
}


/**
 * Stale staging-file sweep, resume-cache ageing, and unaccounted-bytes accounting for
 * download maintenance. Only staging files older than [STALE_STAGING_MS] are removed,
 * and staging belonging to active/paused downloads is skipped outright.
 */
internal object DownloadStagingSweep {

	const val STALE_STAGING_MS = 24L * 60L * 60L * 1_000L
	const val RESUME_CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1_000L
	private const val RESUME_CACHE_DIR = "download-resume"
	private val duplicateChapterName = Regex(""".+ \(\d+\)\.(cbz|zip|epub)$""", RegexOption.IGNORE_CASE)

	data class SweepResult(
		val sweptFiles: Int,
		/** Stale staging bytes left in a downloads tree; counted as unaccounted. */
		val remainingStaleStagingBytes: Long,
		val remainingStaleStagingPaths: Set<String>,
	)

	/**
	 * Collect staging from every location the download writers create it: inside a
	 * title folder, beside a single-file container in its source folder, in hidden
	 * title folders, in the novel tree, and in the legacy layouts under a
	 * destination root. Configured local-library folders outside the destination
	 * roots are never swept. [deleteStale] is false when active work is unknown.
	 */
	fun sweep(
		containers: List<File>,
		destinationRoots: List<File>,
		downloadAreas: List<File>,
		protectedContainerPaths: Set<String>,
		protectedSourcePaths: Set<String>,
		nowMs: Long,
		deleteStale: Boolean = true,
		onUnavailable: (File) -> Unit = {},
	): SweepResult {
		var complete = true
		fun inspect(location: File, block: () -> Unit) {
			try {
				block()
			} catch (error: Exception) {
				if (error !is java.io.IOException && error !is SecurityException && error !is java.util.concurrent.CancellationException &&
					error !is java.nio.file.DirectoryIteratorException) throw error
				complete = false
				onUnavailable(location)
			}
		}
		val staging = LinkedHashMap<String, File>()
		fun collect(file: File) {
			if (!isRegularStaging(file)) return
			if (destinationRoots.none { file.inside(it) }) return
			staging[file.absolutePath] = file
		}
		fun collectTree(root: File, maxDepth: Int) {
			if (!root.exists()) return
			root.walkTopDown().maxDepth(maxDepth)
				.onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
				.onFail { _, error -> throw error }.forEach(::collect)
		}
		for (root in destinationRoots) inspect(root) {
			collectTree(File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME), maxDepth = 4)
			for (child in root.listFiles() ?: throw AccessDeniedException(root)) {
				when {
					child.isFile -> collect(child)
					child.isDirectory && child.name == LocalMangaOutput.NOVEL_DIR_NAME -> collectTree(child, maxDepth = 3)
					child.isDirectory && child.name != LocalMangaOutput.DOWNLOADS_DIR_NAME &&
						!child.name.equals("local", ignoreCase = true) &&
						!child.name.equals("lokal", ignoreCase = true) -> collectTree(child, maxDepth = 2)
				}
			}
		}
		val listed = HashSet<File>()
		for (container in containers) inspect(container) {
			if (destinationRoots.none { container.inside(it) }) return@inspect
			val directory = if (container.isDirectory) container else container.parentFile ?: return@inspect
			if (listed.add(directory)) (directory.listFiles() ?: throw AccessDeniedException(directory)).forEach(::collect)
		}
		var swept = 0
		var remainingBytes = 0L
		val remainingPaths = HashSet<String>()
		for (file in staging.values) inspect(file) {
			if (!isRegularStaging(file)) return@inspect
			val stale = nowMs - file.lastModified() > STALE_STAGING_MS
			if (deleteStale && complete && stale && !isProtected(file, protectedContainerPaths, protectedSourcePaths) && file.delete()) {
				swept++
			} else if (stale && downloadAreas.any { file.inside(it) }) {
				// Stale staging is unaccounted wherever it remains in a downloads
				// tree, including an active container the sweep must not touch.
				// Fresh staging may still be written and is not counted.
				remainingBytes += file.length()
				remainingPaths += file.canonicalPath
			}
		}
		return SweepResult(swept, remainingBytes, remainingPaths)
	}

	private fun isProtected(file: File, protectedContainerPaths: Set<String>, protectedSourcePaths: Set<String>): Boolean {
		val parent = file.parentFile ?: return false
		val parentPath = parent.canonicalPath
		if (parentPath in protectedContainerPaths) return true
		val containerName = file.name.removeSuffix(".tmp").removeSuffix(".bak")
		if (File(parent, containerName).canonicalPath in protectedContainerPaths) return true
		return file.name.startsWith(".miyorare-exhentai-") && parentPath in protectedSourcePaths
	}

	// Never turn an alias with a staging suffix into permission to delete its target.
	fun isRegularStaging(file: File): Boolean = isStagingFile(file.name) &&
		java.nio.file.Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
		file.canonicalFile == file.absoluteFile

	fun isStagingFile(name: String): Boolean {
		val lower = name.lowercase()
		return lower.endsWith(".cbz.tmp") || lower.endsWith(".epub.tmp") || lower.endsWith(".bak.tmp")
	}

	/**
	 * Age out the resume cache only when active downloads are known. A null
	 * [activeMangaIds] means the active-work read failed, so nothing is pruned.
	 */
	fun pruneResumeCacheIfActiveKnown(cacheDir: File, activeMangaIds: Set<Long>?, nowMs: Long): Boolean {
		if (activeMangaIds == null) return false
		pruneResumeCache(cacheDir, activeMangaIds, nowMs)
		return true
	}

	/** Age out resume-cache files; directories of active downloads are left alone. */
	fun pruneResumeCache(cacheDir: File, activeMangaIds: Set<Long>, nowMs: Long) {
		val root = File(cacheDir, RESUME_CACHE_DIR)
		if (!root.isDirectory) return
		val cutoff = nowMs - RESUME_CACHE_TTL_MS
		root.listFiles()?.forEach { mangaDir ->
			if (mangaDir.name.toLongOrNull() in activeMangaIds) return@forEach
			mangaDir.walkBottomUp().forEach { file ->
				when {
					file.isFile && file.lastModified() < cutoff -> file.delete()
					file.isDirectory && file != root && file.list()?.isEmpty() == true -> file.delete()
				}
			}
		}
	}

	/**
	 * Bytes no recorded download accounts for inside a destination downloads
	 * tree: whole containers that could not be verified, plus duplicate-
	 * suffixed chapter files inside verified containers. Stale staging is
	 * accounted separately by [sweep] and excluded here, so no byte is counted
	 * twice. Containers outside the downloads trees (local/imported content)
	 * are not counted. Report only.
	 */
	fun unaccountedBytesOf(
		container: File,
		status: DownloadMaintenanceStatus,
		downloadAreas: List<File>,
		countedStagingPaths: Set<String>,
	): Long {
		if (downloadAreas.none { container.strictlyInside(it) }) return 0L
		return when (status) {
			DownloadMaintenanceStatus.UNRESOLVED,
			DownloadMaintenanceStatus.AMBIGUOUS,
			DownloadMaintenanceStatus.FAILED -> containerSize(container, countedStagingPaths)
			DownloadMaintenanceStatus.HEALTHY,
			DownloadMaintenanceStatus.REPAIRED,
			DownloadMaintenanceStatus.NO_CHANGE_REQUIRED -> duplicateChapterBytes(container)
			DownloadMaintenanceStatus.UNAVAILABLE_STORAGE -> 0L
		}
	}

	private fun duplicateChapterBytes(container: File): Long {
		if (!container.isDirectory) return 0L
		return container.listFiles()?.sumOf { child ->
			if (child.isFile && duplicateChapterName.matches(child.name)) child.length() else 0L
		} ?: 0L
	}

	private fun containerSize(container: File, excludedPaths: Set<String>): Long {
		if (container.canonicalPath in excludedPaths) return 0L
		if (container.isFile) return container.length()
		if (!container.isDirectory) return 0L
		return container.walkTopDown().sumOf { file ->
			if (file.isFile && file.canonicalPath !in excludedPaths) file.length() else 0L
		}
	}

	private fun File.strictlyInside(root: File): Boolean =
		canonicalPath.startsWith(root.canonicalPath.trimEnd(File.separatorChar) + File.separator)
}

/** A download container location carried by a backup, resolved against current roots. */
data class DownloadPathHint(
	val mangaId: Long,
	val space: FavouriteSpace,
	val file: File,
)
