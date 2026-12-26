package org.koitharu.kotatsu.local.data.index

import android.content.Context
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.MangaWithTags
import org.koitharu.kotatsu.core.db.entity.toEntity
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toFileOrNull
import org.koitharu.kotatsu.download.domain.ChapterPublications
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.FavouriteDownloadIndexEntity
import org.koitharu.kotatsu.favourites.domain.downloadAddition
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesIsolation
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.input.LocalPdfCache
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class LocalMangaIndex @Inject constructor(
	private val mangaDataRepository: MangaDataRepository,
	private val db: MangaDatabase,
	@ApplicationContext context: Context,
	private val localMangaRepositoryProvider: Provider<LocalMangaRepository>,
	private val localStorageManager: LocalStorageManager,
	private val destinations: DownloadDestinationStore,
) : FlowCollector<LocalManga?> {

	private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
	private val mutex = Mutex()
	private val rebuildScheduled = AtomicBoolean(false)
	private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
	@Volatile
	private var cachedList: List<LocalManga>? = null

	private var currentVersion: Int
		get() = prefs.getInt(KEY_VERSION, 0)
		set(value) = prefs.edit { putInt(KEY_VERSION, value) }

	override suspend fun emit(value: LocalManga?) {
		if (value != null) {
			put(value, storageEvent = true)
		}
	}

	suspend fun update() = mutex.withLock {
		rebuildIndexLocked()
	}

	/**
	 * Rebuild a stale persisted index explicitly. Local UI calls this in background so an existing
	 * older Local entries can remain visible while v4 discovers known E-Hentai buckets.
	 *
	 * @return true when a rebuild was actually performed.
	 */
	suspend fun rebuildIfRequired(): Boolean {
		if (!isUpdateRequired()) return false
		return mutex.withLock {
			if (!isUpdateRequired()) {
				false
			} else {
				rebuildIndexLocked()
				true
			}
		}
	}

	suspend fun updateIfRequired() {
		if (!isUpdateRequired()) return
		// An older persisted index is still valid for the formats it already knows. Keep it readable
		// instead of blocking the first Local list behind a full filesystem rebuild. The Local hub
		// schedules [rebuildIfRequired] and reloads after the v4 swap completes.
		if (db.getLocalMangaIndexDao().findAllEntries().isNotEmpty()) return
		rebuildIfRequired()
	}

	private suspend fun rebuildIndexLocked() = withContext(Dispatchers.IO) {
		val configuredRoots = localStorageManager.getConfiguredDirs()
		val readableRoots = localStorageManager.getReadableDirs().toSet()
		val unavailableRoots = configuredRoots - readableRoots
		val dao = db.getLocalMangaIndexDao()

		// Read preserved entries before scanning. The old index remains intact while filesystem work is
		// running, so a slow SD/PDF scan no longer holds a Room transaction or exposes a half-built index.
		val preserved = if (unavailableRoots.isEmpty()) {
			emptyList()
		} else {
			dao.findAllEntries().filter { entry ->
				val file = File(entry.path)
				unavailableRoots.any { root -> file.isInside(root) }
			}
		}

		val scanned = LinkedHashMap<Long, LocalManga>()
		LocalPdfCache.withoutCoverRendering {
			localMangaRepositoryProvider.get()
				.getRawListAsFlow()
				.collect { manga ->
					// When a configured root is nested inside another configured root, the ancestor
					// scanner may surface the nested folder itself as a synthetic manga/container.
					// The nested root is scanned independently, so discard that container here.
					if (!manga.file.isConfiguredRootContainer(configuredRoots)) {
						scanned[manga.manga.id] = manga
					}
				}
		}
		val scannedIds = scanned.keys

		// Persist manga rows outside the index swap transaction. Calling MangaDataRepository.storeManga()
		// from inside this transaction creates a nested Room transaction for every scanned item. On large
		// libraries Room resumes those nested suspend transactions inline and the native thread stack can
		// grow until Android aborts with SIGSEGV/stack overflow.
		for (manga in scanned.values) {
			if (manga.file.exists()) {
				mangaDataRepository.storeManga(manga.manga, replaceExisting = true)
			}
		}

		PrivateFavouritesIsolation.withSearchVisibilityMutation {
			db.withTransaction {
				dao.clear()
				// A file may be explicitly deleted while a long scan is still running. Do not resurrect
				// an entry that the scanner saw before that deletion completed. The final swap writes only
				// local_index rows; manga metadata has already been persisted above in bounded transactions.
				for (manga in scanned.values) {
					if (manga.file.exists()) {
						dao.upsert(manga.toEntity())
					}
				}
				// A readable copy always wins over a preserved path from unavailable storage. This prevents
				// an ejected SD-card entry from replacing a valid internal-storage copy with the same manga id.
				preserved.asSequence()
					.filterNot { it.mangaId in scannedIds }
					.forEach { dao.upsert(it) }
			}
			currentVersion = VERSION
			cachedList = null
			_rebuildEvents.tryEmit(Unit)
		}
	}

	/** A hint only: its contents and root must be verified by the caller. */
	internal suspend fun findIndexedPath(mangaId: Long): File? =
		(readDownloadAlias(mangaId)?.path ?: db.getLocalMangaIndexDao().findPath(mangaId))?.let(::File)

	suspend fun get(mangaId: Long, withDetails: Boolean, accept: suspend (File) -> Boolean = { true }): LocalManga? {
		val dao = db.getLocalMangaIndexDao()
		var path = dao.findPath(mangaId)
		val alias = if (path == null) readDownloadAlias(mangaId) else null
		if (path == null) {
			path = alias?.path
		}
		if (path == null) {
			// Exact interactive lookups must never wait for a full filesystem rebuild. A stale/empty
			// index is repaired in the background; deterministic paths/aliases remain immediately usable.
			requestRebuildIfRequired()
			return null
		}
		val file = File(path)
		if (!accept(file)) return null
		val parsed = runCatchingCancellable {
			LocalMangaParser(file).getManga(withDetails)
		}.onFailure {
			it.printStackTraceDebug()
		}.getOrNull()
		val result = when {
			parsed == null -> null
			alias == null -> parsed
			parsed.manga.id != alias.localMangaId -> null
			else -> rekeyMigrationChapters(parsed, alias, mangaId)
		}
		if (result == null && file.isOnReadableRoot()) {
			// A parse failure on reachable storage means the exact row/alias is stale. Unavailable SD
			// roots are deliberately retained so temporarily ejected storage is never forgotten.
			mutex.withLock {
				if (alias != null) {
					if (readDownloadAlias(mangaId)?.path == path) {
						removeDownloadAlias(mangaId)
					}
				} else if (dao.findPath(mangaId) == path) {
					PrivateFavouritesIsolation.withSearchVisibilityMutation {
						dao.delete(mangaId)
						cachedList = null
					}
				}
			}
		}
		return result
	}


	/**
	 * Fast stale-while-revalidate snapshot for cold-start favourites. It reads Room only and never
	 * prunes, stats, parses, or rebuilds storage. The Local shelf can refresh it explicitly later.
	 */
	suspend fun getPersistedSnapshot(): List<LocalManga> =
		hydrateIndexedManga(db.getLocalMangaIndexDao().findAllLocal())

	fun requestRebuildIfRequired() {
		if (!isUpdateRequired() || !rebuildScheduled.compareAndSet(false, true)) return
		maintenanceScope.launch {
			try {
				// Match the old updateIfRequired contract: an older non-empty persisted index stays usable
				// until explicit Local maintenance refreshes it. Only the truly empty stale index needs repair.
				if (db.getLocalMangaIndexDao().findAllEntries().isEmpty()) {
					rebuildIfRequired()
				}
			} finally {
				rebuildScheduled.set(false)
			}
		}
	}

	/**
	 * Read title candidates from the persisted local index only. Besides the exact title, the DAO
	 * accepts the legacy "[group/author] Title" display form that older cached Local rows may retain.
	 * This deliberately does not rebuild or rescan storage; callers must still verify chapter evidence
	 * before treating a candidate as the same remote manga.
	 */
	suspend fun findByTitle(title: String): List<LocalManga> =
		hydrateIndexedManga(db.getLocalMangaIndexDao().findAllByTitle(title))

	suspend fun getAll(): List<LocalManga> {
		// Pagination repeatedly asks for the same snapshot. Once loaded, stay entirely in memory;
		// filesystem pruning belongs only to cache misses/invalidation, never the paging hot path.
		cachedList?.let { return it }
		pruneMissingReadableEntries()
		if (isUpdateRequired()) {
			val stale = hydrateIndexedManga(db.getLocalMangaIndexDao().findAll())
			if (stale.isNotEmpty()) {
				return stale.also { cachedList = it }
			}
		}
		updateIfRequired()
		return mutex.withLock {
			cachedList ?: hydrateIndexedManga(db.getLocalMangaIndexDao().findAll())
				.also { cachedList = it }
		}
	}

	private suspend fun hydrateIndexedManga(rows: List<MangaWithTags>): List<LocalManga> {
		if (rows.isEmpty()) return emptyList()
		val dao = db.getLocalMangaIndexDao()
		val paths = HashMap<Long, String>(rows.size)
		for (chunk in rows.map { it.manga.id }.distinct().chunked(INDEX_QUERY_CHUNK_SIZE)) {
			for (entry in dao.findEntries(chunk)) {
				paths[entry.mangaId] = entry.path
			}
		}
		return rows.mapNotNull { indexed ->
			val path = paths[indexed.manga.id] ?: return@mapNotNull null
			// local_index.path is the physical container. manga.url may belong to a remote source
			// (including relative provider URLs such as "/download/"), so never derive File from it here.
			LocalManga(indexed.toManga(), File(path))
		}
	}

	/**
	 * Resolve only the explicitly requested downloaded containers. This is intentionally independent
	 * from [getAll]: a delete action must never trigger a full Local prune/rebuild or wait for a scan
	 * merely to discover that most selected favourites have no downloaded file.
	 *
	 * Provider/source aliases are resolved too, so a legacy/reconnected download is deleted through
	 * the same physical container without moving or renaming it first.
	 */
	suspend fun getDeleteTargets(mangaIds: Set<Long>): List<LocalManga> {
		if (mangaIds.isEmpty()) return emptyList()
		val dao = db.getLocalMangaIndexDao()
		val candidates = LinkedHashMap<String, Long>()
		for (chunk in mangaIds.chunked(INDEX_QUERY_CHUNK_SIZE)) {
			for (entry in dao.findEntries(chunk)) {
				candidates.putIfAbsent(entry.path, entry.mangaId)
			}
		}
		for (mangaId in mangaIds) {
			val alias = readDownloadAlias(mangaId) ?: continue
			candidates.putIfAbsent(alias.path, alias.localMangaId)
		}
		if (candidates.isEmpty()) return emptyList()

		val result = ArrayList<LocalManga>(candidates.size)
		for ((path, expectedLocalId) in candidates) {
			val file = File(path)
			if (!file.exists()) continue
			val local = runCatchingCancellable {
				LocalMangaParser(file).getManga(withDetails = false)
			}.onFailure {
				it.printStackTraceDebug()
			}.getOrNull() ?: continue
			// Never delete a path if an alias/index row no longer describes the file currently there.
			if (local.manga.id == expectedLocalId) result += local
		}
		return result
	}

	/**
	 * Search badge projection only. Resolve exact persisted containers and re-use the owning
	 * Normal Local authorization decision; an alias or owner row alone cannot grant visibility.
	 * No full index hydration, storage discovery or file parsing.
	 */
	internal suspend fun normalSearchSavedIds(mangaIds: Collection<Long>): Set<Long> = withContext(Dispatchers.IO) {
		if (mangaIds.isEmpty()) return@withContext emptySet()
		val requested = mangaIds.toSet()
		val aliases = requested.mapNotNull { id -> readDownloadAlias(id)?.let { id to it } }.toMap()
		val dao = db.getLocalMangaIndexDao()
		val owners = requested.chunked(INDEX_QUERY_CHUNK_SIZE).flatMap {
			db.getFavouriteDownloadIndexDao().findEntries(it)
		}
		val paths = (owners.map { it.path } + aliases.values.map { it.path }).distinct()
		val rows = ((requested + aliases.values.map { it.localMangaId }).chunked(INDEX_QUERY_CHUNK_SIZE).flatMap {
			dao.findEntries(it)
		} + paths.chunked(INDEX_QUERY_CHUNK_SIZE).flatMap { dao.findEntriesByPaths(it) })
			.distinctBy { it.mangaId to it.path }
		if (rows.isEmpty()) return@withContext emptySet()
		val manga = mangaDataRepository.findMangaByIds(rows.map { it.mangaId }.distinct()).associateBy { it.id }
		val candidates = rows.mapNotNull { row -> manga[row.mangaId]?.let { LocalManga(it, File(row.path)) } }
		val authorized = localMangaRepositoryProvider.get().revalidateNormalSearchTargets(candidates)
		val byId = authorized.associateBy { it.manga.id }
		val byPath = authorized.groupBy { normalizePath(it.file) }
		requested.filterTo(HashSet()) { id ->
			id in byId || aliases[id]?.let { alias ->
				byId[alias.localMangaId]?.let { normalizePath(it.file) == alias.path } == true
			} == true || owners.any { owner ->
				owner.mangaId == id && byPath[normalizePath(File(owner.path))].orEmpty().isNotEmpty()
			}
		}
	}

	suspend operator fun contains(mangaId: Long): Boolean {
		return db.getLocalMangaIndexDao().findPath(mangaId) != null || readDownloadAlias(mangaId) != null
	}

	/**
	 * Resolve filesystem-derived Local ids back to the remote manga ids that own those downloads.
	 *
	 * Two independent pieces of durable evidence are accepted: an explicit reconnect alias and the
	 * space-aware download ownership table written by DownloadWorker. A local id is canonicalized only
	 * when all available evidence points to one remote id; ambiguous paths deliberately remain Local.
	 */
	suspend fun getCanonicalRemoteIds(localMangaIds: Collection<Long>): Map<Long, Long> = withContext(Dispatchers.IO) {
		if (localMangaIds.isEmpty()) return@withContext emptyMap()
		val localIds = localMangaIds.toHashSet()
		val candidates = HashMap<Long, MutableSet<Long>>()
		val migrationLocalIds = HashSet<Long>()

		fun addCandidate(localId: Long, remoteId: Long) {
			if (localId == remoteId || localId !in localIds) return
			candidates.getOrPut(localId) { LinkedHashSet() }.add(remoteId)
		}

		for ((key, rawValue) in prefs.all) {
			if (!key.startsWith(KEY_ALIAS_PREFIX)) continue
			val remoteId = key.removePrefix(KEY_ALIAS_PREFIX).toLongOrNull() ?: continue
			val alias = DownloadPathAlias.parse(rawValue as? String) ?: continue
			if (alias.chapterIds.isNotEmpty() && alias.localMangaId in localIds) migrationLocalIds += alias.localMangaId
			addCandidate(alias.localMangaId, remoteId)
		}

		val pathToLocalIds = HashMap<String, MutableSet<Long>>()
		val indexedLocalIds = HashSet<Long>()
		fun addPath(localId: Long, path: String) {
			indexedLocalIds += localId
			pathToLocalIds.getOrPut(path) { LinkedHashSet() }.add(localId)
			pathToLocalIds.getOrPut(normalizePath(File(path))) { LinkedHashSet() }.add(localId)
		}

		val localDao = db.getLocalMangaIndexDao()
		for (chunk in localIds.chunked(INDEX_QUERY_CHUNK_SIZE)) {
			for (entry in localDao.findEntries(chunk)) {
				addPath(entry.mangaId, entry.path)
			}
		}
		// A legacy favourite can outlive local_index maintenance. Its stored Local file Uri still gives
		// us the same physical path, so recover ownership without a filesystem scan.
		for (localId in localIds) {
			if (localId in indexedLocalIds) continue
			val manga = mangaDataRepository.findMangaById(localId, withChapters = false) ?: continue
			if (!manga.isLocal) continue
			val file = manga.url.toUri().toFileOrNull() ?: continue
			addPath(localId, file.path)
		}
		if (pathToLocalIds.isNotEmpty()) {
			val downloadDao = db.getFavouriteDownloadIndexDao()
			for (chunk in pathToLocalIds.keys.chunked(INDEX_QUERY_CHUNK_SIZE)) {
				for (entry in downloadDao.findEntriesByPaths(chunk)) {
					val ids = pathToLocalIds[entry.path]
						?: pathToLocalIds[normalizePath(File(entry.path))]
						?: continue
					for (localId in ids) addCandidate(localId, entry.mangaId)
				}
			}
		}

		// A durable prepare copy is not a Room ownership commit. For lossless aliases, prefer the
		// current owner over prepared/obsolete aliases; ordinary reconnect semantics stay unchanged.
		val ownedIds = HashSet<Long>()
		val migrationCandidates = migrationLocalIds.flatMap { candidates[it].orEmpty() + it }.distinct()
		for (chunk in migrationCandidates.chunked(INDEX_QUERY_CHUNK_SIZE)) {
			ownedIds += db.getMangaDao().findMigrationOwnedIds(chunk)
		}
		buildMap {
			for ((localId, remoteIds) in candidates) {
				if (localId in migrationLocalIds) {
					val owners = (remoteIds + localId).filter { it in ownedIds }
					if (owners.size == 1 && owners.single() != localId) put(localId, owners.single())
					else if (owners.isEmpty() && remoteIds.size == 1) put(localId, remoteIds.first())
				} else if (remoteIds.size == 1) put(localId, remoteIds.first())
			}
		}
	}

	/**
	 * Return persisted reconnect paths only for the requested remote ids. The caller remains
	 * responsible for FavouriteSpace/path/artifact validation before treating a path as downloaded.
	 */
	fun getDownloadAliasPaths(remoteMangaIds: Collection<Long>): Map<Long, String> {
		if (remoteMangaIds.isEmpty()) return emptyMap()
		return buildMap {
			for (remoteId in remoteMangaIds) {
				val alias = readDownloadAlias(remoteId) ?: continue
				put(remoteId, alias.path)
			}
		}
	}

	/**
	 * Persist a provider-specific remote id as an alias to an existing download without changing the
	 * download's metadata, moving files, or adding a duplicate item to the Local index.
	 */
	suspend fun registerDownloadAlias(remoteMangaId: Long, localMangaId: Long, file: File) {
		if (remoteMangaId == localMangaId) return
		mutex.withLock {
			val previous = readDownloadAlias(remoteMangaId)
			val canonical = runCatching { file.canonicalPath }.getOrNull()
			val alias = DownloadPathAlias(localMangaId = localMangaId, path = canonical ?: file.absolutePath,
				chapterIds = previous?.takeIf { it.localMangaId == localMangaId }?.chapterIds.orEmpty())
			if (previous == alias) return@withLock
			PrivateFavouritesIsolation.withConditionalSearchVisibilityTransaction(db) { beginMutation ->
				if (previous != null || canonical == null ||
					db.downloadAddition(localMangaId, canonical, destinations)?.owners != setOf(remoteMangaId)) {
					beginMutation()
				}
				prefs.edit { putString(aliasKey(remoteMangaId), alias.serialize()) }
				cachedList = null
				_rebuildEvents.tryEmit(Unit)
			}
		}
	}

	/**
	 * Prepare a source-replacement identity alias without rewriting [local_index] or touching files.
	 * The source identity remains readable until [finishPreparedDownloadIdentityMove], so process death
	 * cannot strand an already-downloaded container between remote ids. A persisted local_index row for
	 * the old remote id is also sufficient evidence: the new remote id receives an alias back to that
	 * exact physical identity instead of re-keying the local row.
	 */
	internal suspend fun prepareDownloadIdentityMove(
		oldRemoteMangaId: Long,
		newRemoteMangaId: Long,
		chapterTargets: Map<Long, Long> = emptyMap(),
	): PreparedDownloadIdentityMove? = mutex.withLock {
		if (oldRemoteMangaId == newRemoteMangaId) return@withLock null
		val oldAlias = readDownloadAlias(oldRemoteMangaId)
		val sourceAlias = oldAlias ?: db.getLocalMangaIndexDao().findPath(oldRemoteMangaId)?.let { path ->
			DownloadPathAlias(
				localMangaId = oldRemoteMangaId,
				path = normalizePath(File(path)),
			)
		} ?: return@withLock null
		val owners = db.getFavouriteDownloadIndexDao().findEntriesByPath(sourceAlias.path)
		if (owners.map { it.space }.distinct().size > 1) return@withLock null
		val migrationAlias = sourceAlias.forMigration(chapterTargets)
		val targetAlias = readDownloadAlias(newRemoteMangaId)
		// An indexed row takes precedence over aliases during lookup. It must describe the same
		// physical identity too, otherwise preparing an alias would hide contradictory ownership.
		val targetIndexedAlias = db.getLocalMangaIndexDao().findPath(newRemoteMangaId)?.let { path ->
			DownloadPathAlias(localMangaId = newRemoteMangaId, path = normalizePath(File(path)))
		}
		// A destination may already own a different downloaded container through the favourites
		// index. It is unsafe to create a second alias to the source container for that target.
		val targetFavouriteConflict = db.getFavouriteDownloadIndexDao()
			.findEntries(listOf(newRemoteMangaId))
			.any { normalizePath(File(it.path)) != sourceAlias.path }
		check(!targetFavouriteConflict &&
			(targetAlias == null || targetAlias == migrationAlias) &&
			(targetIndexedAlias == null || targetIndexedAlias.sameContainer(sourceAlias))) {
			"Migration target already points to a different downloaded container or chapter mapping"
		}
		val createdTarget = targetAlias == null
		if (createdTarget) {
			PrivateFavouritesIsolation.withSearchVisibilityMutation {
				check(
					prefs.edit().putString(aliasKey(newRemoteMangaId), migrationAlias.serialize()).commit(),
				) { "Cannot persist downloaded identity migration preparation" }
				cachedList = null
				_rebuildEvents.tryEmit(Unit)
			}
		}
		PreparedDownloadIdentityMove(
			alias = migrationAlias,
			createdTargetAlias = createdTarget,
			sourceHadAlias = oldAlias != null,
			sourceAlias = oldAlias,
		)
	}

	internal suspend fun rollbackPreparedDownloadIdentityMove(
		newRemoteMangaId: Long,
		move: PreparedDownloadIdentityMove?,
	) = mutex.withLock {
		if (move == null || !move.createdTargetAlias) return@withLock
		if (readDownloadAlias(newRemoteMangaId) == move.alias) {
			PrivateFavouritesIsolation.withSearchVisibilityMutation {
				check(prefs.edit().remove(aliasKey(newRemoteMangaId)).commit()) {
					"Cannot roll back downloaded identity migration preparation"
				}
				cachedList = null
				_rebuildEvents.tryEmit(Unit)
			}
		}
	}

	internal suspend fun finishPreparedDownloadIdentityMove(
		oldRemoteMangaId: Long,
		move: PreparedDownloadIdentityMove?,
	) = mutex.withLock {
		if (move == null) return@withLock
		PrivateFavouritesIsolation.withSearchVisibilityMutation {
			if (move.sourceHadAlias && readDownloadAlias(oldRemoteMangaId) == move.sourceAlias) {
				check(prefs.edit().remove(aliasKey(oldRemoteMangaId)).commit()) {
					"Cannot finalize downloaded identity migration"
				}
			}
			// Room ownership is now committed even when the source used only a local_index row.
			cachedList = null
			_rebuildEvents.tryEmit(Unit)
		}
	}

	/** Apply only redirects persisted by lossless migration, never ordinary title/filename relevance. */
	internal suspend fun linkMigratedDownloadChapters(remoteId: Long, local: LocalManga): LocalManga {
		val alias = readDownloadAlias(remoteId) ?: return local
		if (alias.chapterIds.isEmpty() || local.manga.id != alias.localMangaId) return local
		val path = normalizePath(local.file)
		if (path != alias.path && db.getFavouriteDownloadIndexDao().findEntries(listOf(remoteId))
			.none { normalizePath(File(it.path)) == path }) return local
		return rekeyMigrationChapters(local, alias, remoteId)
	}

	private fun rekeyMigrationChapters(local: LocalManga, alias: DownloadPathAlias, remoteId: Long): LocalManga =
		local.copy(manga = local.manga.copy(id = remoteId, chapters = local.manga.chapters?.map { chapter ->
			alias.chapterIds[chapter.id]?.let { chapter.copy(id = it) } ?: chapter
		}))


	suspend fun put(manga: LocalManga): Unit = put(manga, storageEvent = false)

	private suspend fun put(manga: LocalManga, storageEvent: Boolean): Unit = mutex.withLock {
		val publication = if (storageEvent) ChapterPublications.consume(manga) else null
		val alias = readDownloadAlias(manga.manga.id)
		val id = manga.manga.id
		val path = manga.file.path
		if (alias?.path == path || db.getLocalMangaIndexDao().findPath(id) == path) {
			// Independent storage publishers cannot prove continuity from an unchanged path.
			if (storageEvent) {
				val verified = alias == null && publication != null && publication.path == path &&
					hasDownloadAlias(publication.remoteId, id, path) &&
					db.withTransaction { publication.matches(db, destinations) }
				if (verified) cachedList = null
				else PrivateFavouritesIsolation.withSearchVisibilityMutation { cachedList = null }
			}
			return@withLock
		}
		if (alias != null) {
			removeDownloadAlias(manga.manga.id)
		}
		val canonical = runCatching { manga.file.canonicalPath }.getOrNull()
		val addition = PrivateFavouritesIsolation.withConditionalSearchVisibilityTransaction(db) { beginMutation ->
			val additive = if (alias == null && canonical == path) newCopySpace(manga) else null
			if (additive == null) beginMutation()
			upsert(manga)
			cachedList = null
			additive
		}
		// The storage event also reaches the UI independently, potentially before this commit.
		if (addition == FavouriteSpace.NORMAL) _normalDownloadAdditions.update { it + 1 }
	}

	private fun hasDownloadAlias(remoteId: Long, localId: Long, path: String): Boolean {
		if (remoteId == localId) return true
		val alias = readDownloadAlias(remoteId) ?: return false
		return alias.localMangaId == localId && alias.path == path
	}

	private suspend fun newCopySpace(local: LocalManga): FavouriteSpace? {
		val manga = local.manga
		if (!manga.isLocal) return null
		val path = local.file.path
		val (space, owners) = db.downloadAddition(manga.id, path, destinations) ?: return null
		if (owners.any { !hasDownloadAlias(it, manga.id, path) }) return null
		// storeManga preserves a colliding remote row. A change to existing Local
		// metadata (including rating) still needs the visibility barrier.
		val existing = db.getMangaDao().find(manga.id)?.manga
		if (existing != null && existing.source == manga.source.name && existing != manga.toEntity()) return null
		return space
	}

	/** Maintenance has already verified this identity. Keep remote metadata and other copies intact. */
	internal suspend fun rememberVerifiedPath(mangaId: Long, file: File) = mutex.withLock {
		val path = normalizePath(file)
		val dao = db.getLocalMangaIndexDao()
		val previous = dao.findPath(mangaId)
		if (previous == null) {
			PrivateFavouritesIsolation.withSearchVisibilityMutation {
				dao.upsert(LocalMangaIndexEntity(mangaId, path))
				cachedList = null
				_rebuildEvents.tryEmit(Unit)
			}
		}
	}


	/**
	 * Deletion must not queue behind a full filesystem/PDF rebuild. The file is already gone when this
	 * is called, and [rebuildIndexLocked] re-checks existence before committing scanned rows, so direct
	 * index/alias cleanup is safe while a scan is in flight.
	 */
	suspend fun delete(mangaId: Long) {
		PrivateFavouritesIsolation.withSearchVisibilityMutation {
			db.getLocalMangaIndexDao().delete(mangaId)
			val aliasKeys = prefs.all.asSequence()
				.filter { (key, value) ->
					key.startsWith(KEY_ALIAS_PREFIX) &&
						(key == aliasKey(mangaId) || DownloadPathAlias.parse(value as? String)?.localMangaId == mangaId)
				}
				.map { it.key }
				.toList()
			if (aliasKeys.isNotEmpty()) {
				prefs.edit { aliasKeys.forEach(::remove) }
				_rebuildEvents.tryEmit(Unit)
			}
			cachedList = null
		}
	}

	/** Remove only aliases/index rows pointing at the confirmed deleted physical paths. */
	internal suspend fun removeExactPaths(paths: Set<String>) {
		PrivateFavouritesIsolation.withSearchVisibilityMutation {
			val dao = db.getLocalMangaIndexDao()
			for (path in paths) {
				for (entry in dao.findEntriesUnderRoot(path, path + File.separator)) {
					if (entry.path == path) dao.deleteIfPath(entry.mangaId, path)
				}
			}
			val aliasKeys = prefs.all.asSequence()
				.filter { (key, value) ->
					key.startsWith(KEY_ALIAS_PREFIX) && DownloadPathAlias.parse(value as? String)?.path in paths
				}.map { it.key }.toList()
			if (aliasKeys.isNotEmpty()) prefs.edit { aliasKeys.forEach(::remove) }
			cachedList = null
			_rebuildEvents.tryEmit(Unit)
		}
	}

	suspend fun getAvailableTags(skipNsfw: Boolean): List<String> {
		updateIfRequired()
		val dao = db.getLocalMangaIndexDao()
		return if (skipNsfw) {
			dao.findTags(isNsfw = false)
		} else {
			dao.findTags()
		}
	}

	private suspend fun pruneMissingReadableEntries() = withContext(Dispatchers.IO) {
		mutex.withLock {
			val readableRoots = localStorageManager.getReadableDirs()
			if (readableRoots.isEmpty()) return@withLock
			val dao = db.getLocalMangaIndexDao()
			val missingEntries = dao.findAllEntries().filter { entry ->
				val file = File(entry.path)
				readableRoots.any { root -> file.isInside(root) } && !file.exists()
			}
			val staleAliasKeys = prefs.all.asSequence()
				.filter { (key, value) ->
					if (!key.startsWith(KEY_ALIAS_PREFIX)) return@filter false
					val alias = DownloadPathAlias.parse(value as? String) ?: return@filter true
					val file = File(alias.path)
					readableRoots.any { root -> file.isInside(root) } && !file.exists()
				}
				.map { it.key }
				.toList()
			if (missingEntries.isNotEmpty() || staleAliasKeys.isNotEmpty()) {
				PrivateFavouritesIsolation.withSearchVisibilityMutation {
					for (entry in missingEntries) dao.deleteIfPath(entry.mangaId, entry.path)
					if (staleAliasKeys.isNotEmpty()) prefs.edit { staleAliasKeys.forEach(::remove) }
					cachedList = null
					_rebuildEvents.tryEmit(Unit)
				}
			}
		}
	}

	private suspend fun File.isOnReadableRoot(): Boolean {
		return localStorageManager.getReadableDirs().any { root -> isInside(root) }
	}

	private suspend fun upsert(manga: LocalManga) {
		mangaDataRepository.storeManga(manga.manga, replaceExisting = true)
		db.getLocalMangaIndexDao().upsert(manga.toEntity())
	}

	private fun LocalManga.toEntity() = LocalMangaIndexEntity(
		mangaId = manga.id,
		path = file.path,
	)

	private fun readDownloadAlias(mangaId: Long): DownloadPathAlias? =
		DownloadPathAlias.parse(prefs.getString(aliasKey(mangaId), null))

	internal fun fileAliases(): Map<Long, DownloadPathAlias> = prefs.all.mapNotNull { (key, value) ->
		if (!key.startsWith(KEY_ALIAS_PREFIX)) return@mapNotNull null
		val id = key.removePrefix(KEY_ALIAS_PREFIX).toLongOrNull() ?: return@mapNotNull null
		id to (DownloadPathAlias.parse(value as? String) ?: return@mapNotNull null)
	}.toMap()

	/** Apply a verified physical change without replacing unrelated or offline index entries. */
	internal suspend fun applyFileChanges(changes: List<FileReferenceChange>) = mutex.withLock {
		if (changes.isEmpty()) return@withLock
		val local = db.getLocalMangaIndexDao()
		val owners = db.getFavouriteDownloadIndexDao()
		val space = FavouriteSpace.NORMAL.dbValue
		// Sidecar-free Local ids are derived from the path. Parse the relocated file before
		// swapping the index so its URL, cover and alias identity agree on the next cold start.
		val relocated = LocalPdfCache.withoutCoverRendering {
			changes.mapNotNull { (ref, _, target, destinationId) ->
				if (target == null || ref.kind != FileReference.Kind.LOCAL) return@mapNotNull null
				val parser = LocalMangaParser.getOrNull(File(target)) ?: return@mapNotNull null
				val parsed = parser.getManga(withDetails = false)
				if (parsed.manga.id == destinationId) target to parsed else null
			}.toMap()
		}
		PrivateFavouritesIsolation.withSearchVisibilityMutation {
			val edits = prefs.edit()
			db.withTransaction {
				for ((ref, expected, target, destinationId) in changes) {
					val id = ref.id
					when (ref.kind) {
						FileReference.Kind.LOCAL -> if (local.findPath(id) == expected) {
							val parsed = target?.let(relocated::get)
							if (parsed != null && (destinationId == id || local.findPath(destinationId) == null)) {
								upsert(parsed)
								if (id != destinationId && expected != null) local.deleteIfPath(id, expected)
							} else if (target != null) {
								local.upsert(LocalMangaIndexEntity(id, target))
							} else if (expected != null) local.deleteIfPath(id, expected)
						}
						FileReference.Kind.NORMAL -> if (owners.findEntry(space, id)?.path == expected) {
							if (target != null) owners.upsert(FavouriteDownloadIndexEntity(id, space, target))
							else if (expected != null) owners.deleteIfPath(space, id, expected)
						}
						FileReference.Kind.ALIAS -> {
							val alias = requireNotNull(ref.alias)
							if (readDownloadAlias(id) == expected?.let { alias.copy(path = it) }) {
								if (target == null) edits.remove(aliasKey(id))
								else edits.putString(aliasKey(id), alias.copy(localMangaId = destinationId, path = target).serialize())
							}
						}
					}
				}
				check(edits.commit())
			}
			cachedList = null
			_rebuildEvents.tryEmit(Unit)
		}
	}

	private suspend fun removeDownloadAlias(mangaId: Long) = PrivateFavouritesIsolation.withSearchVisibilityMutation {
		prefs.edit { remove(aliasKey(mangaId)) }
		cachedList = null
		_rebuildEvents.tryEmit(Unit)
	}

	private fun normalizePath(file: File): String =
		runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)

	private fun aliasKey(mangaId: Long): String = "$KEY_ALIAS_PREFIX$mangaId"

	private fun File.isConfiguredRootContainer(configuredRoots: Set<File>): Boolean {
		if (!isDirectory) return false
		return configuredRoots.any { root -> root.isInside(this) }
	}

	private fun File.isInside(root: File): Boolean {
		val rootPath = root.absolutePath.trimEnd(File.separatorChar)
		val filePath = absolutePath
		return filePath == rootPath || filePath.startsWith(rootPath + File.separator)
	}

	private fun isUpdateRequired() = currentVersion < VERSION

	companion object {

		private val _normalDownloadAdditions = MutableStateFlow(0L)
		internal val normalDownloadAdditions = _normalDownloadAdditions.asStateFlow()

		private val _rebuildEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
		val rebuildEvents: SharedFlow<Unit> = _rebuildEvents.asSharedFlow()

		private const val PREF_NAME = "_local_index"
		private const val KEY_VERSION = "ver"
		private const val KEY_ALIAS_PREFIX = "download_alias_"
		private const val INDEX_QUERY_CHUNK_SIZE = 500
		// v4 recognizes markerless E-Hentai source buckets regardless of the first sampled
		// titles. Rebuild once after upgrading so persisted Local entries use the new boundaries.
		private const val VERSION = 4
	}
}

internal data class PreparedDownloadIdentityMove(
	val alias: DownloadPathAlias,
	val createdTargetAlias: Boolean,
	val sourceHadAlias: Boolean,
	val sourceAlias: DownloadPathAlias? = null,
)

internal data class FileReference(val kind: Kind, val id: Long, val path: String, val alias: DownloadPathAlias? = null) {
	enum class Kind { LOCAL, NORMAL, ALIAS }
}

internal data class FileReferenceChange(
	val reference: FileReference, val expected: String?, val target: String?, val destinationId: Long,
)
