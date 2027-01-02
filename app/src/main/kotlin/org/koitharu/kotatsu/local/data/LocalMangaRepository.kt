package org.koitharu.kotatsu.local.data

import android.net.Uri
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.model.isNovelContent
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.isNsfw
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.AlphanumComparator
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.deleteAwait
import org.koitharu.kotatsu.core.util.ext.isImage
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.takeIfWriteable
import org.koitharu.kotatsu.core.util.ext.withChildren
import org.koitharu.kotatsu.core.util.ext.toZipUri
import org.koitharu.kotatsu.download.domain.DownloadDestinationStore
import org.koitharu.kotatsu.favourites.data.FavouriteSpace
import org.koitharu.kotatsu.favourites.data.categoryPresence
import org.koitharu.kotatsu.favourites.data.VERIFIED_DOWNLOAD
import org.koitharu.kotatsu.favourites.domain.FavouriteDownloadOwnershipIndex
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput
import org.koitharu.kotatsu.local.data.output.LocalMangaUtil
import org.koitharu.kotatsu.local.domain.MangaLock
import org.koitharu.kotatsu.local.domain.LegacyCbzTrace
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.InternalParsersApi
import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.levenshteinDistance
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sources.compat.ExhentaiChapterOwnership
import java.io.File
import java.util.EnumSet
import java.util.Locale
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

private const val MAX_PARALLELISM = 4
private const val LOCAL_PAGE_SIZE = 100
private const val FILE_SCAN_QUEUE_CAPACITY = MAX_PARALLELISM * 2
private const val MAX_MANGA_CHAPTER_FILENAME_LENGTH = 96
private const val MAX_NOVEL_CHAPTER_FILENAME_LENGTH = 120

// One in-process removal boundary for legacy and Smart Local physical deletes.
// MangaLock, when needed, must be acquired before this mutex.
internal val localPhysicalRemovalMutex = Mutex()

@Singleton
@OptIn(InternalParsersApi::class)
class LocalMangaRepository @Inject constructor(
	private val storageManager: LocalStorageManager,
	private val localMangaIndex: LocalMangaIndex,
	@LocalStorageChanges private val localStorageChanges: MutableSharedFlow<LocalManga?>,
	private val settings: AppSettings,
	private val lock: MangaLock,
	private val favouritesRepository: FavouritesRepository,
	private val downloadDestinationStore: DownloadDestinationStore,
	private val favouriteDownloadOwnershipIndex: FavouriteDownloadOwnershipIndex,
	private val database: MangaDatabase,
) : MangaRepository {

	@Volatile
	private var listQueryCache: LocalListQueryCache? = null
	private val listQueryCacheLock = Any()

	// Shared by confirmed, source-owned and generic Local removals, regardless of manga ID.
	// Callers holding MangaLock must acquire it before this mutex.
	internal val exhentaiRemovalMutex = localPhysicalRemovalMutex

	internal data class ExhentaiDownloadChange(val mangaId: Long, val space: FavouriteSpace, val local: LocalManga)

	private val exhentaiDownloadChanges = MutableSharedFlow<ExhentaiDownloadChange>()
	internal val exhentaiDownloads = exhentaiDownloadChanges.asSharedFlow()

	internal suspend fun publishExhentaiDownload(mangaId: Long, space: FavouriteSpace, local: LocalManga) {
		exhentaiDownloadChanges.emit(ExhentaiDownloadChange(mangaId, space, local))
	}

	override val source = LocalMangaSource

	override val filterCapabilities: MangaListFilterCapabilities
		get() = MangaListFilterCapabilities(
			isMultipleTagsSupported = true,
			isTagsExclusionSupported = true,
			isSearchSupported = true,
			isSearchWithFiltersSupported = true,
		)

	override val sortOrders: Set<SortOrder> = EnumSet.of(
		SortOrder.ALPHABETICAL,
		SortOrder.RATING,
		SortOrder.NEWEST,
		SortOrder.RELEVANCE,
	)

	override var defaultSortOrder: SortOrder
		get() = settings.localListOrder
		set(value) {
			settings.localListOrder = value
		}

	override suspend fun getFilterOptions() = MangaListFilterOptions(
		availableTags = revalidateNormalSearchTargets(localMangaIndex.getPersistedSnapshot())
			.flatMap { it.manga.tags }.mapToSet { MangaTag(title = it.title, key = it.title, source = source) },
		availableContentRating = if (!settings.isNsfwContentDisabled) {
			EnumSet.of(ContentRating.SAFE, ContentRating.ADULT)
		} else {
			emptySet()
		},
	)

	override suspend fun getList(offset: Int, order: SortOrder?, filter: MangaListFilter?): List<Manga> =
		getNormalSearchList(offset, order, filter)

	/**
	 * Normal global search must not turn an unscoped maintenance index into a visibility grant.
	 * Keep physical identity until after the owner projection, and paginate only eligible items.
	 * This does not change raw index/maintenance reads or the separate Smart Local collection.
	 */
	internal suspend fun getNormalSearchList(offset: Int, order: SortOrder?, filter: MangaListFilter?): List<Manga> =
		getNormalSearchTargets(offset, order, filter).unwrap()

	/** Retain physical provenance until the last search publication/authorization boundary. */
	internal suspend fun getNormalSearchTargets(offset: Int, order: SortOrder?, filter: MangaListFilter?): List<LocalManga> =
		withContext(Dispatchers.IO) {
			pageTargets(revalidateNormalSearchTargets(filteredLocalList(order, filter)), offset)
		}

	/**
	 * Search-origin More only. Recompute a prefix of the current authorized, typed projection
	 * rather than appending offsets from an obsolete membership/index snapshot.
	 */
	internal suspend fun getNormalSearchPrefix(order: SortOrder?, filter: MangaListFilter,
		novelScope: Boolean, pages: Int,
		retain: (List<LocalManga>) -> List<LocalManga> = { it }): Pair<List<LocalManga>, Boolean> = withContext(Dispatchers.IO) {
		val eligible = revalidateNormalSearchTargets(filteredLocalList(order, filter))
			.filter { it.manga.isNovelContent == novelScope }
		val limit = (pages.coerceAtLeast(1).toLong() * LOCAL_PAGE_SIZE).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
		val matching = retain(eligible)
		matching.take(limit) to (matching.size > limit)
	}

	/**
	 * Recheck captured physical targets against current indexed identity and Normal authorization.
	 * Does not discover storage or use a cached list as proof. The caller must still guard its
	 * publication/action epoch: this is a snapshot decision, not a lease across suspensions.
	 */
	internal suspend fun revalidateNormalSearchTargets(candidates: Collection<LocalManga>): List<LocalManga> =
		withContext(Dispatchers.IO) {
			if (candidates.isEmpty()) return@withContext emptyList()
			// Preserve lexical and resolved identity for ownership rows; unresolved paths are
			// not authorization evidence. Use only the existing registered roots, not a scan.
			val paths = candidates.associateWith { local ->
				runCatching { local.file.canonicalPath }.getOrNull()?.let { canonical ->
					setOf(local.file.absoluteFile.normalize().path, canonical)
				}
			}
			database.withTransaction {
				// A retained LocalListQueryCache/LocalMangaIndex snapshot may outlive a committed
				// index mutation. Exact Room rows, not a reconnect alias or stale cached list,
				// must still bind each physical target. This check also applies to the exception.
				val indexedPaths = candidates.map { it.manga.id }.distinct().chunked(500).flatMap {
					database.getLocalMangaIndexDao().findEntries(it)
				}.associate { it.mangaId to File(it.path).absoluteFile.normalize().path }
				val hideNsfw = settings.isNsfwContentDisabled
				val currentCandidates = candidates.filter { local ->
					val indexed = indexedPaths[local.manga.id] ?: return@filter false
					val samePath = indexed == local.file.absoluteFile.normalize().path ||
						paths.getValue(local)?.contains(indexed) == true
					samePath && (!hideNsfw || !local.manga.isNsfw())
				}
				if (currentCandidates.isEmpty()) return@withTransaction emptyList()
				val privateDao = database.getPrivateFavouritesDao()
				if (privateDao.isIsolationDisabled()) return@withTransaction currentCandidates
				val normalIds = database.getFavouritesDao().findMemberships().mapTo(HashSet()) { it.mangaId }
				val privateOnly = privateDao.findAllActiveMangaIds().toSet() - normalIds
				val canonicalIds = localMangaIndex.getCanonicalRemoteIds(currentCandidates.map { it.manga.id })
				// The display identity resolver deliberately drops ambiguous aliases. A missing
				// canonical ID is therefore not proof that no protected alias points at this path.
				val protectedAliases = localMangaIndex.getDownloadAliasPaths(privateOnly).values.toHashSet()
				val boundary = downloadDestinationStore.physicalBoundary(FavouriteSpace.NORMAL)
					?: return@withTransaction emptyList()
				val normalRoots = downloadDestinationStore.readableRoots(FavouriteSpace.NORMAL)
					.map { runCatching { it.canonicalPath }.getOrNull() }
				val privateRoots = downloadDestinationStore.readableRoots(FavouriteSpace.PRIVATE)
					.map { runCatching { it.canonicalPath }.getOrNull() }
				if (normalRoots.any { it == null } || privateRoots.any { it == null }) {
					return@withTransaction emptyList()
				}
				val normalPaths = normalRoots.filterNotNull()
				val privatePaths = privateRoots.filterNotNull()
				fun String.isAtOrBelow(root: String): Boolean {
					val prefix = root.trimEnd(File.separatorChar)
					return this == prefix || startsWith(prefix + File.separator)
				}
				val owners = currentCandidates.flatMap { paths.getValue(it).orEmpty() }.distinct().chunked(500).flatMap {
					database.getFavouriteDownloadIndexDao().findEntriesByPaths(it)
				}.groupBy { it.path }
				currentCandidates.filter { local ->
					val id = local.manga.id
					val pathVariants = paths.getValue(local) ?: return@filter false
					val canonical = pathVariants.last()
					val normalDepth = normalPaths.filter { canonical.isAtOrBelow(it) }.maxOfOrNull { it.length } ?: -1
					val privateDepth = privatePaths.filter { canonical.isAtOrBelow(it) }.maxOfOrNull { it.length } ?: -1
					// A nested Private destination must not gain Normal visibility from a
					// broader Normal root or the legacy index's inferred rows for both spaces.
					if (!boundary.allowsFile(local.file, owned = true, allowUnmanaged = true)) return@filter false
					val physicalOwners = pathVariants.flatMap { owners[it].orEmpty() }
					val normalOwner = physicalOwners.any { it.space == FavouriteSpace.NORMAL.dbValue }
					val privateOwner = physicalOwners.any { it.space == FavouriteSpace.PRIVATE.dbValue }
					val sharedDownload = normalDepth >= 0 && normalDepth == privateDepth &&
						privatePaths.any { canonical.isAtOrBelow(File(it, LocalMangaOutput.DOWNLOADS_DIR_NAME).path) }
					// An unowned download in a shared destination cannot establish its space.
					// Ordinary Local imports outside the download layout keep their existing semantics.
					id !in privateOnly && canonicalIds[id] !in privateOnly &&
						pathVariants.none { it in protectedAliases } &&
						physicalOwners.none { it.mangaId in privateOnly } &&
						!privateOwner && (!sharedDownload || normalOwner)
				}
			}
		}

	private suspend fun filteredLocalList(order: SortOrder?, filter: MangaListFilter?): List<LocalManga> {
		// A full Local list is the explicit filesystem-discovery boundary. After a scanner-version
		// change, finish the one-time rebuild before exposing the first list instead of rendering a
		// stale snapshot and patching it later. Favourites/Details use indexed lookup APIs and do not
		// call this path, so their cold start remains free of broad storage scans.
		localMangaIndex.rebuildIfRequired()
		val sourceSnapshot = localMangaIndex.getAll()
		val hideNsfw = settings.isNsfwContentDisabled
		val filterKey = filter.toLocalFilterKey()
		val cached = synchronized(listQueryCacheLock) {
			listQueryCache?.takeIf { cache ->
				cache.sourceSnapshot === sourceSnapshot &&
					cache.hideNsfw == hideNsfw &&
					cache.order == order &&
					cache.filter == filterKey
			}?.result
		}
		val list = cached ?: buildFilteredList(sourceSnapshot, hideNsfw, order, filter).also { result ->
			synchronized(listQueryCacheLock) {
				listQueryCache = LocalListQueryCache(sourceSnapshot, hideNsfw, order, filterKey, result)
			}
		}
		return list
	}

	private fun pageTargets(list: List<LocalManga>, offset: Int): List<LocalManga> {
		val start = offset.coerceAtLeast(0)
		if (start >= list.size) return emptyList()
		val end = minOf(start + LOCAL_PAGE_SIZE, list.size)
		return list.subList(start, end)
	}

	private fun buildFilteredList(
		sourceSnapshot: List<LocalManga>,
		hideNsfw: Boolean,
		order: SortOrder?,
		filter: MangaListFilter?,
	): List<LocalManga> {
		val list = sourceSnapshot.toMutableList()
		if (hideNsfw) list.removeAll { it.manga.isNsfw() }
		if (filter != null) {
			val query = filter.query
			if (!query.isNullOrEmpty()) list.retainAll { x -> x.isMatchesQuery(query) }
			if (filter.tags.isNotEmpty()) list.retainAll { x -> x.containsTags(filter.tags.mapToSet { it.title }) }
			if (filter.tagsExclude.isNotEmpty()) list.removeAll { x -> x.containsAnyTag(filter.tagsExclude.mapToSet { it.title }) }
			filter.contentRating.singleOrNull()?.let { contentRating ->
				val isNsfw = contentRating == ContentRating.ADULT
				list.retainAll { x -> x.manga.isNsfw() == isNsfw }
			}
			if (!query.isNullOrEmpty() && order == SortOrder.RELEVANCE) {
				list.sortBy { x -> x.manga.title.levenshteinDistance(query) }
			}
		}
		when (order) {
			SortOrder.ALPHABETICAL -> list.sortWith(compareBy(AlphanumComparator()) { x -> x.manga.title })
			SortOrder.RATING -> list.sortByDescending { x -> x.manga.rating }
			SortOrder.NEWEST, SortOrder.UPDATED -> list.sortWith(compareBy({ x -> -x.createdAt }, { x -> x.manga.id }))
			else -> Unit
		}
		return list
	}

	override suspend fun getDetails(manga: Manga): Manga = getDetails(manga, FavouriteSpace.NORMAL)

	internal suspend fun getDetails(manga: Manga, space: FavouriteSpace): Manga {
		if (!manga.isLocal) return requireNotNull(findSavedMangaIndexed(manga, space)?.manga)
		val file = manga.url.toUri().toFile()
		check(canAccessLocal(file, space, removing = false)) { "Local copy is unavailable in this space" }
		return LocalMangaParser(file).getManga(withDetails = true).manga
	}

	/** Legacy Private membership rows lack the parser hint. Only probe on an explicit Local load. */
	internal suspend fun hasLocalEpubChildren(manga: Manga, space: FavouriteSpace): Boolean {
		if (!manga.isLocal || !manga.url.startsWith("file:///")) return false
		val folder = manga.url.toUri().toFile()
		return canAccessLocal(folder, space, removing = false) && folder.isDirectory &&
			folder.listFiles()?.any { it.isEpubFile && it.isFile && it.canonicalFile.parentFile == folder.canonicalFile } == true
	}

	override suspend fun getPages(chapter: MangaChapter): List<MangaPage> {
		val componentUrls = LegacySplitChapterCompat.componentUrls(chapter.url)
		if (componentUrls != null) {
			val pages = ArrayList<MangaPage>()
			for (componentUrl in componentUrls) {
				val componentChapter = chapter.copy(url = componentUrl, source = LocalMangaSource)
				pages += LocalMangaParser(componentUrl.toUri()).getPages(componentChapter)
			}
			return pages
		}
		return LocalMangaParser(chapter.url.toUri()).getPages(chapter)
	}

	internal suspend fun canOpenSnapshot(manga: Manga, space: FavouriteSpace): Boolean =
		manga.isLocal && canAccessLocal(manga.url.toUri().toFile(), space, removing = false)

	private suspend fun canAccessLocal(file: File, space: FavouriteSpace, removing: Boolean): Boolean {
		val boundary = downloadDestinationStore.physicalBoundary(space) ?: return false
		val path = runCatching { file.canonicalPath }.getOrNull() ?: return false
		// Refuse a recursive delete of any configured destination or an enclosing folder.
		if (removing && FavouriteSpace.entries.any { s -> downloadDestinationStore.readableRoots(s).any {
			it.canonicalPath == path || it.canonicalPath.startsWith(path + File.separator)
		} }) return false
		val owners = database.getFavouriteDownloadIndexDao().findEntriesByPaths(listOf(path, file.absolutePath).distinct())
		if (owners.any { it.space != space.dbValue }) return false
		val download = path.contains("/${LocalMangaOutput.DOWNLOADS_DIR_NAME}/")
		if (removing && download && owners.isEmpty()) return false
		return boundary.allowsFile(file, owned = owners.isNotEmpty() || !download,
			allowUnmanaged = space == FavouriteSpace.NORMAL && !download)
	}

	suspend fun delete(
		manga: Manga, space: FavouriteSpace = FavouriteSpace.NORMAL, beforeDelete: (suspend () -> Unit)? = null,
	): Boolean = exhentaiRemovalMutex.withLock {
		val file = manga.url.toUri().toFile()
		// Local IDs may refer to the same physical archive (or an enclosing directory).
		// A preceding confirmed removal must not be reported as another successful delete.
		if (!canAccessLocal(file, space, removing = true)) return@withLock false
		beforeDelete?.invoke()
		val result = file.deleteAwait()
		if (result) {
			clearDeletedMangaState(file)
		}
		result
	}

	private suspend fun clearDeletedMangaState(file: File) {
		val presence = database.getExhentaiPresenceDao()
		val spaces = FavouriteSpace.entries.map { it.categoryPresence }
		for (path in setOf(file.canonicalPath, file.absoluteFile.normalize().path)) {
			presence.deleteByPath(path)
			presence.clearDeletedChildren(spaces, path + File.separator)
		}
		localMangaIndex.removeExactPaths(setOf(file.absolutePath, file.canonicalPath))
		favouriteDownloadOwnershipIndex.removePath(file)
		localStorageChanges.emit(null)
	}

	internal suspend fun renameChapterDownload(
		manga: Manga,
		root: File,
		file: File,
		name: String,
		resolveOwnedCopy: suspend () -> LocalManga?,
	) = lock.withLock(manga) {
		withContext(Dispatchers.IO) {
			check(!manga.isLocal && !manga.source.isNovelSource && !ExhentaiDownloadedCopy.isOfficial(manga))
			val owned = checkNotNull(resolveOwnedCopy()) { "Download is no longer available" }
			check(owned.file.canonicalFile == root.canonicalFile && owned.manga.chapters.orEmpty().any {
				chapterDownloadFile(owned.file, it.url) == file
			}) { "Chapter download changed; refresh Details and try again" }
			renameStandaloneChapterFile(root, file, name)
		}
	}

	suspend fun deleteChapters(manga: Manga, ids: Set<Long>, space: FavouriteSpace = FavouriteSpace.NORMAL) = lock.withLock(manga) {
		exhentaiRemovalMutex.withLock { deleteChaptersLocked(manga, ids, space) }
	}

	private suspend fun deleteChaptersLocked(manga: Manga, ids: Set<Long>, space: FavouriteSpace) {
		check(!ExhentaiDownloadedCopy.isOfficial(manga)) { "ExHentai remote deletion requires a verified space-owned artifact" }
		val subject = if (manga.isLocal) manga else checkNotNull(findSavedMangaIndexed(manga, space)) {
			"Manga is not stored on local storage"
		}.manga
		check(canAccessLocal(subject.url.toUri().toFile(), space, removing = true)) { "Cannot verify download ownership. Chapters were kept." }
		val compositeIds = HashSet<Long>()
		val rootCanonical by lazy { subject.url.toUri().toFile().canonicalFile }
		for (chapter in subject.chapters.orEmpty()) {
			if (chapter.id !in ids) continue
			val componentFiles = LegacySplitChapterCompat.componentFiles(chapter.url) ?: continue
			for (component in componentFiles) {
				val chapterCanonical = component.canonicalFile
				check(chapterCanonical.parentFile == rootCanonical) {
					"Refusing to delete non-chapter path: $chapterCanonical"
				}
				if (chapterCanonical.exists()) {
					check(chapterCanonical.deleteAwait()) { "Cannot delete chapter artifact: $chapterCanonical" }
				}
			}
			compositeIds += chapter.id
		}
		val regularIds = ids - compositeIds
		if (regularIds.isNotEmpty()) {
			LocalMangaUtil(subject).deleteChapters(regularIds)
		}
		val root = subject.url.toUri().toFile()
		val updated = withContext(Dispatchers.IO) {
			when {
				!root.exists() -> subject.copy(chapters = emptyList())
				root.isDirectory -> {
					// Cached ids are candidates only: aliases can share a physical artifact. Check the
					// exact local paths after deletion without opening every remaining CBZ/EPUB.
					val remaining = remainingDirectoryChapters(subject, root)
					if (remaining != null) subject.copy(chapters = remaining) else getDetails(subject, space).copy(id = subject.id)
				}
				// Chapters inside a shared archive require its updated contents, not root existence.
				else -> getDetails(subject, space).copy(id = subject.id)
			}
		}
		if (updated.chapters.isNullOrEmpty()) {
			// A stale sidecar must not make an unrepresented physical chapter disappear with the root.
			if (root.isDirectory) {
				check(!hasChapterArtifacts(root)) {
					"Chapter artifacts remain in manga container: $root"
				}
			}
			// Lower layers may already have removed the last artifact and its empty container.
			check(!root.exists() || root.deleteAwait() || !root.exists()) {
				"Cannot delete empty manga container: ${updated.url}"
			}
			clearDeletedMangaState(root)
		} else {
			localStorageChanges.emit(LocalManga(updated))
		}
	}

	private fun remainingDirectoryChapters(subject: Manga, root: File): List<MangaChapter>? {
		val chapters = subject.chapters ?: return null
		val remaining = ArrayList<MangaChapter>(chapters.size)
		for (chapter in chapters) {
			if (chapter.source != LocalMangaSource) return null
			val files = LegacySplitChapterCompat.componentFiles(chapter.url) ?: run {
				val uri = chapter.url.toUri()
				if (uri.scheme != "file") return null
				val base = File(uri.path ?: return null)
				listOf(if (base.isDirectory) base.resolve(uri.fragment.orEmpty()) else base)
			}
			if (files.any { it.canonicalFile == root.canonicalFile || !it.isInsideAny(listOf(root)) }) return null
			val existingCount = files.count { it.exists() }
			when (existingCount) {
				files.size -> remaining += chapter
				0 -> Unit
				// Keep surviving split parts discoverable via the existing parser/compatibility bridge.
				else -> return null
			}
		}
		// An empty candidate list alone cannot prove that the container has no other chapters.
		return remaining.takeIf { it.isNotEmpty() }
	}

	suspend fun getRemoteManga(localManga: Manga): Manga? = runCatchingCancellable {
		LocalMangaParser(localManga.url.toUri()).getMangaInfo()?.takeUnless { it.isLocal }
	}.onFailure { it.printStackTraceDebug() }.getOrNull()

	/**
	 * Only deterministic title destinations participate. A shared-root CBZ needs a matching
	 * space receipt or exact ownership row; a title folder alone does not prove space.
	 */
	internal suspend fun findExhentaiDestinationCopy(
		remote: Manga,
		space: FavouriteSpace,
		roots: Collection<File> = downloadDestinationStore.readableRoots(space),
	): LocalManga? =
		withContext(Dispatchers.IO) {
			if (!ExhentaiDownloadedCopy.isOfficial(remote)) return@withContext null
			if (remote.chapters?.size != 1) {
				LegacyCbzTrace.record(LegacyCbzTrace.Stage.DESTINATION_CHAPTER_UNAVAILABLE)
				return@withContext null
			}
			val otherSpace = if (space == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL
			for (root in roots) {
				for (path in LocalMangaOutput.exhentaiReadCandidates(root, remote, preferFullTitle = true)) {
					LegacyCbzTrace.record(LegacyCbzTrace.Stage.DESTINATION_CANDIDATE)
					val target = if (path.isDirectory) {
						path.listFiles { f -> f.isFile && f.extension.equals("cbz", ignoreCase = true) }
							?.singleOrNull() ?: run {
							LegacyCbzTrace.record(LegacyCbzTrace.Stage.DESTINATION_NO_UNIQUE_CBZ)
							null
						} ?: continue
					} else path
					val file = target.canonicalFile
					if (file != target.absoluteFile || !file.isInsideAny(listOf(root)) ||
						!downloadDestinationStore.isVisibleInActiveExhentaiDestination(space, file)) continue
					val evidence = ExhentaiChapterOwnership.inspectDestination(file)
					val receiptSpace = (evidence as? ExhentaiChapterOwnership.Evidence.Owned)?.receipt?.space
					if (evidence == ExhentaiChapterOwnership.Evidence.Unusable || receiptSpace == otherSpace) continue

					val match = findExhentaiAtPath(remote, file, withDetails = true, space = space)
					if (match?.verified == true) return@withContext match.local
					if (evidence is ExhentaiChapterOwnership.Evidence.Owned ||
						favouriteDownloadOwnershipIndex.hasExhentaiOwnershipConflict(remote.id, space, file, verified = false)
					) continue
					ExhentaiDownloadedCopy.fromDestination(remote, file)?.let {
						LegacyCbzTrace.record(LegacyCbzTrace.Stage.DESTINATION_SELECTED)
						return@withContext it
					}
					LegacyCbzTrace.record(LegacyCbzTrace.Stage.DESTINATION_LAYOUT_UNSUPPORTED)
				}
			}
			null
		}

	/** Delete the physical artifact, not the archive's embedded manga identity. */
	internal suspend fun deleteExhentaiDestinationCopy(
		local: LocalManga,
		cleanupEmptyLegacyParent: Boolean = false,
		confirmedRemoteMangaId: Long? = null,
		beforeDelete: (suspend () -> Unit)? = null,
	): Boolean = exhentaiRemovalMutex.withLock {
		val file = local.file.canonicalFile
		// A preceding confirmed removal may have consumed this physical target.
		beforeDelete?.invoke()
		if (!file.isFile || !file.deleteAwait()) return@withLock false
		val indexed = localMangaIndex.findIndexedPath(local.manga.id)?.canonicalFile
		if (indexed == file) localMangaIndex.delete(local.manga.id)
		favouriteDownloadOwnershipIndex.removePath(file)
		if (confirmedRemoteMangaId != null) {
			val indexedRemote = localMangaIndex.findIndexedPath(confirmedRemoteMangaId)?.canonicalFile
			if (indexedRemote == file || indexedRemote == file.parentFile) {
				localMangaIndex.delete(confirmedRemoteMangaId)
			}
			favouriteDownloadOwnershipIndex.removeMangaPaths(
				confirmedRemoteMangaId, listOfNotNull(file, file.parentFile),
			)
		}
		if (cleanupEmptyLegacyParent) {
			// Older task rows can index a directory containing Chapter.cbz rather than
			// the CBZ itself. Clear them before emitting the storage invalidation so
			// both Favorites spaces observe the final state, not a stale folder row.
			val parent = file.parentFile
			if (parent != null && parent.listFiles()?.none { sibling ->
				sibling.isFile && sibling.extension.equals("cbz", ignoreCase = true)
			} == true) {
				favouriteDownloadOwnershipIndex.removePath(parent)
				if (indexed == parent) localMangaIndex.delete(local.manga.id)
			}
		}
		localStorageChanges.emit(null)
		true
	}

	internal suspend fun findExhentaiAtPath(
		remote: Manga,
		path: File,
		withDetails: Boolean,
		space: FavouriteSpace? = null,
		request: java.util.UUID? = null,
		trustedOwnedPath: Boolean = false,
	): ExhentaiDownloadedCopy.Match? {
		val match = ExhentaiDownloadedCopy.find(remote, path, withDetails, space, request, trustedOwnedPath)
		if (org.koitharu.kotatsu.BuildConfig.DEBUG && (match != null || path.exists())) {
			LegacyCbzTrace.record(LegacyCbzTrace.Stage.CANDIDATE)
			if (match == null) LegacyCbzTrace.record(LegacyCbzTrace.Stage.ARCHIVE_REJECTED)
		}
		if (match == null) return null
		if (favouriteDownloadOwnershipIndex.hasExhentaiOwnershipConflict(
				remote.id, space, match.local.file, match.verified, match.physicalMangaId, receipt = match.receipt,
			)
		) {
			LegacyCbzTrace.record(LegacyCbzTrace.Stage.OWNERSHIP_CONFLICT)
			return null
		}
		return match
	}

	internal suspend fun findExhentaiInRoots(
		remote: Manga,
		roots: Collection<File>,
		withDetails: Boolean,
		space: FavouriteSpace? = null,
		request: java.util.UUID? = null,
		scanIndex: org.koitharu.kotatsu.local.data.output.MaintenanceDirectoryIndex? = null,
	): LocalManga? = withContext(Dispatchers.IO) {
		// Inference uses the artifact's path, not just whether active roots differ. Historical
		// roots can still overlap even after Normal and Private are configured separately.
		val otherRoots = space?.let {
			downloadDestinationStore.readableRoots(if (it == FavouriteSpace.NORMAL) FavouriteSpace.PRIVATE else FavouriteSpace.NORMAL)
		}.orEmpty()
		suspend fun ExhentaiDownloadedCopy.Match.allowed(): Boolean {
			val allowed = if (space != null && ExhentaiDownloadedCopy.isOfficial(remote)) {
				downloadDestinationStore.isVisibleInActiveExhentaiDestination(space, local.file)
			} else !local.file.isInsideAny(otherRoots) || (space != null && receipt?.space == space)
			if (!allowed) LegacyCbzTrace.record(LegacyCbzTrace.Stage.SPACE_REJECTED)
			return allowed
		}
		val hints = favouriteDownloadOwnershipIndex.pathsForManga(remote.id) + listOfNotNull(localMangaIndex.findIndexedPath(remote.id))
		for (hint in hints.distinct()) {
			if (!hint.isInsideAny(roots)) continue
			findExhentaiAtPath(remote, hint, withDetails, space, request)?.takeIf {
				if (!it.verified) LegacyCbzTrace.record(LegacyCbzTrace.Stage.UNVERIFIED_ALIAS)
				it.verified && it.allowed()
			}?.let {
				return@withContext it.local
			}
		}
		val metadataCandidates = LinkedHashMap<File, LocalManga>()
		for (root in roots) {
			for (path in LocalMangaOutput.exhentaiReadCandidates(root, remote)) {
				val match = findExhentaiAtPath(remote, path, withDetails, space, request) ?: continue
				if (!match.allowed()) continue
				if (match.verified) return@withContext match.local
				metadataCandidates[match.local.file.canonicalFile] = match.local
			}
		}
		// Publication may survive process death before the Room alias is recorded. Recover
		// only one independently verified artifact; never guess between same-gallery copies.
		val recovered = LinkedHashMap<File, LocalManga>()
		for (root in roots) {
			for (path in LocalMangaOutput.exhentaiReadCandidates(root, remote, recoverSuffixes = true, scanIndex = scanIndex)) {
				val match = findExhentaiAtPath(remote, path, withDetails, space, request) ?: continue
				if (!match.verified || !match.allowed()) continue
				recovered[match.local.file.canonicalFile] = match.local
				if (recovered.size > 1) {
					LegacyCbzTrace.record(LegacyCbzTrace.Stage.AMBIGUOUS_RECOVERY)
					return@withContext null
				}
			}
		}
		recovered.values.singleOrNull()?.let { return@withContext it }
		if (request != null) return@withContext null
		for (root in roots) {
			val candidates = org.koitharu.kotatsu.sources.compat.EhentaiLegacyDownloadResolver.findCandidateDirectories(
				root, remote.source.name, remote.title,
			)
			for (path in candidates) {
				if (!path.isInsideAny(listOf(root))) continue
				val match = findExhentaiAtPath(remote, path, withDetails, space) ?: continue
				if (!match.allowed()) continue
				if (match.verified) return@withContext match.local
				metadataCandidates[match.local.file.canonicalFile] = match.local
			}
		}
		// XML evidence identifies a gallery for reading, never file ownership or an arbitrary
		// winner among multiple distinct copies in EN/ALL. No title-only online status.
		metadataCandidates.values.singleOrNull()
	}

	/**
	 * Details and Reader may use an indexed copy in the selected destination even if the other
	 * library downloaded it. Keep this separate from worker completion, aliases and deletion.
	 */
	internal suspend fun destinationReadCopy(remote: Manga, space: FavouriteSpace): LocalManga? = withContext(Dispatchers.IO) {
		if (remote.isLocal || remote.chapters.isNullOrEmpty()) return@withContext null
		val owners = database.getFavouriteDownloadIndexDao().findEntries(listOf(remote.id))
		val paths = owners.sortedByDescending { it.space == space.dbValue }.map { it.path } +
			listOfNotNull(database.getLocalMangaIndexDao().findPath(remote.id)) + verifiedPaths(remote, space)
		val ids = remote.chapters.orEmpty().mapTo(HashSet()) { it.id }
		for (path in paths.distinct()) {
			val file = File(path)
			if (!acceptsDestinationRead(remote, space, file)) continue
			val local = findSavedMangaAtPath(remote, file, rememberIdentity = false) ?: continue
			val boundary = downloadDestinationStore.physicalBoundary(space, forDownloads = true) ?: continue
			val linked = local.manga.chapters.orEmpty().filter { chapter ->
				if (chapter.id !in ids || chapter.source != LocalMangaSource) return@filter false
				val uri = chapter.url.toUri()
				val base = uri.path?.let(::File) ?: return@filter false
				val artifact = if (base == file && file.isDirectory) {
					File(file, uri.fragment ?: return@filter false)
				} else base
				(artifact == file || artifact.parentFile == file) && artifact.isFile &&
					boundary.allowsFile(artifact, owned = true)
			}
			if (linked.isNotEmpty() && acceptsDestinationRead(remote, space, file)) {
				return@withContext local.copy(manga = local.manga.copy(chapters = linked))
			}
		}
		null
	}

	private suspend fun verifiedPaths(remote: Manga, space: FavouriteSpace): List<String> {
		val root = downloadDestinationStore.effectiveRoot(space)?.absoluteFile?.normalize()?.path ?: return emptyList()
		return database.getExhentaiPresenceDao().findPaths(VERIFIED_DOWNLOAD, root, remote.id)
	}

	internal suspend fun acceptsDestinationRead(remote: Manga, space: FavouriteSpace, file: File): Boolean {
		val root = downloadDestinationStore.effectiveRoot(space) ?: return false
		val downloads = File(root, LocalMangaOutput.DOWNLOADS_DIR_NAME)
		val path = file.absoluteFile.normalize().toPath()
		val folder = downloads.absoluteFile.normalize().toPath()
		if (path == folder || !path.startsWith(folder)) return false
		val boundary = downloadDestinationStore.physicalBoundary(space, forDownloads = true) ?: return false
		if (!boundary.allowsFile(file, owned = true)) return false
		val paths = listOf(file.absolutePath, runCatching { file.canonicalPath }.getOrNull() ?: return false).distinct()
		val owners = database.getFavouriteDownloadIndexDao().findEntriesByPaths(paths)
		if (owners.none { it.mangaId == remote.id } && database.getLocalMangaIndexDao().findPath(remote.id) !in paths &&
			verifiedPaths(remote, space).none { it in paths }) return false
		// A physical Local row may accompany the canonical remote ID. Reject a different remote.
		val sources = database.getMangaDao().findSourceNamesByIds((owners.map { it.mangaId } + remote.id).distinct())
		if (sources.any { it.source != LocalMangaSource.name &&
				(it.mangaId != remote.id || it.source != remote.source.name) }) return false
		val members = if (space == FavouriteSpace.NORMAL) database.getFavouritesDao().findMembershipIds(listOf(remote.id))
			else database.getPrivateFavouritesDao().findMembershipIds(listOf(remote.id))
		if (remote.id !in members) return false
		if (file.isDirectory) {
			val index = File(file, LocalMangaOutput.ENTRY_NAME_INDEX)
			if (index.exists()) {
				if (!boundary.allowsFile(index, owned = true)) return false
				val info = runCatching { MangaIndex.read(index)?.getMangaInfo() }.getOrNull() ?: return false
				if (info.id != remote.id || info.source.name != remote.source.name) return false
			}
		}
		return root == downloadDestinationStore.effectiveRoot(space)
	}

	/** Check before parsing or registering an alias. A matching title or a global index hit is only a hint. */
	internal suspend fun acceptsDownload(remote: Manga, space: FavouriteSpace, file: File): Boolean {
		val boundary = downloadDestinationStore.physicalBoundary(space, forDownloads = true) ?: return false
		val path = runCatching { file.canonicalPath }.getOrNull() ?: return false
		val dao = database.getFavouriteDownloadIndexDao()
		val owners = dao.findEntriesByPaths(listOf(path, file.absoluteFile.normalize().path).distinct())
		if (owners.any { it.space != space.dbValue }) return false
		val owned = owners.any { it.mangaId == remote.id }
		val unmanaged = space == FavouriteSpace.NORMAL && !path.contains("/${LocalMangaOutput.DOWNLOADS_DIR_NAME}/")
		if (!boundary.allowsFile(file, owned, allowUnmanaged = unmanaged)) return false
		val sources = database.getMangaDao().findSourceNamesByIds((owners.map { it.mangaId } + remote.id).distinct())
		return sources.none { it.source != LocalMangaSource.name &&
			(it.mangaId != remote.id || it.source != remote.source.name) }
	}

	suspend fun findSavedMangaIndexed(remoteManga: Manga, space: FavouriteSpace = FavouriteSpace.NORMAL): LocalManga? = withContext(Dispatchers.IO) {
		if (ExhentaiDownloadedCopy.isOfficial(remoteManga)) {
			return@withContext findExhentaiInRoots(remoteManga, downloadDestinationStore.activeExhentaiRoots(space), true, space = space)
		}
		runCatchingCancellable {
			findSavedMangaAtExpectedPath(remoteManga, withDetails = true, preferFastIndexedDirectory = true, space = space)?.let {
				return@runCatchingCancellable it
			}
			localMangaIndex.get(remoteManga.id, withDetails = true) { acceptsDownload(remoteManga, space, it) }?.let {
				return@runCatchingCancellable linkDownloadedChapters(remoteManga, it)
			}
			null
		}.onFailure { it.printStackTraceDebug() }.getOrNull()
	}

	// The legacy title fallback searches Normal storage only.
	internal suspend fun findSavedManga(remoteManga: Manga, space: FavouriteSpace): LocalManga? =
		if (space == FavouriteSpace.NORMAL) findSavedManga(remoteManga) else findSavedMangaIndexed(remoteManga, space)

	/**
	 * Resolve a known downloaded container without consulting the global local index or scanning other
	 * roots. Favourites Details uses this with the space-owned path recorded in
	 * favourite_download_index, so a sidecar-free Local id can never hide the matching remote favourite.
	 */
	suspend fun rememberDownloadedIdentity(remoteManga: Manga, localManga: LocalManga) {
		if (remoteManga.isLocal) return
		// Legacy completions may publish an alias before either index collector has run.
		if (remoteManga.id != localManga.manga.id && localManga.manga.isLocal &&
			database.getLocalMangaIndexDao().findPath(localManga.manga.id) == null &&
			database.getFavouriteDownloadIndexDao().findEntry(FavouriteSpace.NORMAL.dbValue, remoteManga.id) == null &&
			downloadDestinationStore.physicalBoundary(FavouriteSpace.NORMAL)?.allowsFile(localManga.file) == true &&
			acceptsDownload(remoteManga, FavouriteSpace.NORMAL, localManga.file)
		) localMangaIndex.put(localManga)
		localMangaIndex.registerDownloadAlias(
			remoteMangaId = remoteManga.id,
			localMangaId = localManga.manga.id,
			file = localManga.file,
		)
	}

	/**
	 * A favourite has one ownership row, but its chapters can span the original directory
	 * and a numbered copy. Project only actual remote chapters; never publish this combined
	 * view as a physical index, ownership record or removal target.
	 */
	internal suspend fun chapterCopies(
		remote: Manga,
		space: FavouriteSpace,
		roots: List<File>,
		primary: LocalManga?,
	): LocalManga? = withContext(Dispatchers.IO) {
		if (remote.isLocal || remote.source.isNovelSource || remote.chapters.isNullOrEmpty() ||
			org.koitharu.kotatsu.sources.compat.EhentaiSourceFamily.supportsTitleMatchedDownloads(remote.source.name) ||
			primary != null && !primary.file.isDirectory) return@withContext primary
		val remoteIds = remote.chapters.orEmpty().mapTo(HashSet()) { it.id }
		val original = if (space == FavouriteSpace.NORMAL && primary != null && primary.file.name.endsWith("_1")) {
			NormalFolderRecovery.confirmedOriginal(database, downloadDestinationStore, remote, primary.file, roots, this@LocalMangaRepository)
		} else null
		val chapters = primary?.manga?.chapters.orEmpty().toMutableList()
		if (original != null) {
			val confirmed = original.manga.chapters.orEmpty()
			val confirmedIds = confirmed.mapTo(HashSet()) { it.id }
			chapters.removeAll { it.id in confirmedIds }
			chapters.addAll(0, confirmed)
		}
		val seen = chapters.mapTo(HashSet()) { it.id }
		// A numbered owner can already contain every chapter. Still check the original
		// sibling before settling on the numbered copy for reading.
		val numbered = primary?.file?.takeIf { original == null && it.name.endsWith("_1") }
		var complete = seen.containsAll(remoteIds)
		if (complete && numbered == null && original == null) return@withContext primary
		val owner = database.getFavouriteDownloadIndexDao().findEntry(space.dbValue, remote.id)?.path?.let(::File)
		val anchor = owner ?: primary?.file
		var result = primary
		rootsLoop@ for (root in roots) {
			for (folder in LocalMangaOutput.chapterDirectories(root, remote, owner)) {
				val isOriginal = numbered != null && numbered.name == "${folder.name}_1" &&
					runCatching { numbered.parentFile?.canonicalFile == folder.parentFile?.canonicalFile }.getOrDefault(false)
				if (complete && !isOriginal) continue
				val copy = runCatchingCancellable {
					if (!folder.isDirectory || folder.canonicalFile == primary?.file?.canonicalFile ||
						!acceptsDownload(remote, space, folder)) return@runCatchingCancellable null
					val boundary = downloadDestinationStore.physicalBoundary(space) ?: return@runCatchingCancellable null
					val index = File(folder, LocalMangaOutput.ENTRY_NAME_INDEX)
					if (index.exists()) {
						if (java.nio.file.Files.isSymbolicLink(index.toPath())) return@runCatchingCancellable null
						val info = MangaIndex.read(index)?.getMangaInfo() ?: return@runCatchingCancellable null
						if (info.id != remote.id || info.source.name != remote.source.name) return@runCatchingCancellable null
					} else {
						// Without a sidecar, a similarly named directory elsewhere or a literal
						// title ending in "_1" must not become a second copy by name alone.
						if (anchor != null && anchor.parentFile?.canonicalFile != folder.parentFile?.canonicalFile)
							return@runCatchingCancellable null
						if (folder.name.endsWith("_1") && folder.name != remote.title &&
							anchor?.name != folder.name && anchor?.name != folder.name.removeSuffix("_1"))
							return@runCatchingCancellable null
					}
					val local = findSavedMangaAtPath(remote, folder, rememberIdentity = false) ?: return@runCatchingCancellable null
					val matched = local.manga.chapters.orEmpty().filter { chapter ->
						if (chapter.id !in remoteIds || chapter.source != LocalMangaSource) return@filter false
						val file = chapterDownloadFile(folder, chapter.url) ?: return@filter false
						file.isFile && boundary.allowsFile(file, owned = true)
					}
					if (matched.isEmpty() || !acceptsDownload(remote, space, folder)) return@runCatchingCancellable null
					val byPath = matched.associateBy { requireNotNull(chapterDownloadFile(folder, it.url)).canonicalPath }
					val conflicts = byPath.keys.chunked(500).flatMap { database.getFavouriteDownloadIndexDao().findEntriesByPaths(it) }
						.filter { it.space != space.dbValue || it.mangaId != remote.id }.mapTo(HashSet()) { it.path }
					val safe = byPath.filterKeys { it !in conflicts }.values.toList()
					if (safe.isEmpty()) return@runCatchingCancellable null
					local.copy(manga = local.manga.copy(chapters = safe))
				}.getOrNull() ?: continue
				if (isOriginal) {
					val ids = copy.manga.chapters.orEmpty().mapTo(HashSet()) { it.id }
					chapters.removeAll { it.id in ids }
					seen.removeAll(ids)
				}
				if (result == null) result = copy
				for (chapter in copy.manga.chapters.orEmpty()) if (seen.add(chapter.id)) chapters += chapter
				complete = seen.containsAll(remoteIds)
				if (complete && (numbered == null || isOriginal)) break@rootsLoop
			}
		}
		result?.let { it.copy(manga = it.manga.copy(chapters = chapters)) }
	}

	suspend fun findSavedMangaAtPath(
		remoteManga: Manga,
		file: File,
		withDetails: Boolean = true,
		rememberIdentity: Boolean = true,
		quiet: Boolean = false,
	): LocalManga? = withContext(Dispatchers.IO) {
		runCatchingCancellable {
			if (!file.exists()) return@runCatchingCancellable null
			if (ExhentaiDownloadedCopy.isOfficial(remoteManga)) {
				return@runCatchingCancellable findExhentaiAtPath(remoteManga, file, withDetails)?.local
			}
			if (withDetails) {
				buildFastIndexedDirectoryCopy(remoteManga, file)?.let { indexed ->
					if (rememberIdentity) rememberDownloadedIdentity(remoteManga, indexed)
					return@runCatchingCancellable indexed
				}
			}
			val local = LocalMangaParser.getOrNull(file)?.getManga(withDetails)
				?: return@runCatchingCancellable null
			if (rememberIdentity) rememberDownloadedIdentity(remoteManga, local)
			linkDownloadedChapters(remoteManga, local)
		}.onFailure { if (!quiet) it.printStackTraceDebug() }.getOrNull()
	}

	/**
	 * Compatibility bridge for old sidecar-free downloads that were persisted in local_index under a
	 * filesystem-derived Local id. The lookup never scans storage. It accepts exactly one persisted
	 * title/alt-title candidate inside the requested roots and only reconnects it when at least one
	 * cached remote chapter maps to a concrete local artifact. A title match alone never writes an alias.
	 */
	suspend fun findSavedMangaIndexedByTitle(
		remoteManga: Manga,
		roots: Collection<File>,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
		scannedFiles: List<File>? = null,
	): LocalManga? = withContext(Dispatchers.IO) {
		runCatchingCancellable {
			if (ExhentaiDownloadedCopy.isOfficial(remoteManga)) {
				return@runCatchingCancellable findExhentaiInRoots(remoteManga, roots, true)
			}
			val remoteIds = remoteManga.chapters.orEmpty().mapTo(HashSet()) { it.id }
			if (remoteIds.isEmpty() || roots.isEmpty()) return@runCatchingCancellable null
			val candidatesByPath = LinkedHashMap<String, File>()
			val candidateTitles = sequenceOf(remoteManga.title)
				.plus(remoteManga.altTitles.asSequence())
				.map { it.trim() }
				.filter { it.isNotEmpty() }
				.distinct()
			val indexed = if (scannedFiles == null) candidateTitles.toList().flatMap { localMangaIndex.findByTitle(it) } else emptyList()
			for (file in scannedFiles ?: indexed.map { it.file }) {
				if (!file.isInsideAny(roots) || !file.exists() || !acceptsDownload(remoteManga, space, file)) continue
				val path = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
				candidatesByPath.putIfAbsent(path, file)
			}
			if (candidatesByPath.size != 1) return@runCatchingCancellable null
			val candidate = candidatesByPath.values.single()
			val linked = findSavedMangaAtPath(
				remoteManga = remoteManga,
				file = candidate,
				withDetails = true,
				rememberIdentity = false,
				quiet = scannedFiles != null,
			) ?: return@runCatchingCancellable null
			val hasLinkedArtifact = linked.manga.chapters.orEmpty().any { chapter ->
				chapter.source == LocalMangaSource && chapter.id in remoteIds
			}
			if (!hasLinkedArtifact) return@runCatchingCancellable null
			if (scannedFiles == null) rememberDownloadedIdentity(remoteManga, indexed.first { it.file == candidate })
			linked
		}.onFailure { if (scannedFiles == null) it.printStackTraceDebug() }.getOrNull()
	}

	/**
	 * Resolve saved content through deterministic paths and the persisted Local index only.
	 *
	 * The old final fallback walked every configured storage entry and parsed candidates until a
	 * reconnect heuristic matched. That made ordinary delete/info/download actions capable of
	 * triggering a broad filesystem scan. Legacy sidecar-free downloads now use the indexed
	 * title/chapter-evidence bridge, which persists an alias after the first successful recovery.
	 */
	suspend fun findSavedManga(remoteManga: Manga, withDetails: Boolean = true): LocalManga? {
		if (ExhentaiDownloadedCopy.isOfficial(remoteManga)) return runCatchingCancellable {
			findExhentaiInRoots(remoteManga, downloadDestinationStore.activeExhentaiRoots(FavouriteSpace.NORMAL), withDetails, space = FavouriteSpace.NORMAL)
		}.onFailure { it.printStackTraceDebug() }.getOrNull()
		return findSavedMangaDefault(remoteManga, withDetails)
	}

	private suspend fun findSavedMangaDefault(remoteManga: Manga, withDetails: Boolean): LocalManga? = runCatchingCancellable {
		findSavedMangaAtExpectedPath(remoteManga, withDetails)?.let {
			return@runCatchingCancellable it
		}
		localMangaIndex.get(remoteManga.id, withDetails) { acceptsDownload(remoteManga, FavouriteSpace.NORMAL, it) }?.let { cached ->
			return@runCatchingCancellable linkDownloadedChapters(remoteManga, cached)
		}
		findSavedMangaIndexedByTitle(remoteManga, storageManager.getReadableDirs())
	}.onSuccess { x: LocalManga? ->
		if (x != null) localMangaIndex.put(x)
	}.onFailure { it.printStackTraceDebug() }.getOrNull()

	override suspend fun getPageUrl(page: MangaPage) = page.url

	override suspend fun getRelated(seed: Manga): List<Manga> = emptyList()

	/**
	 * An explicit root is authoritative. This prevents a user-selected Private destination from
	 * being silently replaced by an older Normal copy discovered in another configured root.
	 *
	 * Direct chapter actions historically supplied no explicit root. For those legacy call paths,
	 * a title that belongs only to Private uses the dedicated Private root when one is configured.
	 * A title present in both spaces stays on the legacy/Normal path unless a caller supplies an
	 * explicit root; this avoids guessing when the action itself carries no space context.
	 */
	suspend fun getOutputDir(manga: Manga, fallback: File?): File? {
		if (fallback != null) return fallback.takeIfWriteable()
		val isPrivateOnly = runCatchingCancellable {
			favouritesRepository.isFavorite(manga.id, FavouriteSpace.PRIVATE) &&
				!favouritesRepository.isFavorite(manga.id, FavouriteSpace.NORMAL)
		}.getOrDefault(false)
		if (isPrivateOnly && downloadDestinationStore.privateUsesOwnRoot()) {
			// Dedicated Private destinations are strict. If the SD card/path is unavailable, return
			// null so the worker reports unavailable storage instead of leaking the file into Normal.
			return downloadDestinationStore.configuredRoot(FavouriteSpace.PRIVATE)?.takeIfWriteable()
		}
		return downloadDestinationStore.effectiveRoot(FavouriteSpace.NORMAL)?.takeIfWriteable()
	}

	suspend fun cleanup(): Boolean {
		if (lock.isNotEmpty()) return false
		val dirs = storageManager.getWriteableDirs()
		runInterruptible(Dispatchers.IO) {
			val filter = TempFileFilter()
			dirs.forEach { dir ->
				dir.withChildren { children ->
					children.forEach { child -> if (filter.accept(child)) child.deleteRecursively() }
				}
			}
		}
		return true
	}

	fun getRawListAsFlow(roots: Collection<File>, incomplete: () -> Unit): Flow<LocalManga> = channelFlow {
		val queue = Channel<File>(FILE_SCAN_QUEUE_CAPACITY)
		val dispatcher = Dispatchers.IO.limitedParallelism(MAX_PARALLELISM)
		repeat(MAX_PARALLELISM) {
			launch(dispatcher) {
				for (file in queue) {
					runCatchingCancellable {
						if (file.isDirectory && !hasChapterArtifacts(file)) null
						else LocalMangaParser.getOrNull(file, incomplete = incomplete)?.getManga(withDetails = false)
					}
						.onFailure { e -> incomplete(); e.printStackTraceDebug() }
						.onSuccess { m -> if (m != null) send(m) }
				}
			}
		}
		try {
			for (file in LocalDownloadScanner.scan(roots) { incomplete() }) queue.send(file)
		} finally {
			queue.close()
		}
	}

	private suspend fun findSavedMangaAtExpectedPath(
		remoteManga: Manga,
		withDetails: Boolean,
		preferFastIndexedDirectory: Boolean = false,
		space: FavouriteSpace = FavouriteSpace.NORMAL,
	): LocalManga? {
		for (dir in storageManager.getReadableDirs()) {
			val expected = LocalMangaOutput.get(dir, remoteManga)
			val output = expected ?: LocalMangaOutput.findLegacyExhentaiTitle(dir, remoteManga) ?: continue
			try {
				if (!acceptsDownload(remoteManga, space, output.rootFile)) continue
				if (preferFastIndexedDirectory && withDetails) {
					buildFastIndexedDirectoryCopy(remoteManga, output.rootFile)?.let { return it }
				}
				LocalMangaParser.getOrNull(output.rootFile)?.getManga(withDetails)?.let {
					if (expected != null) rememberDownloadedIdentity(remoteManga, it)
					return linkDownloadedChapters(remoteManga, it)
				}
			} finally {
				output.close()
			}
		}
		return null
	}

	/**
	 * Resolve a downloaded directory without recursively reparsing every artifact. Older/indexed
	 * layouts use index.json; current sidecar-free manga folders and per-chapter novel EPUB folders
	 * fall through to their deterministic one-listing fast paths below.
	 */
	private suspend fun buildFastIndexedDirectoryCopy(remoteManga: Manga, root: File): LocalManga? {
		if (!root.isDirectory) return null
		val indexPath = File(root, LocalMangaOutput.ENTRY_NAME_INDEX)
		val index = MangaIndex.read(FileSystem.SYSTEM, indexPath.toOkioPath())
		if (index == null) {
			return if (remoteManga.source.isNovelSource) {
				buildFastNovelDirectoryCopy(remoteManga, root)
			} else {
				buildFastMangaDirectoryCopy(remoteManga, root)
			}
		}
		val indexedInfo = index.getMangaInfo()?.takeIf { it.id == remoteManga.id } ?: return null
		val represented = indexedInfo.chapters.orEmpty().mapNotNull { index.getChapterFileName(it.id) }.toSet()
		val entries = root.listFiles() ?: return null
		val unindexed = entries.filter {
			it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("cbz", "zip", "epub", "pdf") && it.name !in represented
		}
		// An indexed legacy folder may also contain finished chapters added after its last index
		// update. The indexed subset remains authoritative for its own identities; additional
		// physical artifacts must be matched independently instead of hidden by the old sidecar.
		val canRecoverExtras = !remoteManga.source.isNovelSource &&
			unindexed.isNotEmpty() && unindexed.all { it.extension.equals("cbz", true) || it.extension.equals("zip", true) }
		// Preserve the existing fallback for EPUB/PDF/other unsupported legacy mismatches.
		if (unindexed.isNotEmpty() && !canRecoverExtras) return null

		val linked = ArrayList<MangaChapter>()
		val remoteIds = HashSet<Long>()
		for (chapter in remoteManga.chapters.orEmpty()) {
			remoteIds += chapter.id
			val fileName = index.getChapterFileName(chapter.id) ?: continue
			val file = File(root, fileName).takeIf { it.exists() } ?: continue
			linked += chapter.copy(url = file.toUri().toString(), source = LocalMangaSource)
		}
		// Preserve downloaded chapters no longer present in the refreshed source list. This matches the
		// full parser's behaviour and prevents a fast path from making an offline-only chapter vanish.
		for (chapter in indexedInfo.chapters.orEmpty()) {
			if (chapter.id in remoteIds) continue
			val fileName = index.getChapterFileName(chapter.id) ?: continue
			val file = File(root, fileName).takeIf { it.exists() } ?: continue
			linked += chapter.copy(url = file.toUri().toString(), source = LocalMangaSource)
		}
		if (canRecoverExtras) {
			// Slow compatibility parsing is reserved for an independently observed legacy mismatch;
			// normal Details opens still use the bounded indexed or sidecar-free fast path.
			val physical = runCatchingCancellable {
				LocalMangaParser(root, ignoreDirectoryIndex = true).getManga(withDetails = true)
			}.getOrNull()
			if (physical != null) {
				val mapped = LegacyChapterDownloadCompat.linkToRemote(remoteManga, physical)
				val remoteIds = remoteManga.chapters.orEmpty().mapTo(HashSet()) { it.id }
				val alreadyLinked = linked.mapTo(HashSet()) { it.id }
				val rootPrefix = root.canonicalPath.trimEnd(File.separatorChar) + File.separator
				val extras = unindexed.mapNotNullTo(HashSet()) { candidate ->
					runCatching { candidate.canonicalPath.takeIf { it.startsWith(rootPrefix) } }.getOrNull()
				}
				for (chapter in mapped.manga.chapters.orEmpty()) {
					if (chapter.id !in remoteIds || chapter.id in alreadyLinked) continue
					// Directory-backed Local URIs store the physical chapter in the fragment, not
					// the path. Resolve both before comparing against the verified extras whitelist.
					val chapterUri = chapter.url.toUri()
					val base = chapterUri.path?.let(::File) ?: continue
					val artifact = if (base.isDirectory && !chapterUri.fragment.isNullOrBlank()) {
						File(base, chapterUri.fragment!!)
					} else base
					val actual = runCatching { artifact.canonicalPath }.getOrNull() ?: continue
					if (actual !in extras) continue
					linked += chapter
					alreadyLinked += chapter.id
				}
			}
		}
		if (linked.isEmpty()) return null
		val rootUri = root.toUri().toString()
		val coverUrl = index.getCoverEntry()
			?.let { File(root, it) }
			?.takeIf { it.isFile }
			?.toUri()
			?.toString()
			?: indexedInfo.coverUrl
		return LocalManga(
			manga = indexedInfo.copy(
				url = rootUri,
				publicUrl = rootUri,
				source = LocalMangaSource,
				chapters = linked,
				coverUrl = coverUrl,
				largeCoverUrl = null,
			),
			file = root,
		)
	}

	/**
	 * Current manga downloads intentionally keep Mihon-style title folders sidecar-free: only CBZ
	 * artifacts live in the directory. Cold Details/Reader opens already have the canonical remote
	 * chapter list from Room, so match the deterministic filenames with one directory listing instead
	 * of recursively reparsing the whole folder before downloaded state becomes usable.
	 *
	 * Legacy/hashed/ambiguous layouts deliberately fall through to the full parser and compatibility
	 * matcher; this fast path accepts only exact current Miyorare filenames.
	 */
	internal fun buildFastMangaDirectoryCopy(remoteManga: Manga, root: File): LocalManga? {
		val filesByName = root.listFiles { file ->
			file.isFile && file.extension.equals("cbz", ignoreCase = true)
		}?.associateBy { it.name.lowercase(Locale.ROOT) }.orEmpty()
		if (filesByName.isEmpty()) return null
		val remoteChapters = remoteManga.chapters.orEmpty()
		if (remoteChapters.isEmpty()) return null

		val linked = ArrayList<MangaChapter>(minOf(remoteChapters.size, filesByName.size))
		val branchIndexes = HashMap<String?, Int>()
		val duplicateNames = HashMap<String, Int>()
		for (chapter in remoteChapters) {
			val branchIndex = branchIndexes[chapter.branch] ?: 0
			branchIndexes[chapter.branch] = branchIndex + 1
			val baseName = expectedChapterBaseName(chapter, branchIndex, isNovel = false)
			val duplicateKey = baseName.lowercase(Locale.ROOT)
			val duplicateIndex = duplicateNames[duplicateKey] ?: 0
			duplicateNames[duplicateKey] = duplicateIndex + 1
			val fileName = buildString {
				append(baseName)
				if (duplicateIndex > 0) append(" (").append(duplicateIndex).append(')')
				append(".cbz")
			}
			val file = filesByName[fileName.lowercase(Locale.ROOT)] ?: continue
			linked += chapter.copy(
				url = file.toUri().toString(),
				source = LocalMangaSource,
			)
		}
		if (linked.isEmpty() || linked.size != filesByName.size) return null
		val rootUri = root.toUri().toString()
		return LocalManga(
			manga = remoteManga.copy(
				url = rootUri,
				publicUrl = rootUri,
				source = LocalMangaSource,
				chapters = linked,
				largeCoverUrl = null,
			),
			file = root,
		)
	}

	/**
	 * Novel chapter downloads intentionally have no directory-side index.json: every chapter EPUB
	 * carries its own embedded index instead. Opening each EPUB and parsing OPF/NCX made Details cost
	 * grow with the number of downloaded chapters. For a remote Details screen we already have the
	 * canonical chapter list, so one directory listing plus deterministic filenames is sufficient.
	 */
	private fun buildFastNovelDirectoryCopy(remoteManga: Manga, root: File): LocalManga? {
		val filesByName = root.listFiles { file -> file.isFile && file.isEpubFile }
			?.associateBy { it.name.lowercase(Locale.ROOT) }
			.orEmpty()
		if (filesByName.isEmpty()) return null
		val remoteChapters = remoteManga.chapters.orEmpty()
		if (remoteChapters.isEmpty()) return null

		val linked = ArrayList<MangaChapter>(minOf(remoteChapters.size, filesByName.size))
		val branchIndexes = HashMap<String?, Int>()
		val duplicateNames = HashMap<String, Int>()
		for (chapter in remoteChapters) {
			val branchIndex = branchIndexes[chapter.branch] ?: 0
			branchIndexes[chapter.branch] = branchIndex + 1
			val baseName = expectedChapterBaseName(chapter, branchIndex, isNovel = true)
			val duplicateKey = baseName.lowercase(Locale.ROOT)
			val duplicateIndex = duplicateNames[duplicateKey] ?: 0
			duplicateNames[duplicateKey] = duplicateIndex + 1
			val fileName = buildString {
				append(baseName)
				if (duplicateIndex > 0) append(" (").append(duplicateIndex).append(')')
				append(".epub")
			}
			val file = filesByName[fileName.lowercase(Locale.ROOT)] ?: continue
			val chapterUrl = resolveIndexedNovelChapterUrl(file, remoteManga.id, chapter.id) ?: return null
			linked += chapter.copy(url = chapterUrl, source = LocalMangaSource)
		}
		if (linked.isEmpty() || linked.size != filesByName.size) return null
		val rootUri = root.toUri().toString()
		return LocalManga(
			manga = remoteManga.copy(
				url = rootUri,
				publicUrl = rootUri,
				source = LocalMangaSource,
				chapters = linked,
				largeCoverUrl = null,
			),
			file = root,
		)
	}


	/**
	 * The fast path only opens EPUBs whose deterministic filename already matched a remote chapter.
	 * Read the tiny embedded index to recover the exact XHTML entry without parsing OPF/NCX.
	 */
	private fun resolveIndexedNovelChapterUrl(file: File, mangaId: Long, chapterId: Long): String? = runCatching {
		ZipFile(file).use { zip ->
			val entry = zip.getEntry(LocalMangaOutput.ENTRY_NAME_INDEX) ?: return@use null
			val index = MangaIndex(zip.getInputStream(entry).bufferedReader().use { it.readText() })
			if (index.getMangaInfo()?.id != mangaId) return@use null
			val contentEntry = index.getChapterFileName(chapterId) ?: return@use null
			if (zip.getEntry(contentEntry) == null) return@use null
			file.toZipUri(contentEntry).toString()
		}
	}.onFailure { it.printStackTraceDebug() }.getOrNull()

	internal suspend fun linkDownloadedChapters(remoteManga: Manga, localManga: LocalManga): LocalManga {
		if (ExhentaiDownloadedCopy.isOfficial(remoteManga)) {
			return findExhentaiAtPath(remoteManga, localManga.file, withDetails = true)?.local
				?: localManga.copy(manga = localManga.manga.copy(chapters = emptyList()))
		}
		val migrated = localMangaIndex.linkMigratedDownloadChapters(remoteManga.id, localManga)
		LegacySplitChapterCompat.linkToRemote(remoteManga, migrated)?.let { return it }
		// Keep Details, downloaded badges and Reader on one canonical matcher. In particular, a
		// sidecar-free CBZ that the UI recognises must also be re-keyed to the remote chapter id before
		// Reader navigation, otherwise offline opens can select a local-only id that Room never knew.
		return LegacyChapterDownloadCompat.linkToRemote(remoteManga, migrated)
	}

	private fun expectedChapterBaseName(chapter: MangaChapter, branchIndex: Int, isNovel: Boolean): String {
		if (isNovel) {
			return readableChapterFileName(
				chapter.title?.takeIf { it.isNotBlank() } ?: "Chapter ${branchIndex + 1}",
			).take(MAX_NOVEL_CHAPTER_FILENAME_LENGTH)
		}
		val chapterName = chapter.title?.nullIfEmpty()
			?.let(::readableChapterFileName)
			?: "Chapter ${branchIndex + 1}"
		val scanlator = chapter.scanlator?.nullIfEmpty()?.let(::readableChapterFileName)
		return buildString {
			if (scanlator != null) append(scanlator).append('_')
			append(chapterName)
		}.take(MAX_MANGA_CHAPTER_FILENAME_LENGTH)
	}

	private fun readableChapterFileName(value: String): String {
		return value
			.replace('|', '_')
			.replace(Regex("[\\/:*?\"<>]"), "_")
			.replace(Regex("\\s+"), " ")
			.replace(Regex("\\s*_\\s*"), " _ ")
			.trim()
			.trimEnd('.', ' ')
			.ifEmpty { "Chapter" }
	}

	private fun MangaChapter.localArtifactFileName(): String? {
		val parsed = url.toUri()
		parsed.fragment?.substringAfterLast('/')?.takeIf(::isChapterArtifactName)?.let { return it }
		val rawName = url.substringBefore('#').substringBefore('?').substringAfterLast('/')
		return Uri.decode(rawName).takeIf(::isChapterArtifactName)
	}

	private fun isChapterArtifactName(name: String): Boolean {
		return name.endsWith(".cbz", ignoreCase = true) || name.endsWith(".epub", ignoreCase = true)
	}

	private fun File.isInsideAny(roots: Collection<File>): Boolean {
		val filePath = runCatching { canonicalFile }.getOrDefault(absoluteFile).path
		return roots.any { root ->
			val rootPath = runCatching { root.canonicalFile }.getOrDefault(root.absoluteFile).path
				.trimEnd(File.separatorChar)
			filePath == rootPath || filePath.startsWith(rootPath + File.separator)
		}
	}

	private fun Collection<LocalManga>.unwrap(): List<Manga> = map { it.manga }

	private fun MangaListFilter?.toLocalFilterKey(): LocalFilterKey = LocalFilterKey(
		query = this?.query,
		tags = this?.tags.orEmpty().mapToSet { it.title },
		tagsExclude = this?.tagsExclude.orEmpty().mapToSet { it.title },
		contentRating = this?.contentRating?.singleOrNull(),
	)

	private data class LocalFilterKey(
		val query: String?,
		val tags: Set<String>,
		val tagsExclude: Set<String>,
		val contentRating: ContentRating?,
	)

	private data class LocalListQueryCache(
		val sourceSnapshot: List<LocalManga>,
		val hideNsfw: Boolean,
		val order: SortOrder?,
		val filter: LocalFilterKey,
		val result: List<LocalManga>,
	)

}

internal fun hasChapterArtifacts(root: File): Boolean {
	val coverEntry = MangaIndex.read(
		FileSystem.SYSTEM, File(root, LocalMangaOutput.ENTRY_NAME_INDEX).toOkioPath(),
	)?.getCoverEntry()
	val children = root.listFiles() ?: throw java.io.IOException("Cannot verify chapter directory")
	return children.any {
		it.isDirectory || LocalDownloadScanner.isSupportedArtifact(it) ||
			(it.name != coverEntry && MimeTypes.getMimeTypeFromExtension(it.name)?.isImage == true)
	}
}
